import SwiftUI

extension Color {
    init(hex: UInt32) {
        self.init(red: Double((hex >> 16) & 0xFF) / 255, green: Double((hex >> 8) & 0xFF) / 255, blue: Double(hex & 0xFF) / 255)
    }
    static let success = Color(hex: 0x16A34A)
    static let warning = Color(hex: 0xD97706)
}

/// Light / dark choice.
enum ThemeMode: Int, CaseIterable, Identifiable {
    case system, light, dark, black
    var id: Int { rawValue }
    var label: String {
        switch self {
        case .system: return "ফোনের মতো"
        case .light: return "লাইট"
        case .dark: return "ডার্ক"
        case .black: return "কালো (OLED)"
        }
    }
}

/// Accent colours, each with a light and a dark variant for readable contrast.
enum Accent: Int, CaseIterable, Identifiable {
    case blue, teal, purple, orange, rose
    var id: Int { rawValue }
    var label: String {
        switch self {
        case .blue: return "নীল"
        case .teal: return "সবুজাভ"
        case .purple: return "বেগুনি"
        case .orange: return "কমলা"
        case .rose: return "গোলাপি"
        }
    }
    func color(dark: Bool) -> Color {
        switch self {
        case .blue: return Color(hex: dark ? 0x9DB7FF : 0x1E5BFF)
        case .teal: return Color(hex: dark ? 0x6FD8C8 : 0x00796B)
        case .purple: return Color(hex: dark ? 0xC6B1FF : 0x6D3FD6)
        case .orange: return Color(hex: dark ? 0xFFB38A : 0xC2410C)
        case .rose: return Color(hex: dark ? 0xFFA8C8 : 0xBE185D)
        }
    }
}

struct Palette {
    var dark = false
    var background = Color(.systemGroupedBackground)
    var card = Color(.secondarySystemGroupedBackground)
    var border = Color(.separator).opacity(0.4)
    var accent = Color.accentColor
    /// Text on top of the accent colour.
    var onAccent = Color.white

    static func make(mode: ThemeMode, accent: Accent, dark: Bool) -> Palette {
        var p = Palette()
        p.dark = dark
        p.accent = accent.color(dark: dark)
        p.onAccent = dark ? Color(hex: 0x0B0F1F) : .white
        if mode == .black {
            p.background = .black
            p.card = Color(hex: 0x0E0E10)
            p.border = Color(hex: 0x2A2A30)
        }
        return p
    }
}

private struct PaletteKey: EnvironmentKey {
    static let defaultValue = Palette()
}

extension EnvironmentValues {
    var palette: Palette {
        get { self[PaletteKey.self] }
        set { self[PaletteKey.self] = newValue }
    }
}

/// A rounded card like the Android app's.
struct CardBox<Content: View>: View {
    @Environment(\.palette) private var pal
    var radius: CGFloat = 20
    var highlighted = false
    @ViewBuilder var content: Content
    var body: some View {
        content
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(pal.card, in: RoundedRectangle(cornerRadius: radius, style: .continuous))
            .overlay(
                RoundedRectangle(cornerRadius: radius, style: .continuous)
                    .stroke(highlighted ? pal.accent : pal.border, lineWidth: highlighted ? 2 : 1)
            )
    }
}

struct SectionLabel: View {
    let text: String
    var body: some View {
        Text(text)
            .font(.subheadline.weight(.semibold))
            .foregroundStyle(.secondary)
            .padding(.leading, 4)
            .padding(.bottom, 2)
            .frame(maxWidth: .infinity, alignment: .leading)
    }
}

/// A thin progress bar with rounded ends.
struct Bar: View {
    let value: Double
    var color: Color
    var track: Color
    var height: CGFloat = 5
    var body: some View {
        GeometryReader { g in
            ZStack(alignment: .leading) {
                Capsule().fill(track)
                Capsule().fill(color).frame(width: max(0, min(1, value)) * g.size.width)
            }
        }
        .frame(height: height)
        .animation(.easeInOut(duration: 0.3), value: value)
    }
}
