import SwiftUI
import ReplayKit
import PhotosUI
import Network
import UniformTypeIdentifiers

// MARK: Screen mirroring (ReplayKit broadcast)

/// Wraps the system broadcast picker. iOS only lets the *user* start a system-wide screen broadcast, through this
/// picker or Control Center, so MirrorFlow cannot begin mirroring from an ordinary button by itself.
struct BroadcastPicker: UIViewRepresentable {
    func makeUIView(context: Context) -> RPSystemBroadcastPickerView {
        let v = RPSystemBroadcastPickerView(frame: .zero)
        v.preferredExtension = (Bundle.main.bundleIdentifier ?? "") + ".BroadcastUpload"
        v.showsMicrophoneButton = false
        v.backgroundColor = .clear
        return v
    }
    func updateUIView(_ v: RPSystemBroadcastPickerView, context: Context) {
        // Stretch the picker's internal button over our styled label so the whole area is tappable.
        DispatchQueue.main.async {
            for case let b as UIButton in v.subviews { b.frame = v.bounds; b.imageView?.alpha = 0 }
        }
    }
}

struct MirrorView: View {
    @EnvironmentObject var model: AppModel
    @Binding var path: [Route]

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 12) {
                if !model.isConnected && SharedStore.session == nil {
                    NeedConnection(path: $path)
                } else {
                    let live = model.broadcast?.state == "live"
                    GlassCard {
                        HStack {
                            Text(SharedStore.session?.receiverName ?? "TV").font(.title3.weight(.semibold)).foregroundStyle(Flow.text)
                            Spacer()
                            if let b = model.broadcast { StatusPill(text: b.state == "live" ? "Live" : b.message, color: b.state == "error" ? Flow.danger : Flow.cyan) }
                        }
                        ZStack {
                            Label(live ? "Stop or change broadcast" : "Start mirroring", systemImage: live ? "stop.circle" : "rectangle.on.rectangle")
                                .font(.title3.weight(.semibold)).foregroundStyle(.white)
                                .frame(maxWidth: .infinity).padding(.vertical, 20)
                                .background(RoundedRectangle(cornerRadius: 22).fill(live ? AnyShapeStyle(Flow.surfaceHigh) : AnyShapeStyle(Flow.spectrum)))
                            BroadcastPicker().frame(maxWidth: .infinity).frame(height: 64)
                        }
                        Hint("In the sheet that opens, choose MirrorFlow and tap Start Broadcast. You can also start it from Control Center: long-press Screen Recording → MirrorFlow.")
                        if let b = model.broadcast, b.state == "error" { Text(b.message).foregroundStyle(Flow.danger).font(.subheadline) }
                    }
                    if let b = model.broadcast, b.state == "live" {
                        SectionLabel("Live stream")
                        HStack { StatTile(label: "Resolution", value: "\(b.width)×\(b.height)"); StatTile(label: "Frame rate", value: String(format: "%.0f fps", b.fps)) }
                        HStack { StatTile(label: "Bitrate", value: String(format: "%.1f Mbps", Double(b.kbps) / 1000)); StatTile(label: "Round trip", value: "\(b.rttMs) ms") }
                    }
                    SectionLabel("How iOS mirroring works")
                    GlassCard {
                        Hint("• iOS shows a red status indicator while your screen is broadcast; stop it there or in Control Center.\n• Rotating your device rotates the picture on the TV.\n• App audio is sent when enabled in Quality. The microphone is never captured.\n• Apps that protect their content (most streaming video apps) appear black; iOS enforces this.\n• MirrorFlow is not an AirPlay receiver. It uses Apple's ReplayKit broadcast API.\n• For videos on your device, Media Cast gives better quality and battery life.")
                    }
                }
            }.padding(18)
        }.flowPage("Screen Mirror")
    }
}

