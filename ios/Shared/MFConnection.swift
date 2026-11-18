import Foundation
import Network
import Security

/// One TLS connection to a MirrorFlow receiver, pinned to the receiver's certificate fingerprint.
/// Used by the app (pairing, cast control) and by the broadcast extension (screen stream).
final class MFConnection {
    enum State: Equatable {
        case connecting
        case awaitingApproval(Int)
        case connected
        case failed(String, code: String)
        case closed
    }

    let endpoint: NWEndpoint
    let displayName: String
    private let expectedFingerprint: String?
    private let queue = DispatchQueue(label: "mirrorflow.connection", qos: .userInteractive)
    private var connection: NWConnection?
    private var pingTimer: DispatchSourceTimer?
    private var welcomed = false
    private(set) var seenFingerprint: String?
    private(set) var welcome: [String: Any]?
    /// Remote IPv4/IPv6 address once connected (Bonjour endpoints are resolved by Network.framework).
    private(set) var remoteHost: String?
    private(set) var localHost: String?
    private(set) var remotePort: UInt16?
    /// Called when TLS is established, before hello (used to probe a receiver's fingerprint).
    var onReady: (() -> Void)?

    var onState: ((State) -> Void)?
    var onMessage: (([String: Any]) -> Void)?
    var onRtt: ((Int) -> Void)?

    /// Bytes handed to the network stack but not yet sent. Used for congestion control.
    private(set) var inFlightBytes = 0
    private let inFlightLock = NSLock()

    init(endpoint: NWEndpoint, name: String, fingerprint: String?) {
        self.endpoint = endpoint
        self.displayName = name
        self.expectedFingerprint = fingerprint?.lowercased()
    }

    convenience init(host: String, port: UInt16, name: String, fingerprint: String?) {
        self.init(endpoint: .hostPort(host: NWEndpoint.Host(host), port: NWEndpoint.Port(rawValue: port)!), name: name, fingerprint: fingerprint)
    }

    /// Opens the connection and sends [hello] once TLS is up.
    func start(hello: Data) {
        let tls = NWProtocolTLS.Options()
        let sec = tls.securityProtocolOptions
        sec_protocol_options_set_min_tls_protocol_version(sec, .TLSv12)
        sec_protocol_options_set_verify_block(sec, { [weak self] _, trust, complete in
            guard let self else { return complete(false) }
            let secTrust = sec_trust_copy_ref(trust).takeRetainedValue()
            guard let chain = SecTrustCopyCertificateChain(secTrust) as? [SecCertificate], let leaf = chain.first else { return complete(false) }
            let fp = MF.sha256Hex(SecCertificateCopyData(leaf) as Data)
            self.seenFingerprint = fp
            complete(self.expectedFingerprint == nil || self.expectedFingerprint == fp)
        }, queue)
        let tcp = NWProtocolTCP.Options()
        tcp.noDelay = true
        tcp.connectionTimeout = 6
        let params = NWParameters(tls: tls, tcp: tcp)
        params.serviceClass = .interactiveVideo
        params.prohibitedInterfaceTypes = [.cellular]

        let c = NWConnection(to: endpoint, using: params)
        connection = c
        onState?(.connecting)
        c.stateUpdateHandler = { [weak self] st in
            guard let self else { return }
            switch st {
            case .ready:
                if case .hostPort(let h, let p) = c.currentPath?.remoteEndpoint { self.remoteHost = Self.describe(h); self.remotePort = p.rawValue }
                if case .hostPort(let h, _) = c.currentPath?.localEndpoint { self.localHost = Self.describe(h) }
                self.onReady?()
                if hello.isEmpty { return }
                self.sendRaw(hello)
                self.readFrame()
            case .failed(let err):
                self.fail(Self.explain(err, fingerprintMismatch: self.expectedFingerprint != nil && self.seenFingerprint != nil && self.seenFingerprint != self.expectedFingerprint), code: "network")
            case .waiting(let err):
                self.fail(Self.explain(err, fingerprintMismatch: false), code: "network")
            case .cancelled:
                self.stopPing()
            default: break
            }
        }
        c.start(queue: queue)
    }

    private static func describe(_ h: NWEndpoint.Host) -> String {
        switch h {
        case .ipv4(let a): return "\(a)".components(separatedBy: "%").first ?? "\(a)"
        case .ipv6(let a): return "\(a)".components(separatedBy: "%").first ?? "\(a)"
        case .name(let n, _): return n
        @unknown default: return "\(h)"
        }
    }

