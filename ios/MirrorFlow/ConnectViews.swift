import SwiftUI
import AVFoundation
import Network

struct HomeView: View {
    @EnvironmentObject var model: AppModel
    @Binding var path: [Route]

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                HStack {
                    Wordmark()
                    Spacer()
                    if model.broadcast?.state == "live" { StatusPill(text: "Mirroring", color: Flow.cyan) }
                    else if model.isConnected { StatusPill(text: "TV connected", color: Flow.success) }
                    else { StatusPill(text: "Not connected", color: Flow.dim) }
                }
                GlassCard {
                    Text("Mirror or cast to your TV").font(.title2.weight(.semibold)).foregroundStyle(Flow.text)
                    Hint("Works on your local network. No account, no cloud.")
                    Button { path.append(.nearby) } label: { Label("Connect to TV", systemImage: "tv") }
                        .buttonStyle(SpectrumButtonStyle(large: true))
                    Button { path.append(.scan) } label: { Label("Scan QR code", systemImage: "qrcode.viewfinder") }
                        .buttonStyle(SpectrumButtonStyle(secondary: true))
                }
                HStack(spacing: 12) {
                    tile("Screen Mirror", "rectangle.on.rectangle", "Broadcast your screen") { path.append(.mirror) }
                    tile("Media Cast", "play.tv", "Photos, video, music") { path.append(.cast) }
                }
                HStack(spacing: 12) {
                    tile("File Share", "folder", "Send any file") { path.append(.files) }
                    tile("Quality", "slider.horizontal.3", model.quality.mode.capitalized) { path.append(.quality) }
                }
                if let name = model.receiverName, model.state != nil {
                    SectionLabel("Your TV")
                    GlassCard(selected: model.isConnected) {
                        HStack {
                            Image(systemName: "tv").foregroundStyle(Flow.cyan)
                            VStack(alignment: .leading) {
                                Text(name).font(.headline).foregroundStyle(Flow.text)
                                Text(stateText(model.state) + (model.isConnected && model.rtt > 0 ? " · \(model.rtt) ms" : "")).font(.subheadline).foregroundStyle(Flow.dim)
                            }
                            Spacer()
                            Button { model.disconnect() } label: { Image(systemName: "xmark.circle.fill").foregroundStyle(Flow.dim) }
                        }
                    }
                }
                SectionLabel("Nearby")
                if model.found.isEmpty { Hint(model.localNetworkDenied ? "Allow Local Network access for MirrorFlow in Settings → Privacy & Security → Local Network." : "Looking for MirrorFlow receivers…") }
                ForEach(model.found) { r in
                    Button {
                        model.pendingTarget = Target(name: r.name, endpoint: r.endpoint, fingerprint: r.fingerprint); path.append(.connect)
                    } label: {
                        GlassCard {
                            HStack {
                                Image(systemName: "tv").foregroundStyle(Flow.violet)
                                VStack(alignment: .leading) {
                                    Text(r.name).font(.headline).foregroundStyle(Flow.text)
                                    Text(r.model ?? "MirrorFlow Receiver").font(.subheadline).foregroundStyle(Flow.dim)
                                }
                                Spacer()
                                if SharedStore.knownReceiver(r.fingerprint)?.deviceToken != nil { StatusPill(text: "Trusted", color: Flow.success) }
                            }
                        }
                    }.buttonStyle(.plain)
                }
                HStack(spacing: 10) {
                    Button { path.append(.diagnostics) } label: { Label("Diagnostics", systemImage: "network") }.buttonStyle(SpectrumButtonStyle(secondary: true))
                    Button { path.append(.settings) } label: { Label("Settings", systemImage: "gearshape") }.buttonStyle(SpectrumButtonStyle(secondary: true))
                }
            }.padding(18)
        }
        .background(FlowBackground())
        .onAppear { model.startBrowsing() }
        .onDisappear { model.stopBrowsing() }
    }

    private func tile(_ title: String, _ icon: String, _ sub: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            GlassCard {
                Image(systemName: icon).font(.title3).foregroundStyle(.white).frame(width: 42, height: 42)
                    .background(RoundedRectangle(cornerRadius: 13).fill(Flow.spectrum))
                Text(title).font(.headline).foregroundStyle(Flow.text)
                Text(sub).font(.subheadline).foregroundStyle(Flow.dim).lineLimit(1)
            }
        }.buttonStyle(.plain)
    }
}