struct NeedConnection: View {
    @Binding var path: [Route]
    var body: some View {
        GlassCard {
            Text("Not connected to a TV").font(.headline).foregroundStyle(Flow.text)
            Hint("Connect to a MirrorFlow Receiver first. Scan its QR code or pick it from Nearby.")
            HStack {
                Button("Scan QR") { path.append(.scan) }.buttonStyle(SpectrumButtonStyle())
                Button("Nearby") { path.append(.nearby) }.buttonStyle(SpectrumButtonStyle(secondary: true))
            }
        }
    }
}

// MARK: Media cast

struct PickedMovie: Transferable {
    let url: URL
    static var transferRepresentation: some TransferRepresentation {
        FileRepresentation(contentType: .movie) { SentTransferredFile($0.url) } importing: { r in PickedMovie(url: try copyToTemp(r.file)) }
    }
}

struct PickedImage: Transferable {
    let url: URL
    static var transferRepresentation: some TransferRepresentation {
        FileRepresentation(contentType: .image) { SentTransferredFile($0.url) } importing: { r in PickedImage(url: try copyToTemp(r.file)) }
    }
}

func copyToTemp(_ src: URL) throws -> URL {
    let dir = FileManager.default.temporaryDirectory.appendingPathComponent("cast", isDirectory: true)
    try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
    let dst = dir.appendingPathComponent(String(UUID().uuidString.prefix(8)) + "-" + src.lastPathComponent)
    let scoped = src.startAccessingSecurityScopedResource()
    defer { if scoped { src.stopAccessingSecurityScopedResource() } }
    try FileManager.default.copyItem(at: src, to: dst)
    return dst
}

func loadPicked(_ items: [PhotosPickerItem]) async -> [URL] {
    var urls: [URL] = []
    for item in items {
        if let m = try? await item.loadTransferable(type: PickedMovie.self) { urls.append(m.url) }
        else if let i = try? await item.loadTransferable(type: PickedImage.self) { urls.append(i.url) }
    }
    return urls
}