    private var finished = false
    private func fail(_ msg: String, code: String) {
        guard !finished else { return }
        finished = true
        stopPing()
        connection?.cancel()
        onState?(.failed(msg, code: code))
    }

    func cancel(reason: String = "Disconnected", silent: Bool = false) {
        guard !finished else { return }
        finished = true
        if !silent { sendRaw(MF.control(["t": "bye", "reason": reason])) }
        stopPing()
        queue.asyncAfter(deadline: .now() + 0.2) { [connection] in connection?.cancel() }
        onState?(.closed)
    }

    // MARK: sending

    func send(_ message: [String: Any]) { sendRaw(MF.control(message)) }

    func sendRaw(_ data: Data, completion: (() -> Void)? = nil) {
        guard let c = connection else { return }
        inFlightLock.lock(); inFlightBytes += data.count; inFlightLock.unlock()
        c.send(content: data, completion: .contentProcessed { [weak self] _ in
            guard let self else { return }
            self.inFlightLock.lock(); self.inFlightBytes -= data.count; self.inFlightLock.unlock()
            completion?()
        })
    }

    var pendingBytes: Int { inFlightLock.lock(); defer { inFlightLock.unlock() }; return inFlightBytes }

    // MARK: receiving

    private func readFrame() {
        connection?.receive(minimumIncompleteLength: 5, maximumLength: 5) { [weak self] header, _, complete, error in
            guard let self else { return }
            guard let header, header.count == 5, error == nil else {
                if !self.finished { self.fail(complete ? "\(self.displayName) closed the connection." : "Connection lost.", code: "network") }
                return
            }
            let type = header[header.startIndex]
            let length = Int(header.readBE32(at: 1))
            guard length <= MF.maxFrame else { return self.fail("Protocol error", code: "protocol") }
            if length == 0 { self.handle(type: type, payload: Data()); return self.readFrame() }
            self.connection?.receive(minimumIncompleteLength: length, maximumLength: length) { body, _, _, error in
                guard let body, body.count == length, error == nil else { return self.fail("Connection lost.", code: "network") }
                self.handle(type: type, payload: body)
                self.readFrame()
            }
        }
    }

    private func handle(type: UInt8, payload: Data) {
        switch MF.FrameType(rawValue: type) {
        case .control:
            guard let msg = (try? JSONSerialization.jsonObject(with: payload)) as? [String: Any], let t = msg["t"] as? String else { return }
            switch t {
            case "pending": onState?(.awaitingApproval(msg["timeoutSec"] as? Int ?? 30))
            case "welcome":
                welcome = msg; welcomed = true
                onState?(.connected)
                startPing()
            case "reject":
                fail(msg["reason"] as? String ?? "Rejected by the TV.", code: msg["code"] as? String ?? "denied")
                return
            case "bye":
                fail(msg["reason"] as? String ?? "Disconnected by the TV.", code: "bye")
                return
            default: break
            }
            onMessage?(msg)
        case .ping:
            if payload.count == 8 { sendRaw(MF.pong(payload.readBE64(at: 0))) }
        case .pong:
            if payload.count == 8 {
                let sent = payload.readBE64(at: 0)
                let now = DispatchTime.now().uptimeNanoseconds
                if now > sent { onRtt?(Int((now - sent) / 1_000_000)) }
            }
        default: break
        }
    }

    private func startPing() {
        let t = DispatchSource.makeTimerSource(queue: queue)
        t.schedule(deadline: .now() + 1, repeating: 2)
        t.setEventHandler { [weak self] in self?.sendRaw(MF.ping(DispatchTime.now().uptimeNanoseconds)) }
        t.resume()
        pingTimer = t
    }

    private func stopPing() { pingTimer?.cancel(); pingTimer = nil }

    static func explain(_ error: NWError, fingerprintMismatch: Bool) -> String {
        if fingerprintMismatch { return "This TV's security identity changed. If the receiver was reset, forget it in Settings and pair again." }
        switch error {
        case .posix(let code) where code == .ECONNREFUSED: return "The TV refused the connection. Is MirrorFlow Receiver open?"
        case .posix(let code) where code == .ETIMEDOUT || code == .EHOSTUNREACH || code == .ENETUNREACH:
            return "Couldn't reach the TV. Check both devices are on the same Wi-Fi (not a guest network), and that Local Network access is allowed for MirrorFlow in Settings → Privacy."
        case .tls: return "Secure connection failed. The TV's identity didn't match."
        default: return error.localizedDescription
        }
    }
}
