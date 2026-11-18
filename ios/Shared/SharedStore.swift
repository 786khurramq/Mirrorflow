import Foundation

/// Settings and session hand-off shared between the app and the Broadcast Upload Extension through an App Group.
/// Change `appGroup` (and both .entitlements files) to an App Group registered to your Apple Developer team.
enum SharedStore {
    static let appGroup = "group.com.mirrorflow.shared"
    static let defaults = UserDefaults(suiteName: appGroup) ?? .standard

    struct KnownReceiver: Codable, Equatable, Identifiable {
        var id: String { fingerprint }
        var fingerprint: String
        var name: String
        var host: String
        var port: UInt16
        var portalPort: UInt16
        var deviceToken: String?
        var lastConnected: Date
    }

    /// What the extension needs to open its own stream connection to the TV the app paired with.
    struct ActiveSession: Codable {
        var host: String
        var port: UInt16
        var fingerprint: String
        var receiverName: String
        var resumeToken: String
        var deviceToken: String?
        var maxWidth: Int
        var maxHeight: Int
        var maxFps: Int
        var maxBitrate: Int
        var updated: Date
    }

    struct Quality: Codable, Equatable {
        var mode: String = "auto"      // auto | smooth | balanced | high
        var resolution: Int = 0        // 0 = from mode, 720, 1080
        var fps: Int = 0               // 0 = from mode, 30, 60
        var audio: Bool = true

        var shortSide: Int { resolution > 0 ? resolution : (mode == "smooth" ? 720 : 1080) }
        var frameRate: Int { fps > 0 ? fps : (mode == "smooth" ? 60 : (mode == "high" ? 60 : 30)) }
        var bitrate: Int { ["smooth": 5_000_000, "balanced": 8_000_000, "high": 14_000_000][mode] ?? 8_000_000 }
        var adaptive: Bool { true }
    }

    /// Written by the extension once a second while broadcasting; read by the app's Mirror screen.
    struct BroadcastStatus: Codable {
        var state: String              // starting | live | error | stopped
        var message: String
        var width: Int
        var height: Int
        var fps: Double
        var kbps: Int
        var rttMs: Int
        var updated: Date
    }

    private static func get<T: Decodable>(_ key: String, _ type: T.Type) -> T? {
        defaults.data(forKey: key).flatMap { try? JSONDecoder().decode(T.self, from: $0) }
    }
    private static func set<T: Encodable>(_ key: String, _ value: T?) {
        if let value, let d = try? JSONEncoder().encode(value) { defaults.set(d, forKey: key) } else { defaults.removeObject(forKey: key) }
    }

    static var deviceId: String {
        if let id = defaults.string(forKey: "deviceId") { return id }
        let id = MF.randomToken(12); defaults.set(id, forKey: "deviceId"); return id
    }

    static var deviceName: String {
        get { defaults.string(forKey: "deviceName") ?? "iPhone" }
        set { defaults.set(newValue, forKey: "deviceName") }
    }

    static var known: [KnownReceiver] {
        get { get("known", [KnownReceiver].self) ?? [] }
        set { set("known", newValue) }
    }

    static func remember(_ r: KnownReceiver) {
        var list = known.filter { $0.fingerprint != r.fingerprint }
        var merged = r
        if merged.deviceToken == nil { merged.deviceToken = known.first { $0.fingerprint == r.fingerprint }?.deviceToken }
        list.insert(merged, at: 0)
        known = Array(list.prefix(20))
    }

    static func knownReceiver(_ fp: String?) -> KnownReceiver? { fp.flatMap { f in known.first { $0.fingerprint == f } } }

    static var session: ActiveSession? {
        get { get("session", ActiveSession.self) }
        set { set("session", newValue) }
    }

    static var quality: Quality {
        get { get("quality", Quality.self) ?? Quality() }
        set { set("quality", newValue) }
    }

    static var broadcast: BroadcastStatus? {
        get { get("broadcast", BroadcastStatus.self) }
        set { set("broadcast", newValue) }
    }
}