struct MediaCastView: View {
    @EnvironmentObject var model: AppModel
    @Binding var path: [Route]
    @State private var picks: [PhotosPickerItem] = []
    @State private var playlist: [MediaServer.Item] = []
    @State private var importing = false
    @State private var slideshow = 5
    @State private var error: String?
    @State private var seek: Double?
    @State private var loading = false

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 12) {
                if !model.isConnected { NeedConnection(path: $path) } else {
                    if model.cast.state != "idle" { nowPlaying }
                    SectionLabel("Playlist")
                    HStack {
                        PhotosPicker(selection: $picks, maxSelectionCount: 50, matching: .any(of: [.images, .videos])) {
                            Label("Photos & videos", systemImage: "photo.on.rectangle").frame(maxWidth: .infinity)
                        }.buttonStyle(SpectrumButtonStyle(secondary: true))
                        Button { importing = true } label: { Label("Music & files", systemImage: "music.note") }.buttonStyle(SpectrumButtonStyle(secondary: true))
                    }
                    if loading { HStack { ProgressView().tint(Flow.cyan); Hint("Preparing media…") } }
                    if playlist.isEmpty { Hint("The TV streams straight from this device using its own hardware decoders, up to 4K where the TV and file support it.") }
                    ForEach(Array(playlist.enumerated()), id: \.offset) { i, m in
                        GlassCard {
                            HStack {
                                VStack(alignment: .leading) {
                                    Text(m.name).foregroundStyle(Flow.text).lineLimit(1)
                                    Text("\(m.mime) · \(ByteCountFormatter.string(fromByteCount: m.size, countStyle: .file))").font(.caption).foregroundStyle(Flow.dim)
                                }
                                Spacer()
                                Button { cast(from: i) } label: { Image(systemName: "play.circle.fill").font(.title2).foregroundStyle(Flow.cyan) }
                                Button { playlist.remove(at: i) } label: { Image(systemName: "xmark").foregroundStyle(Flow.dim) }
                            }
                        }
                    }
                    if playlist.contains(where: { $0.mime.hasPrefix("image/") }) {
                        SectionLabel("Slideshow")
                        HStack { ForEach([(0, "Off"), (3, "3 s"), (5, "5 s"), (10, "10 s")], id: \.0) { v, l in Chip(text: l, selected: slideshow == v) { slideshow = v } } }
                    }
                    Button("Cast to TV") { cast(from: 0) }.buttonStyle(SpectrumButtonStyle(large: true)).disabled(playlist.isEmpty)
                    if let error { Text(error).foregroundStyle(Flow.danger).font(.subheadline) }
                    Hint("Keep MirrorFlow open while long videos play. iOS pauses background network servers. To play without your device, use File Share to copy the file to the TV.")
                }
            }.padding(18)
        }
        .flowPage("Media Cast")
        .onChange(of: picks) { items in
            guard !items.isEmpty else { return }
            loading = true
            Task { let urls = await loadPicked(items); playlist += urls.map(MediaServer.Item.init); picks = []; loading = false }
        }
        .fileImporter(isPresented: $importing, allowedContentTypes: [.audio, .movie, .image], allowsMultipleSelection: true) { result in
            if case .success(let urls) = result { playlist += urls.compactMap { try? copyToTemp($0) }.map(MediaServer.Item.init) }
        }
    }

    private func cast(from i: Int) {
        error = nil
        do { try model.castFiles(playlist, index: i, slideshow: slideshow) } catch { self.error = error.localizedDescription }
    }

    private var nowPlaying: some View {
        let s = model.cast
        return VStack(alignment: .leading, spacing: 8) {
            SectionLabel("Now playing on \(model.receiverName ?? "TV")")
            GlassCard {
                Text(s.title).font(.headline).foregroundStyle(Flow.text).lineLimit(1)
                Text("\(s.state.capitalized) · \(s.index + 1) of \(s.count)").font(.subheadline).foregroundStyle(Flow.dim)
                if let e = s.error { Text(e).foregroundStyle(Flow.danger).font(.subheadline) }
                if s.durationMs > 0 {
                    Slider(value: Binding(get: { seek ?? Double(s.positionMs) / Double(s.durationMs) }, set: { seek = $0 }), in: 0...1) { editing in
                        if !editing, let v = seek { model.command("seek", v * Double(s.durationMs)); seek = nil }
                    }
                }
                HStack(spacing: 28) {
                    Spacer()
                    Button { model.command("prev") } label: { Image(systemName: "backward.fill") }
                    Button { model.command("toggle") } label: { Image(systemName: s.state == "playing" ? "pause.circle.fill" : "play.circle.fill").font(.system(size: 44)) }
                    Button { model.command("next") } label: { Image(systemName: "forward.fill") }
                    Button { model.command("stop") } label: { Image(systemName: "stop.fill") }
                    Spacer()
                }.font(.title2).foregroundStyle(Flow.cyan)
                HStack {
                    Image(systemName: "speaker.wave.2").foregroundStyle(Flow.dim)
                    Slider(value: Binding(get: { model.cast.volume }, set: { model.cast.volume = $0 }), in: 0...1) { editing in
                        if !editing { model.command("volume", model.cast.volume) }
                    }
                }
                HStack { ForEach(Array(["Fit", "Fill", "Stretch"].enumerated()), id: \.offset) { i, l in Chip(text: l, selected: false) { model.command("fit", Double(i)) } } }
            }
        }
    }
}

// MARK: File share

final class UploadJob: ObservableObject, Identifiable {
    let id = UUID()
    let item: MediaServer.Item
    @Published var progress = 0.0
    @Published var status = "Waiting"
    @Published var done = false
    var task: URLSessionUploadTask?
    private var obs: NSKeyValueObservation?
    init(_ item: MediaServer.Item) { self.item = item }