func stateText(_ s: MFConnection.State?) -> String {
    switch s {
    case .connecting: return "Connecting securely…"
    case .awaitingApproval: return "Accept on the TV"
    case .connected: return "Connected"
    case .failed(let m, _): return m
    case .closed, .none: return "Disconnected"
    }
}

struct NearbyView: View {
    @EnvironmentObject var model: AppModel
    @Binding var path: [Route]
    @State private var host = ""

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 12) {
                Hint("Same Wi-Fi or Ethernet network as this iPhone or iPad.")
                ForEach(model.found) { r in
                    Button { model.pendingTarget = Target(name: r.name, endpoint: r.endpoint, fingerprint: r.fingerprint); path.append(.connect) } label: {
                        GlassCard {
                            HStack {
                                Image(systemName: "tv").font(.title2).foregroundStyle(Flow.cyan)
                                VStack(alignment: .leading) {
                                    Text(r.name).font(.headline).foregroundStyle(Flow.text)
                                    Text(r.model ?? "Receiver").font(.subheadline).foregroundStyle(Flow.dim)
                                }
                                Spacer()
                            }
                        }
                    }.buttonStyle(.plain)
                }
                if model.found.isEmpty {
                    GlassCard {
                        HStack { ProgressView().tint(Flow.cyan); Text(model.browseNote).foregroundStyle(Flow.text) }
                        Hint(model.localNetworkDenied
                             ? "MirrorFlow needs Local Network access to find your TV. Open Settings → Privacy & Security → Local Network and turn on MirrorFlow."
                             : "Open MirrorFlow Receiver on the TV. If nothing appears, your router may block discovery: scan the QR code or type the TV's IP address below.")
                        if model.localNetworkDenied {
                            Button("Open Settings") { UIApplication.shared.open(URL(string: UIApplication.openSettingsURLString)!) }.buttonStyle(SpectrumButtonStyle(secondary: true))
                        }
                    }
                }
                let remembered = model.known.filter { k in !model.found.contains { $0.fingerprint == k.fingerprint } }
                if !remembered.isEmpty {
                    SectionLabel("Previously connected")
                    ForEach(remembered) { k in
                        Button {
                            model.pendingTarget = Target(name: k.name, endpoint: .hostPort(host: .init(k.host), port: .init(rawValue: k.port)!), fingerprint: k.fingerprint)
                            path.append(.connect)
                        } label: { GlassCard { Text(k.name).font(.headline).foregroundStyle(Flow.text); Text("\(k.host) · last address").font(.subheadline).foregroundStyle(Flow.dim) } }
                            .buttonStyle(.plain)
                    }
                }
                SectionLabel("Connect by IP address")
                GlassCard {
                    TextField("TV address, e.g. 192.168.1.40", text: $host)
                        .keyboardType(.numbersAndPunctuation).textInputAutocapitalization(.never).autocorrectionDisabled()
                        .padding(12).background(RoundedRectangle(cornerRadius: 12).fill(Flow.surfaceHigh)).foregroundStyle(Flow.text)
                    Button("Continue") {
                        let h = host.split(separator: ":").first.map(String.init) ?? host
                        let p = host.split(separator: ":").dropFirst().first.flatMap { UInt16($0) } ?? MF.defaultControlPort
                        model.pendingTarget = Target(name: h, endpoint: .hostPort(host: .init(h), port: .init(rawValue: p)!), fingerprint: nil)
                        path.append(.connect)
                    }.buttonStyle(SpectrumButtonStyle()).disabled(host.isEmpty)
                }
            }.padding(18)
        }
        .toolbar { Button { model.refreshBrowsing() } label: { Image(systemName: "arrow.clockwise") } }
        .flowPage("Nearby")
        .onAppear { model.startBrowsing() }
        .onDisappear { model.stopBrowsing() }
    }
}

// MARK: QR scanning

