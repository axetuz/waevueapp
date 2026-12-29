import QuartzCore

/// Core Animation at the full rate of the screen. SwiftUI draws its own animations at 60 frames per
/// second even on 120 Hz phones and works on the main thread for each of them; these ask for 120
/// and run in the system's render process. Used for the movements that cross the screen.
enum Glide {
    private static let rate = CAFrameRateRange(minimum: 80, maximum: 120, preferred: 120)

    /// Moves a layer property to its new value from where it is seen now, so an interrupted
    /// movement continues without a jump. `from` is for a layer placed in the same pass of the main
    /// loop: the screen, and so the presentation layer, does not know that place yet.
    static func animate(_ layer: CALayer, _ key: String, from: Any? = nil, to value: Any, _ animation: CABasicAnimation) {
        animation.keyPath = key
        animation.fromValue = from ?? (layer.presentation() ?? layer).value(forKeyPath: key)
        animation.toValue = value
        animation.preferredFrameRateRange = rate
        withoutImplicit { layer.setValue(value, forKeyPath: key) }
        layer.add(animation, forKey: key)
    }

    static func ease(_ seconds: Double, _ timing: CAMediaTimingFunction = .init(name: .easeOut)) -> CABasicAnimation {
        let animation = CABasicAnimation()
        animation.duration = seconds
        animation.timingFunction = timing
        return animation
    }

    /// The same parameters as SwiftUI's `.spring(response:dampingFraction:)`.
    static func spring(response: Double, damping: Double) -> CABasicAnimation {
        let animation = CASpringAnimation()
        let frequency = 2 * Double.pi / response
        animation.mass = 1
        animation.stiffness = frequency * frequency
        animation.damping = 2 * damping * frequency
        animation.duration = animation.settlingDuration
        return animation
    }

    static func withoutImplicit(_ change: () -> Void) {
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        change()
        CATransaction.commit()
    }
}