    func start(_ task: URLSessionUploadTask, completion: @escaping () -> Void) {
        self.task = task
        status = "Sending…"
        obs = task.progress.observe(\.fractionCompleted) { [weak self] p, _ in DispatchQueue.main.async { self?.progress = p.fractionCompleted } }
        task.resume()
        DispatchQueue.global().async { [weak self] in
            while task.state == .running { Thread.sleep(forTimeInterval: 0.2) }
            DispatchQueue.main.async {
                guard let self else { return }
                let code = (task.response as? HTTPURLResponse)?.statusCode ?? 0
                self.done = true
                self.status = task.state == .canceling || (task.error as? URLError)?.code == .cancelled ? "Cancelled" : code == 200 ? "Sent" : "Failed (\(task.error?.localizedDescription ?? "HTTP \(code)"))"
                if code == 200 { self.progress = 1 }
                completion()
            }
        }
    }
}

struct FileShareView: View {
    @EnvironmentObject var model: AppModel
    @Binding var path: [Route]
    @State private var jobs: [UploadJob] = []
    @State private var importing = false
    @State private var picks: [PhotosPickerItem] = []
    @State private var play = true
    @State private var running = false
    @State private var error: String?

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 12) {
                if !model.isConnected { NeedConnection(path: $path) }
                else if model.portalPort == 0 {
                    GlassCard {
                        Text("File sharing is off on this TV").font(.headline).foregroundStyle(Flow.text)
                        Hint("Turn on Browser portal (and turn off Privacy mode) in the receiver's Settings, then reconnect.")
                    }
                } else {
                    HStack {
                        Button { importing = true } label: { Label("Files", systemImage: "folder") }.buttonStyle(SpectrumButtonStyle())
                        PhotosPicker(selection: $picks, matching: .any(of: [.images, .videos])) { Label("Photos", systemImage: "photo").frame(maxWidth: .infinity) }
                            .buttonStyle(SpectrumButtonStyle(secondary: true))
                    }
                    Toggle("Play media on the TV when it arrives", isOn: $play).tint(Flow.blue).foregroundStyle(Flow.text)
                    Hint("Files go to the receiver's Received files list, where you can play, save or delete them.")
                    ForEach(jobs) { JobRow(job: $0) }
                    if jobs.contains(where: { !$0.done }) {
                        Button(running ? "Sending…" : "Send \(jobs.filter { !$0.done }.count) file(s)") { runNext() }
                            .buttonStyle(SpectrumButtonStyle(large: true)).disabled(running)
                    }
                    if let error { Text(error).foregroundStyle(Flow.danger) }
                }
            }.padding(18)
        }
        .flowPage("File Share")
        .fileImporter(isPresented: $importing, allowedContentTypes: [.item], allowsMultipleSelection: true) { r in
            if case .success(let urls) = r { jobs += urls.compactMap { try? copyToTemp($0) }.map { UploadJob(.init(url: $0)) } }
        }
        .onChange(of: picks) { items in
            guard !items.isEmpty else { return }
            Task { let urls = await loadPicked(items); jobs += urls.map { UploadJob(.init(url: $0)) }; picks = [] }
        }
    }

    private func runNext() {
        guard let job = jobs.first(where: { !$0.done && $0.task == nil }) else { running = false; return }
        running = true
        let isMedia = ["image/", "video/", "audio/"].contains { job.item.mime.hasPrefix($0) }
        do { job.start(try model.upload(job.item, play: play && isMedia)) { runNext() } }
        catch { self.error = error.localizedDescription; running = false }
    }
}

private struct JobRow: View {
    @ObservedObject var job: UploadJob
    var body: some View {
        GlassCard {
            HStack {
                VStack(alignment: .leading) {
                    Text(job.item.name).foregroundStyle(Flow.text).lineLimit(1)
                    Text(job.status).font(.caption).foregroundStyle(job.done && job.status != "Sent" ? Flow.danger : Flow.dim)
                }
                Spacer()
                if !job.done { Button { if let t = job.task { t.cancel() } else { job.done = true; job.status = "Cancelled" } } label: { Image(systemName: "xmark").foregroundStyle(Flow.dim) } }
                else if job.status == "Sent" { StatusPill(text: "Sent", color: Flow.success) }
            }
            ProgressView(value: job.progress).tint(Flow.cyan)
        }
    }
}

