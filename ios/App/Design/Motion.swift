import SwiftUI

private struct MotionKey: EnvironmentKey { static let defaultValue = true }

extension EnvironmentValues {
    var motion: Bool {
        get { self[MotionKey.self] }
        set { self[MotionKey.self] = newValue }
    }
}

/// Slight scale on press, as the StateListAnimator on Android. Off when motion is off.
struct PressStyle: ButtonStyle {
    @Environment(\.motion) private var motion
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .scaleEffect(motion && configuration.isPressed ? 0.965 : 1)
            .animation(motion ? .easeOut(duration: configuration.isPressed ? 0.1 : 0.24) : nil, value: configuration.isPressed)
    }
}
