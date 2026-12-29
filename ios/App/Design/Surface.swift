import SwiftUI

/// Surfaces of controls: Liquid Glass on iOS 26, plain fills before it.
extension View {
    /// A glass control surface. tint colors the glass; interactive makes it react to touches on iOS 26.
    @ViewBuilder
    func glass<S: InsettableShape>(_ shape: S, tint: Color? = nil, interactive: Bool = true) -> some View {
        if #available(iOS 26.0, *), !legacySurfaces {
            self.glassEffect(Glass.regular.tint(tint).interactive(interactive), in: shape)
        } else {
            // Before iOS 26 plain colors: they look the same on the dark pages as a system material,
            // but a material blurs what is behind it on every frame, and a list has one per row.
            self.background {
                shape.fill(tint ?? Palette.control)
                if tint == nil { shape.strokeBorder(Color.white.opacity(0.1), lineWidth: 0.5) }
            }
        }
    }

    /// Groups neighbouring glass so it blends and morphs as on iOS 26.
    @ViewBuilder
    func glassGroup(spacing: CGFloat = 12) -> some View {
        if #available(iOS 26.0, *), !legacySurfaces {
            GlassEffectContainer(spacing: spacing) { self }
        } else {
            self
        }
    }

    /// Lets the system draw the navigation bar: glass on iOS 26, the dark bar before it.
    @ViewBuilder
    func nativeBar() -> some View {
        if #available(iOS 26.0, *), !legacySurfaces {
            self.toolbarColorScheme(.dark, for: .navigationBar)
        } else {
            self.toolbarBackground(Palette.dark, for: .navigationBar)
                .toolbarColorScheme(.dark, for: .navigationBar)
        }
    }

    /// The tab bar oval, the only blurred surface before iOS 26: pages scroll behind it.
    @ViewBuilder
    func barSurface() -> some View {
        if #available(iOS 26.0, *), !legacySurfaces {
            self.glass(Capsule(), tint: Palette.panel)
        } else {
            self.background {
                ZStack {
                    Capsule().fill(.ultraThinMaterial)
                    Capsule().fill(Palette.panel.opacity(0.45))
                    Capsule().strokeBorder(Color.white.opacity(0.12), lineWidth: 0.5)
                }
                .environment(\.colorScheme, .dark)
            }
            // No shadow: one under a blurred shape is drawn again whenever the page behind it moves.
        }
    }
}

#if DEBUG
/// `-legacy YES` at launch: draw as before iOS 26, to check that look in a newer simulator.
private let legacySurfaces = UserDefaults.standard.bool(forKey: "legacy")
#else
private let legacySurfaces = false
#endif