struct ScannerScreen: View {
    @EnvironmentObject var model: AppModel
    @Binding var path: [Route]
    @State private var status = AVCaptureDevice.authorizationStatus(for: .video)
    @State private var error: String?

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 12) {
                if status == .authorized {
                    QRScannerView { code in
                        guard let info = PairingInfo(code) else { error = "That isn't a MirrorFlow code."; return false }
                        if info.isExpired { error = "This code has expired. The TV shows a fresh one; scan again."; return false }
                        model.pendingTarget = Target(name: info.name, endpoint: .hostPort(host: .init(info.host), port: .init(rawValue: info.port)!),
                                                     fingerprint: info.fingerprint, qrSession: info.session, qrToken: info.token)
                        path.removeLast(); path.append(.connect)
                        return true
                    }
                    .aspectRatio(1, contentMode: .fit)
                    .clipShape(RoundedRectangle(cornerRadius: 28))
                    .overlay(RoundedRectangle(cornerRadius: 28).strokeBorder(Flow.spectrum, lineWidth: 2))
                    if let error { Text(error).foregroundStyle(Flow.warning).font(.subheadline) }
                    Hint("Point the camera at the QR code on the TV. Each code works once and only for a few minutes.")
                } else {
                    GlassCard {
                        Text(status == .denied || status == .restricted ? "Camera access is off" : "Camera permission needed").font(.headline).foregroundStyle(Flow.text)
                        Hint("The camera is used only to read the TV's QR code. You can also pick the TV from Nearby or type its IP address and the PIN shown on screen.")
                        if status == .notDetermined {
                            Button("Allow camera") { AVCaptureDevice.requestAccess(for: .video) { _ in DispatchQueue.main.async { status = AVCaptureDevice.authorizationStatus(for: .video) } } }
                                .buttonStyle(SpectrumButtonStyle())
                        } else {
                            Button("Open Settings") { UIApplication.shared.open(URL(string: UIApplication.openSettingsURLString)!) }.buttonStyle(SpectrumButtonStyle())
                        }
                        Button("Connect without camera") { path.removeLast(); path.append(.nearby) }.buttonStyle(SpectrumButtonStyle(secondary: true))
                    }
                }
            }.padding(18)
        }
        .flowPage("Scan QR code")
        .onAppear {
            if status == .notDetermined {
                AVCaptureDevice.requestAccess(for: .video) { _ in DispatchQueue.main.async { status = AVCaptureDevice.authorizationStatus(for: .video) } }
            }
        }
    }
}

struct QRScannerView: UIViewControllerRepresentable {
    let onCode: (String) -> Bool

    func makeUIViewController(context: Context) -> ScannerController { ScannerController(onCode: onCode) }
    func updateUIViewController(_ vc: ScannerController, context: Context) {}

    final class ScannerController: UIViewController, AVCaptureMetadataOutputObjectsDelegate {
        private let session = AVCaptureSession()
        private let onCode: (String) -> Bool
        private var preview: AVCaptureVideoPreviewLayer?
        private var done = false

        init(onCode: @escaping (String) -> Bool) { self.onCode = onCode; super.init(nibName: nil, bundle: nil) }
        required init?(coder: NSCoder) { fatalError() }

        override func viewDidLoad() {
            super.viewDidLoad()
            view.backgroundColor = .black
            guard let device = AVCaptureDevice.default(for: .video), let input = try? AVCaptureDeviceInput(device: device), session.canAddInput(input) else { return }
            session.addInput(input)
            let output = AVCaptureMetadataOutput()
            guard session.canAddOutput(output) else { return }
            session.addOutput(output)
            output.setMetadataObjectsDelegate(self, queue: .main)
            output.metadataObjectTypes = [.qr]
            let layer = AVCaptureVideoPreviewLayer(session: session)
            layer.videoGravity = .resizeAspectFill
            view.layer.addSublayer(layer)
            preview = layer
            DispatchQueue.global(qos: .userInitiated).async { self.session.startRunning() }
        }

        override func viewDidLayoutSubviews() { super.viewDidLayoutSubviews(); preview?.frame = view.bounds }
        override func viewWillDisappear(_ animated: Bool) { super.viewWillDisappear(animated); session.stopRunning() }

