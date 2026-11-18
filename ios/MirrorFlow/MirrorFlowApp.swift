import SwiftUI

@main
struct MirrorFlowApp: App {
    @StateObject private var model = AppModel()
    @AppStorage("theme") private var theme = "dark"

    var body: some Scene {
        WindowGroup {
            RootView()
                .environmentObject(model)
                .preferredColorScheme(theme == "light" ? .light : theme == "system" ? nil : .dark)
                .tint(Flow.cyan)
        }
    }
}

enum Route: Hashable {
    case nearby, scan, connect, mirror, cast, files, quality, diagnostics, settings
}

struct RootView: View {
    @EnvironmentObject var model: AppModel
    @State private var path: [Route] = []

    var body: some View {
        NavigationStack(path: $path) {
            HomeView(path: $path)
                .navigationDestination(for: Route.self) { route in
                    switch route {
                    case .nearby: NearbyView(path: $path)
                    case .scan: ScannerScreen(path: $path)
                    case .connect: ConnectView(path: $path)
                    case .mirror: MirrorView(path: $path)
                    case .cast: MediaCastView(path: $path)
                    case .files: FileShareView(path: $path)
                    case .quality: QualityView()
                    case .diagnostics: DiagnosticsView()
                    case .settings: SettingsView()
                    }
                }
        }
    }
}