// MARK: Quality

struct QualityView: View {
    @EnvironmentObject var model: AppModel
    private let modes: [(String, String, String)] = [
        ("auto", "Auto", "Adapts bitrate to your Wi-Fi in real time"),
        ("smooth", "Smooth / Low latency", "720p at 60 fps, lowest delay"),
        ("balanced", "Balanced", "1080p at moderate bitrate"),
        ("high", "High quality", "1080p at higher bitrate for sharp text"),
    ]
    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 12) {
                Hint("Applies the next time you start a broadcast.")
                ForEach(modes, id: \.0) { m in
                    Button { model.quality.mode = m.0 } label: {
                        GlassCard(selected: model.quality.mode == m.0) { Text(m.1).font(.headline).foregroundStyle(Flow.text); Hint(m.2) }
                    }.buttonStyle(.plain)
                }
                SectionLabel("Resolution")
                HStack { ForEach([(0, "From mode"), (720, "720p"), (1080, "1080p")], id: \.0) { v, l in Chip(text: l, selected: model.quality.resolution == v) { model.quality.resolution = v } } }
                Hint("The broadcast extension has a strict memory limit, so iOS mirroring is capped at 1080p. 4K is available through Media Cast.")
                SectionLabel("Frame rate")
                HStack { ForEach([(0, "From mode"), (30, "30 fps"), (60, "60 fps")], id: \.0) { v, l in Chip(text: l, selected: model.quality.fps == v) { model.quality.fps = v } } }
                Toggle("Send app audio", isOn: $model.quality.audio).tint(Flow.blue).foregroundStyle(Flow.text).padding(.top, 8)
            }.padding(18)
        }.flowPage("Quality")
    }
}

// MARK: Diagnostics