        func metadataOutput(_ output: AVCaptureMetadataOutput, didOutput objects: [AVMetadataObject], from connection: AVCaptureConnection) {
            guard !done, let code = (objects.first as? AVMetadataMachineReadableCodeObject)?.stringValue else { return }
            if onCode(code) { done = true; UINotificationFeedbackGenerator().notificationOccurred(.success); session.stopRunning() }
        }
    }
}

// MARK: pairing / connection

struct ConnectView: View {
    @EnvironmentObject var model: AppModel
    @Binding var path: [Route]
    @State private var target: Target?
    @State private var fingerprint: String?
    @State private var probeFailed = false
    @State private var pin = ""
    @State private var started = false

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 12) {
                if let t = target {
                    GlassCard { content(t) }
                    Hint("Connections are encrypted with TLS and pinned to this TV's identity. Nothing leaves your local network.")
                }
            }.padding(18)
        }
        .flowPage(target?.name ?? "Connect")
        .onAppear(perform: begin)
    }

    private func begin() {
        guard !started, let t = model.pendingTarget else { return }
        started = true
        target = t
        fingerprint = t.fingerprint
        if t.qrToken != nil || SharedStore.knownReceiver(t.fingerprint)?.deviceToken != nil {
            model.connect(t)
        } else {
            model.state = nil
            if fingerprint == nil { model.probeFingerprint(t.endpoint) { fp in fingerprint = fp; probeFailed = fp == nil } }
        }
    }

    @ViewBuilder private func content(_ t: Target) -> some View {
        switch model.state {
        case .connected:
            Label("Connected to \(model.receiverName ?? t.name)", systemImage: "checkmark.circle.fill").font(.title3.weight(.semibold)).foregroundStyle(Flow.success)
            Hint(model.welcome?["deviceToken"] != nil ? "This TV trusts your device. Next time you can connect without a PIN." : "Connected for this session.")
            Button { path = [.mirror] } label: { Label("Mirror my screen", systemImage: "rectangle.on.rectangle") }.buttonStyle(SpectrumButtonStyle(large: true))
            HStack {
                Button { path = [.cast] } label: { Label("Media Cast", systemImage: "play.tv") }.buttonStyle(SpectrumButtonStyle(secondary: true))
                Button { path = [.files] } label: { Label("Send files", systemImage: "folder") }.buttonStyle(SpectrumButtonStyle(secondary: true))
            }
        case .awaitingApproval(let secs):
            Label("Accept on your TV", systemImage: "hourglass").font(.title3.weight(.semibold)).foregroundStyle(Flow.text)
            Hint("Use the TV remote to choose Allow or Always allow within \(secs) seconds.")
        case .connecting:
            HStack { ProgressView().tint(Flow.cyan); Text("Connecting securely…").foregroundStyle(Flow.text) }
        default:
            if case .failed(let msg, let code) = model.state, code != "need_pin" { Text(msg).foregroundStyle(Flow.danger) }
            if probeFailed {
                Text("Couldn't reach the TV. Make sure MirrorFlow Receiver is open and both devices are on the same network.").foregroundStyle(Flow.danger)
            } else if let fp = fingerprint {
                Text("Check the security code").font(.headline).foregroundStyle(Flow.text)
                Text(MF.shortCode(fp)).font(.system(size: 34, weight: .bold, design: .monospaced)).foregroundStyle(Flow.spectrum)
                Hint("It must match the security code under the PIN on the TV. If it doesn't, stop: another device may be impersonating your TV.")
                TextField("PIN shown on the TV", text: $pin)
                    .keyboardType(.numberPad).font(.system(size: 28, weight: .semibold, design: .monospaced)).multilineTextAlignment(.center)
                    .padding(12).background(RoundedRectangle(cornerRadius: 12).fill(Flow.surfaceHigh)).foregroundStyle(Flow.text)
                    .onChange(of: pin) { v in pin = String(v.filter(\.isNumber).prefix(6)) }
                Button("Connect") {
                    var t2 = t; t2.fingerprint = fp; t2.qrToken = nil; t2.qrSession = nil
                    model.connect(t2, pin: pin)
                }.buttonStyle(SpectrumButtonStyle(large: true)).disabled(pin.count != 6)
            } else {
                HStack { ProgressView().tint(Flow.cyan); Text("Contacting TV…").foregroundStyle(Flow.text) }
            }
        }
    }
}
