import Foundation
import Network
import SwiftUI

struct FoundReceiver: Identifiable, Equatable {
    var id: String { name }
    let name: String
    let endpoint: NWEndpoint
    let fingerprint: String?
    let model: String?
}

struct Target {
    var name: String
    var endpoint: NWEndpoint
    var fingerprint: String?
    var qrSession: String? = nil
    var qrToken: String? = nil
}

struct CastState {
    var state = "idle", title = "", index = 0, count = 0, positionMs = 0, durationMs = 0, volume = 1.0, error: String? = nil
}

@MainActor
final class AppModel: ObservableObject {
    @Published var found: [FoundReceiver] = []
    @Published var browseNote = "Searching…"
    @Published var localNetworkDenied = false
    @Published var state: MFConnection.State?
    @Published var receiverName: String?
    @Published var rtt = 0
    @Published var cast = CastState()
    @Published var broadcast: SharedStore.BroadcastStatus?
    @Published var log: [String] = []
    @Published var quality = SharedStore.quality { didSet { SharedStore.quality = quality } }
    @Published var deviceName = SharedStore.deviceName { didSet { SharedStore.deviceName = deviceName } }
    @Published var known = SharedStore.known

    var pendingTarget: Target?
    private(set) var connection: MFConnection?
    private var browser: NWBrowser?
    private var browseUsers = 0
    let media = MediaServer()
    private var pollTimer: Timer?

    var isConnected: Bool { state == .connected }
    var welcome: [String: Any]? { connection?.welcome }
    var portalPort: Int { welcome?["portalPort"] as? Int ?? 0 }
    var portalToken: String { welcome?["portalToken"] as? String ?? "" }

    init() {
        pollTimer = Timer.scheduledTimer(withTimeInterval: 1, repeats: true) { [weak self] _ in
            Task { @MainActor in
                guard let self else { return }
                let b = SharedStore.broadcast
                // Ignore stale status from a broadcast that ended without reporting (e.g. killed by iOS).
                self.broadcast = (b.map { Date().timeIntervalSince($0.updated) < 5 } ?? false) ? b : nil
            }
        }
    }

    func note(_ s: String) {
        let f = DateFormatter(); f.dateFormat = "HH:mm:ss"
        log.insert("\(f.string(from: Date()))  \(s)", at: 0)
        if log.count > 150 { log.removeLast() }
    }

    // MARK: discovery (Bonjour)

    func startBrowsing() {
        browseUsers += 1
        guard browser == nil else { return }
        let params = NWParameters()
        params.includePeerToPeer = false
        let b = NWBrowser(for: .bonjourWithTXTRecord(type: MF.bonjourType, domain: nil), using: params)
        b.stateUpdateHandler = { [weak self] st in
            Task { @MainActor in
                guard let self else { return }
                switch st {
                case .ready: self.browseNote = "Searching…"; self.localNetworkDenied = false
                case .waiting(let err), .failed(let err):
                    if case .dns(let code) = err, code == -65570 { // kDNSServiceErr_PolicyDenied
                        self.localNetworkDenied = true
                        self.browseNote = "Local Network access is off for MirrorFlow."
                    } else { self.browseNote = "Discovery unavailable: \(err.localizedDescription)" }
                default: break
                }
            }
        }
        b.browseResultsChangedHandler = { [weak self] results, _ in
            let list: [FoundReceiver] = results.compactMap { r in
                guard case .service(let name, _, _, _) = r.endpoint else { return nil }
                var fp: String?, model: String?
                if case .bonjour(let txt) = r.metadata {
                    fp = txt["fp"]?.lowercased(); model = txt["md"]
                    if fp?.count != 64 { fp = nil }
                }
                return FoundReceiver(name: name, endpoint: r.endpoint, fingerprint: fp, model: model)
            }.sorted { $0.name.lowercased() < $1.name.lowercased() }
            Task { @MainActor in self?.found = list }
        }
        b.start(queue: .main)
        browser = b
    }

    func stopBrowsing() {
        browseUsers = max(0, browseUsers - 1)
        if browseUsers == 0 { browser?.cancel(); browser = nil }
    }

    func refreshBrowsing() { browser?.cancel(); browser = nil; found = []; let u = browseUsers; browseUsers = 0; startBrowsing(); browseUsers = u }

    // MARK: connection

    func probeFingerprint(_ endpoint: NWEndpoint, completion: @escaping (String?) -> Void) {
        let c = MFConnection(endpoint: endpoint, name: "TV", fingerprint: nil)
        var done = false
        c.onReady = { [weak c] in
            let fp = c?.seenFingerprint
            c?.cancel(silent: true)
            DispatchQueue.main.async { if !done { done = true; completion(fp) } }
        }
        c.onState = { st in if case .failed = st { DispatchQueue.main.async { if !done { done = true; completion(nil) } } } }
        c.start(hello: Data())
    }

