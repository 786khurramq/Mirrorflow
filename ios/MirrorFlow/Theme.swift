import SwiftUI

/// "Midnight Flow + Spectrum" design system (mirrors the Android `design` module).
enum Flow {
    static let midnight = Color(red: 0.024, green: 0.039, blue: 0.094)
    static let navy = Color(red: 0.043, green: 0.071, blue: 0.188)
    static let surface = Color(red: 0.075, green: 0.110, blue: 0.259)
    static let surfaceHigh = Color(red: 0.102, green: 0.141, blue: 0.325)
    static let violet = Color(red: 0.545, green: 0.361, blue: 0.965)
    static let blue = Color(red: 0.231, green: 0.510, blue: 0.965)
    static let cyan = Color(red: 0.133, green: 0.827, blue: 0.933)
    static let text = Color(red: 0.914, green: 0.929, blue: 1.0)
    static let dim = Color(red: 0.604, green: 0.639, blue: 0.780)
    static let success = Color(red: 0.204, green: 0.827, blue: 0.600)
    static let warning = Color(red: 0.984, green: 0.749, blue: 0.141)
    static let danger = Color(red: 0.973, green: 0.443, blue: 0.443)
    static let spectrum = LinearGradient(colors: [violet, blue, cyan], startPoint: .leading, endPoint: .trailing)
}

struct FlowBackground: View {
    @State private var t = false
    var body: some View {
        ZStack {
            LinearGradient(colors: [Flow.midnight, Flow.navy], startPoint: .top, endPoint: .bottom)
            Circle().fill(Flow.violet.opacity(0.22)).frame(width: 420).blur(radius: 120)
                .offset(x: t ? -110 : -150, y: t ? -260 : -300)
            Circle().fill(Flow.cyan.opacity(0.16)).frame(width: 380).blur(radius: 120)
                .offset(x: t ? 150 : 120, y: t ? 330 : 360)
        }
        .ignoresSafeArea()
        .onAppear { withAnimation(.easeInOut(duration: 18).repeatForever(autoreverses: true)) { t = true } }
    }
}

struct GlassCard<Content: View>: View {
    var selected = false
    @ViewBuilder var content: Content
    var body: some View {
        VStack(alignment: .leading, spacing: 8) { content }
            .padding(18)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(RoundedRectangle(cornerRadius: 22).fill(Flow.surface.opacity(0.72)))
            .background(RoundedRectangle(cornerRadius: 22).fill(.ultraThinMaterial).opacity(0.25))
            .overlay(RoundedRectangle(cornerRadius: 22).strokeBorder(selected ? AnyShapeStyle(Flow.spectrum) : AnyShapeStyle(Color.white.opacity(0.08)), lineWidth: selected ? 2 : 1))
    }
}

struct SpectrumButtonStyle: ButtonStyle {
    var secondary = false
    var large = false
    @Environment(\.isEnabled) private var enabled
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(large ? .title3.weight(.semibold) : .body.weight(.semibold))
            .foregroundStyle(secondary ? Flow.text : .white)
            .padding(.vertical, large ? 18 : 13).padding(.horizontal, 18)
            .frame(maxWidth: .infinity)
            .background(
                RoundedRectangle(cornerRadius: large ? 22 : 16)
                    .fill(secondary || !enabled ? AnyShapeStyle(Flow.surfaceHigh) : AnyShapeStyle(Flow.spectrum))
            )
            .opacity(enabled ? 1 : 0.45)
            .scaleEffect(configuration.isPressed ? 0.97 : 1)
            .animation(.spring(duration: 0.2), value: configuration.isPressed)
    }
}

struct StatusPill: View {
    let text: String
    let color: Color
    var body: some View {
        HStack(spacing: 8) {
            Circle().fill(color).frame(width: 8, height: 8)
            Text(text).font(.caption.weight(.medium)).foregroundStyle(color)
        }
        .padding(.horizontal, 12).padding(.vertical, 6)
        .background(Capsule().fill(color.opacity(0.12)))
    }
}

struct SectionLabel: View {
    let text: String
    init(_ t: String) { text = t }
    var body: some View {
        Text(text.uppercased()).font(.caption.weight(.semibold)).tracking(0.6).foregroundStyle(Flow.dim).padding(.top, 10)
    }
}

struct StatTile: View {
    let label: String, value: String
    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(label.uppercased()).font(.caption2.weight(.semibold)).foregroundStyle(Flow.dim)
            Text(value).font(.title3.weight(.semibold)).foregroundStyle(Flow.text)
        }
        .padding(14).frame(maxWidth: .infinity, alignment: .leading)
        .background(RoundedRectangle(cornerRadius: 16).fill(Flow.surfaceHigh.opacity(0.7)))
    }
}

struct Chip: View {
    let text: String
    let selected: Bool
    let action: () -> Void
    var body: some View {
        Button(action: action) {
            Text(text).font(.subheadline.weight(.semibold)).foregroundStyle(Flow.text)
                .padding(.horizontal, 14).padding(.vertical, 9)
                .background(RoundedRectangle(cornerRadius: 14).fill(selected ? Flow.blue.opacity(0.25) : Flow.surfaceHigh.opacity(0.6)))
                .overlay(RoundedRectangle(cornerRadius: 14).strokeBorder(selected ? Flow.blue : Color.white.opacity(0.08)))
        }.buttonStyle(.plain)
    }
}

struct Wordmark: View {
    var body: some View {
        HStack(spacing: 10) {
            ZStack {
                RoundedRectangle(cornerRadius: 9).strokeBorder(Flow.spectrum, lineWidth: 3).frame(width: 30, height: 21).offset(x: 6, y: -3)
                RoundedRectangle(cornerRadius: 5).strokeBorder(LinearGradient(colors: [Flow.violet, Flow.blue], startPoint: .top, endPoint: .bottom), lineWidth: 3)
                    .frame(width: 12, height: 22).offset(x: -12, y: 6)
            }.frame(width: 40, height: 40)
            (Text("Mirror").foregroundColor(Flow.text) + Text("Flow").foregroundColor(Flow.cyan)).font(.title2.weight(.bold))
        }
    }
}

struct Hint: View {
    let text: String
    init(_ t: String) { text = t }
    var body: some View { Text(text).font(.subheadline).foregroundStyle(Flow.dim).fixedSize(horizontal: false, vertical: true) }
}

extension View {
    func flowPage(_ title: String) -> some View {
        self.navigationTitle(title).navigationBarTitleDisplayMode(.large)
            .scrollContentBackground(.hidden)
            .background(FlowBackground())
            .toolbarBackground(.hidden, for: .navigationBar)
    }
}
