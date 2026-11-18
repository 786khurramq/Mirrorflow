import Foundation
import CryptoKit

/// MirrorFlow wire protocol v1 (see PROTOCOL.md). Frames: u8 type | u32 BE length | payload.
enum MF {
    static let protocolVersion = 1
    static let bonjourType = "_mirrorflow._tcp"
    static let defaultControlPort: UInt16 = 47800
    static let maxFrame = 8 * 1024 * 1024

    enum FrameType: UInt8 {
        case control = 1, videoConfig = 2, videoFrame = 3, audioConfig = 4, audioFrame = 5, ping = 6, pong = 7
    }

    enum Codec: UInt8 { case h264 = 1, hevc = 2 }

    static func frame(_ type: FrameType, _ payload: Data) -> Data {
        var d = Data(capacity: 5 + payload.count)
        d.append(type.rawValue)
        d.appendBE(UInt32(payload.count))
        d.append(payload)
        return d
    }

    static func control(_ message: [String: Any]) -> Data {
        let json = (try? JSONSerialization.data(withJSONObject: message)) ?? Data("{}".utf8)
        return frame(.control, json)
    }

    static func videoConfig(codec: Codec, width: Int, height: Int, rotation: Int, csd: Data) -> Data {
        var p = Data(capacity: 7 + csd.count)
        p.append(codec.rawValue); p.appendBE(UInt16(width)); p.appendBE(UInt16(height)); p.appendBE(UInt16(rotation)); p.append(csd)
        return frame(.videoConfig, p)
    }

    static func videoFrame(ptsUs: Int64, key: Bool, data: Data) -> Data {
        var p = Data(capacity: 9 + data.count)
        p.appendBE(UInt64(bitPattern: ptsUs)); p.append(key ? 1 : 0); p.append(data)
        return frame(.videoFrame, p)
    }

    static func audioConfig(sampleRate: Int, channels: Int, asc: Data) -> Data {
        var p = Data(); p.appendBE(UInt32(sampleRate)); p.append(UInt8(channels)); p.append(asc)
        return frame(.audioConfig, p)
    }

    static func audioFrame(ptsUs: Int64, data: Data) -> Data {
        var p = Data(capacity: 8 + data.count); p.appendBE(UInt64(bitPattern: ptsUs)); p.append(data)
        return frame(.audioFrame, p)
    }

    static func ping(_ t: UInt64) -> Data { var p = Data(); p.appendBE(t); return frame(.ping, p) }
    static func pong(_ t: UInt64) -> Data { var p = Data(); p.appendBE(t); return frame(.pong, p) }

    static func hello(deviceId: String, deviceName: String, purpose: String, auth: [String: Any]) -> Data {
        control(["t": "hello", "v": protocolVersion, "deviceId": deviceId, "deviceName": deviceName,
                 "platform": "ios", "purpose": purpose, "auth": auth])
    }

    static func sha256Hex(_ data: Data) -> String { SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined() }

    /// "3F9A-61C2": the security code shown on the TV for comparison.
    static func shortCode(_ fp: String?) -> String {
        guard let fp, fp.count >= 8 else { return "—" }
        let s = fp.prefix(8).uppercased()
        return "\(s.prefix(4))-\(s.suffix(4))"
    }

    static func randomToken(_ bytes: Int = 12) -> String {
        var b = [UInt8](repeating: 0, count: bytes)
        _ = SecRandomCopyBytes(kSecRandomDefault, bytes, &b)
        return Data(b).base64EncodedString().replacingOccurrences(of: "+", with: "-").replacingOccurrences(of: "/", with: "_").replacingOccurrences(of: "=", with: "")
    }
}

/// Parsed receiver QR code: http://HOST:PORTAL/#mf=1&n=NAME&p=PORT&s=SESSION&k=TOKEN&f=FINGERPRINT&x=EXPIRY
struct PairingInfo: Equatable {
    let name: String
    let host: String
    let port: UInt16
    let portalPort: UInt16
    let session: String
    let token: String
    let fingerprint: String
    let expiresAt: Date

    var isExpired: Bool { Date() >= expiresAt }

    init?(_ text: String) {
        guard let url = URLComponents(string: text.trimmingCharacters(in: .whitespacesAndNewlines)),
              ["http", "https", "mirrorflow"].contains(url.scheme ?? ""),
              let host = url.host, let fragment = url.percentEncodedFragment ?? url.percentEncodedQuery else { return nil }
        var params: [String: String] = [:]
        for part in fragment.split(separator: "&") {
            let kv = part.split(separator: "=", maxSplits: 1).map(String.init)
            if kv.count == 2 { params[kv[0]] = kv[1].removingPercentEncoding ?? kv[1] }
        }
        guard params["mf"] != nil, let s = params["s"], let k = params["k"], let f = params["f"]?.lowercased(),
              f.count == 64, let x = params["x"].flatMap(TimeInterval.init) else { return nil }
        self.name = params["n"] ?? host
        self.host = host
        self.port = params["p"].flatMap(UInt16.init) ?? MF.defaultControlPort
        self.portalPort = url.port.map { UInt16($0) } ?? 47801
        self.session = s; self.token = k; self.fingerprint = f
        self.expiresAt = Date(timeIntervalSince1970: x)
    }
}

extension Data {
    mutating func appendBE(_ v: UInt16) { var b = v.bigEndian; Swift.withUnsafeBytes(of: &b) { append(contentsOf: $0) } }
    mutating func appendBE(_ v: UInt32) { var b = v.bigEndian; Swift.withUnsafeBytes(of: &b) { append(contentsOf: $0) } }
    mutating func appendBE(_ v: UInt64) { var b = v.bigEndian; Swift.withUnsafeBytes(of: &b) { append(contentsOf: $0) } }

    func readBE32(at i: Int) -> UInt32 { self[startIndex + i ..< startIndex + i + 4].reduce(0) { $0 << 8 | UInt32($1) } }
    func readBE64(at i: Int) -> UInt64 { self[startIndex + i ..< startIndex + i + 8].reduce(0) { $0 << 8 | UInt64($1) } }
}
