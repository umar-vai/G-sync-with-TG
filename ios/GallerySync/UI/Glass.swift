import SwiftUI

// Liquid Glass (iOS 26). Following Apple's design guidance, glass is used for the controls and the
// floating layer (buttons, chips, the viewer's controls, toasts, the tab and navigation bars), while the
// content itself (photos, cards with numbers) stays solid. On iOS 17–18 the same places get a frosted
// material, so the layout is identical.

extension View {
    /// Liquid Glass in [shape]. [tint] colours it, [interactive] makes it react to touches,
    /// [clear] is the more see-through variant for use over photos.
    func liquidGlass<S: Shape>(_ shape: S, tint: Color? = nil, interactive: Bool = false, clear: Bool = false) -> some View {
        modifier(LiquidGlass(shape: shape, tint: tint, interactive: interactive, clear: clear))
    }

    /// The system glass button style (prominent = tinted with the accent colour).
    func liquidGlassButton(prominent: Bool = false) -> some View {
        modifier(LiquidGlassButton(prominent: prominent))
    }

    /// The tab bar shrinks while scrolling down, like Apple's own apps.
    func minimizingTabBar() -> some View {
        modifier(MinimizingTabBar())
    }
}

private struct LiquidGlass<S: Shape>: ViewModifier {
    let shape: S
    let tint: Color?
    let interactive: Bool
    let clear: Bool

    func body(content: Content) -> some View {
        if #available(iOS 26.0, *) {
            content.glassEffect(glass, in: shape)
        } else {
            content.background(tint.map { AnyShapeStyle($0.opacity(0.9)) } ?? AnyShapeStyle(.ultraThinMaterial), in: shape)
        }
    }

    @available(iOS 26.0, *)
    private var glass: Glass {
        var g: Glass = clear ? .clear : .regular
        if let tint { g = g.tint(tint) }
        if interactive { g = g.interactive() }
        return g
    }
}

private struct LiquidGlassButton: ViewModifier {
    let prominent: Bool
    func body(content: Content) -> some View {
        if #available(iOS 26.0, *) {
            if prominent { content.buttonStyle(.glassProminent) } else { content.buttonStyle(.glass) }
        } else {
            if prominent { content.buttonStyle(.borderedProminent) } else { content.buttonStyle(.bordered) }
        }
    }
}

private struct MinimizingTabBar: ViewModifier {
    func body(content: Content) -> some View {
        if #available(iOS 26.0, *) {
            content.tabBarMinimizeBehavior(.onScrollDown)
        } else {
            content
        }
    }
}

/// Glass shapes close to each other blend and morph together, as in iOS 26.
struct GlassGroup<Content: View>: View {
    var spacing: CGFloat = 10
    @ViewBuilder var content: Content
    var body: some View {
        if #available(iOS 26.0, *) {
            GlassEffectContainer(spacing: spacing) { content }
        } else {
            content
        }
    }
}