    func connect(_ t: Target, pin: String? = nil) {
        connection?.cancel()
        let known = SharedStore.knownReceiver(t.fingerprint)
        let auth: [String: Any]
        if let s = t.qrSession, let k = t.qrToken { auth = ["mode": "qr", "session": s, "token": k] }
        else if let pin { auth = ["mode": "pin", "pin": pin] }
        else if let token = known?.deviceToken { auth = ["mode": "trusted", "deviceToken": token] }
        else { state = .failed("Enter the PIN shown on the TV.", code: "need_pin"); return }

        let c = MFConnection(endpoint: t.endpoint, name: t.name, fingerprint: t.fingerprint)
        connection = c
        receiverName = t.name
        state = .connecting
        c.onState = { [weak self, weak c] st in
            Task { @MainActor in
                guard let self, let c, self.connection === c else { return }
                self.state = st
                switch st {
                case .connected: self.onWelcome(c, target: t)
                case .failed(let msg, let code):
                    self.note("Connection: \(msg)")
                    if code == "revoked", let fp = c.seenFingerprint { self.dropToken(fp) }
                default: break
                }
            }
        }
        c.onMessage = { [weak self] msg in
            Task { @MainActor in
                guard let self, msg["t"] as? String == "cast.status" else { return }
                self.cast = CastState(state: msg["state"] as? String ?? "idle", title: msg["title"] as? String ?? "",
                                      index: msg["index"] as? Int ?? 0, count: msg["count"] as? Int ?? 0,
                                      positionMs: msg["positionMs"] as? Int ?? 0, durationMs: msg["durationMs"] as? Int ?? 0,
                                      volume: msg["volume"] as? Double ?? 1, error: msg["error"] as? String)
            }
        }
        c.onRtt = { [weak self] ms in Task { @MainActor in self?.rtt = ms } }
        c.start(hello: MF.hello(deviceId: SharedStore.deviceId, deviceName: deviceName, purpose: "mirror", auth: auth))
    }

    private func onWelcome(_ c: MFConnection, target: Target) {
        guard let w = c.welcome, let fp = c.seenFingerprint, let host = c.remoteHost else { return }
        let name = w["receiverName"] as? String ?? target.name
        receiverName = name
        let port = c.remotePort ?? MF.defaultControlPort
        let deviceToken = w["deviceToken"] as? String
        SharedStore.remember(.init(fingerprint: fp, name: name, host: host, port: port, portalPort: UInt16(w["portalPort"] as? Int ?? 0),
                                   deviceToken: deviceToken, lastConnected: Date()))
        known = SharedStore.known
        SharedStore.session = .init(host: host, port: port, fingerprint: fp, receiverName: name,
                                    resumeToken: w["resumeToken"] as? String ?? "", deviceToken: SharedStore.knownReceiver(fp)?.deviceToken,
                                    maxWidth: w["maxWidth"] as? Int ?? 1920, maxHeight: w["maxHeight"] as? Int ?? 1080,
                                    maxFps: w["maxFps"] as? Int ?? 60, maxBitrate: w["maxBitrate"] as? Int ?? 20_000_000, updated: Date())
        note("Connected to \(name)")
    }

    func disconnect() {
        media.stop()
        connection?.cancel()
        connection = nil
        state = nil
        cast = CastState()
    }

    func forget(_ fp: String) { SharedStore.known = SharedStore.known.filter { $0.fingerprint != fp }; known = SharedStore.known }
    private func dropToken(_ fp: String) {
        SharedStore.known = SharedStore.known.map { var k = $0; if k.fingerprint == fp { k.deviceToken = nil }; return k }
        known = SharedStore.known
    }

    // MARK: media cast

    func castFiles(_ files: [MediaServer.Item], index: Int = 0, slideshow: Int = 5) throws {
        guard let c = connection, isConnected, let receiverHost = c.remoteHost, let local = c.localHost else { throw CastError.notConnected }
        let urls = try media.publish(files, allowedHost: receiverHost, localHost: local)
        let items: [[String: Any]] = zip(files, urls).map { f, u in ["url": u, "mime": f.mime, "title": f.name, "sizeBytes": f.size] }
        c.send(["t": "cast.load", "items": items, "index": index, "startMs": 0, "slideshowSec": slideshow])
        note("Casting \(files.count) item(s)")
    }

    func command(_ cmd: String, _ value: Double? = nil) {
        var m: [String: Any] = ["t": "cast.cmd", "cmd": cmd]
        if let value { m["value"] = value }
        connection?.send(m)
        if cmd == "stop" { media.stop(); cast = CastState() }
    }

    enum CastError: LocalizedError {
        case notConnected, portalOff
        var errorDescription: String? {
            switch self {
            case .notConnected: return "Connect to a TV first."
            case .portalOff: return "File sharing is turned off on this TV (Browser portal off or Privacy mode on)."
            }
        }
    }

    // MARK: file share (upload to the receiver's portal)

    func upload(_ file: MediaServer.Item, play: Bool) throws -> URLSessionUploadTask {
        guard let host = connection?.remoteHost, isConnected else { throw CastError.notConnected }
        guard portalPort > 0 else { throw CastError.portalOff }
        var comps = URLComponents()
        comps.scheme = "http"; comps.host = host; comps.port = portalPort; comps.path = "/api/upload"
        comps.queryItems = [.init(name: "name", value: file.name), .init(name: "mime", value: file.mime), .init(name: "play", value: play ? "1" : "0")]
        var req = URLRequest(url: comps.url!)
        req.httpMethod = "POST"
        req.setValue(portalToken, forHTTPHeaderField: "X-MF-Token")
        req.setValue("application/octet-stream", forHTTPHeaderField: "Content-Type")
        return URLSession.shared.uploadTask(with: req, fromFile: file.url)
    }
}