struct DiagnosticsView: View {
    @EnvironmentObject var model: AppModel
    @State private var checks: [(String, String, Color)] = []
    @State private var running = false

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 10) {
                Button(running ? "Checking…" : "Run checks") { run() }.buttonStyle(SpectrumButtonStyle()).disabled(running)
                ForEach(Array(checks.enumerated()), id: \.offset) { _, c in
                    GlassCard {
                        HStack(alignment: .top) {
                            Circle().fill(c.2).frame(width: 10, height: 10).padding(.top, 6)
                            VStack(alignment: .leading) { Text(c.0).font(.headline).foregroundStyle(Flow.text); Hint(c.1) }
                        }
                    }
                }
                SectionLabel("Event log")
                GlassCard { if model.log.isEmpty { Hint("No events yet.") }; ForEach(model.log.prefix(40), id: \.self) { Text($0).font(.caption.monospaced()).foregroundStyle(Flow.dim) } }
            }.padding(18)
        }
        .flowPage("Diagnostics")
        .onAppear { model.startBrowsing(); run() }
        .onDisappear { model.stopBrowsing() }
    }

    private func run() {
        running = true
        checks = []
        let monitor = NWPathMonitor()
        monitor.pathUpdateHandler = { path in
            monitor.cancel()
            DispatchQueue.main.async {
                if path.usesInterfaceType(.wifi) { checks.append(("Wi-Fi", "Connected", Flow.success)) }
                else if path.usesInterfaceType(.wiredEthernet) { checks.append(("Network", "Ethernet", Flow.success)) }
                else if path.usesInterfaceType(.cellular) { checks.append(("Wi-Fi", "You're on mobile data. Join the same Wi-Fi network as the TV.", Flow.danger)) }
                else { checks.append(("Network", "Not connected to a local network.", Flow.danger)) }
                if Self.vpnActive() { checks.append(("VPN", "A VPN is active. Many VPNs block local network traffic: allow LAN access or pause it.", Flow.warning)) }
                if model.localNetworkDenied {
                    checks.append(("Local Network permission", "Off. Settings → Privacy & Security → Local Network → MirrorFlow.", Flow.danger))
                }
                checks.append(model.found.isEmpty
                    ? ("Receiver discovery (Bonjour)", "No receivers found yet. Routers with client/AP isolation or multicast filtering block discovery. Use the QR code or IP address.", Flow.warning)
                    : ("Receiver discovery (Bonjour)", "\(model.found.count) found: \(model.found.map(\.name).joined(separator: ", "))", Flow.success))
                if let s = SharedStore.session {
                    let start = Date()
                    let c = NWConnection(host: .init(s.host), port: .init(rawValue: s.port)!, using: .tcp)
                    var reported = false
                    c.stateUpdateHandler = { st in
                        DispatchQueue.main.async {
                            guard !reported else { return }
                            switch st {
                            case .ready:
                                reported = true; c.cancel()
                                checks.append(("Reach \(s.receiverName)", "\(s.host):\(s.port) answered in \(Int(Date().timeIntervalSince(start) * 1000)) ms", Flow.success)); running = false
                            case .failed, .waiting:
                                reported = true; c.cancel()
                                checks.append(("Reach \(s.receiverName)", "\(s.host):\(s.port) didn't answer. Check that the receiver is open and both devices share a network.", Flow.danger)); running = false
                            default: break
                            }
                        }
                    }
                    c.start(queue: .main)
                    DispatchQueue.main.asyncAfter(deadline: .now() + 4) { if !reported { reported = true; c.cancel(); checks.append(("Reach \(s.receiverName)", "Timed out", Flow.danger)); running = false } }
                } else { running = false }
                if model.isConnected { checks.append(("Round trip", "\(model.rtt) ms", model.rtt < 40 ? Flow.success : Flow.warning)) }
                checks.append(("Internet", "Not required. MirrorFlow works entirely on your local network.", Flow.cyan))
            }
        }
        monitor.start(queue: .global())
    }

    static func vpnActive() -> Bool {
        guard let settings = CFNetworkCopySystemProxySettings()?.takeRetainedValue() as? [String: Any],
              let scoped = settings["__SCOPED__"] as? [String: Any] else { return false }
        return scoped.keys.contains { k in ["tap", "tun", "ppp", "ipsec", "utun"].contains { k.hasPrefix($0) } }
    }
}

// MARK: Settings

struct SettingsView: View {
    @EnvironmentObject var model: AppModel
    @AppStorage("theme") private var theme = "dark"

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 12) {
                SectionLabel("This device")
                TextField("Name shown on the TV", text: $model.deviceName)
                    .padding(12).background(RoundedRectangle(cornerRadius: 12).fill(Flow.surfaceHigh)).foregroundStyle(Flow.text)
                SectionLabel("Appearance")
                HStack { ForEach([("dark", "Midnight"), ("light", "Light"), ("system", "System")], id: \.0) { v, l in Chip(text: l, selected: theme == v) { theme = v } } }
                SectionLabel("Remembered TVs")
                if model.known.isEmpty { Hint("None yet.") }
                ForEach(model.known) { k in
                    GlassCard {
                        HStack {
                            VStack(alignment: .leading) {
                                Text(k.name).font(.headline).foregroundStyle(Flow.text)
                                Text("\(k.host) · code \(MF.shortCode(k.fingerprint))\(k.deviceToken != nil ? " · trusted" : "")").font(.caption).foregroundStyle(Flow.dim)
                            }
                            Spacer()
                            Button("Forget") { model.forget(k.fingerprint) }.foregroundStyle(Flow.danger)
                        }
                    }
                }
                SectionLabel("Privacy")
                GlassCard { Hint("No accounts, no cloud servers, no analytics, no ads. Everything stays on your local network. Screen content is encrypted between your device and the TV and is never recorded. The camera is used only to read QR codes.") }
            }.padding(18)
        }.flowPage("Settings")
    }
}
