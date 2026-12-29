import SwiftUI

/// The circular strip of flags (Flags.java): swipe for the neighbour, tap for the list.
struct FlagStrip: UIViewRepresentable {
    let position: Int
    let count: Int
    let flag: (Int) -> String
    /// Selects a position; false when the model refused it.
    let select: (Int) -> Bool
    let open: () -> Void

    func makeUIView(context: Context) -> FlagStripView { FlagStripView() }

    func updateUIView(_ view: FlagStripView, context: Context) {
        view.flag = flag
        view.select = select
        view.open = open
        view.motion = context.environment.motion
        view.enabled = context.environment.isEnabled
        view.update(position: position, count: count)
    }
}

/// Flags stand on a long strip at `index * step`; the strip moves, the flags do not. An index grows
/// without limit in both directions and wraps around to a position.
final class FlagStripView: UIView, UIGestureRecognizerDelegate {
    var flag: (Int) -> String = { _ in "" }
    var select: (Int) -> Bool = { _ in false }
    var open: () -> Void = {}
    var motion = true
    var enabled = true

    private static let step: CGFloat = 132
    private static let timing = CAMediaTimingFunction(controlPoints: 0.22, 0.05, 0.16, 1)

    private let strip = UIView()
    private let fade = CAGradientLayer()
    private var labels: [Int: UILabel] = [:]
    private var position = 0, count = -1
    /// The index in the middle: a whole number at rest, a fraction under the finger.
    private var middle: Double = 0
    /// Where `middle` was when the finger came down.
    private var grabbed: Double?

    override init(frame: CGRect) {
        super.init(frame: frame)
        addSubview(strip)
        fade.startPoint = CGPoint(x: 0, y: 0.5)
        fade.endPoint = CGPoint(x: 1, y: 0.5)
        fade.colors = [0, 0.4, 1, 1, 0.4, 0].map { UIColor.black.withAlphaComponent($0).cgColor }
        fade.locations = [0, 0.21, 0.32, 0.68, 0.79, 1]
        layer.mask = fade
        let pan = SidePan(target: self, action: #selector(panned))
        pan.delegate = self
        addGestureRecognizer(pan)
        addGestureRecognizer(UITapGestureRecognizer(target: self, action: #selector(tapped)))
        isAccessibilityElement = true
        accessibilityTraits = .button
    }

    required init?(coder: NSCoder) { fatalError("not used") }

    override func layoutSubviews() {
        super.layoutSubviews()
        Glide.withoutImplicit { fade.frame = bounds }
        place()
    }

    /// Whether a sideways swipe over the flags changes the country.
    var swipes: Bool { enabled && count > 1 && CACurrentMediaTime() >= Self.yieldsUntil }
    /// Right after a swipe between tabs the next one belongs to the tabs as well.
    static var yieldsUntil: CFTimeInterval = 0

    // MARK: State from the model

    func update(position: Int, count: Int) {
        let resized = count != self.count, moved = position != self.position
        self.position = position
        self.count = count
        for (index, label) in labels { label.text = text(index) }
        if resized {
            middle = Double(position)
            grabbed = nil
            place()
        } else if moved && grabbed == nil {
            settle(to: position)
        }
    }

    private func wrap(_ index: Int) -> Int { count <= 0 ? 0 : ((index % count) + count) % count }
    private func text(_ index: Int) -> String { count <= 0 ? "🌐" : flag(wrap(index)) }

    // MARK: Placement

    private func offset(_ middle: Double) -> CGFloat { bounds.midX - CGFloat(middle) * Self.step }
    private func scale(_ index: Int, _ middle: Double) -> CGFloat { 1 - 0.1 * min(1, abs(CGFloat(Double(index) - middle))) }

    /// Shows `middle` at once, without an animation.
    private func place() {
        let center = Int(middle.rounded())
        prepare(center...center)
        strip.layer.removeAllAnimations()
        Glide.withoutImplicit {
            strip.layer.position = CGPoint(x: offset(middle), y: bounds.midY)
            for (index, label) in labels {
                label.layer.removeAllAnimations()
                label.layer.setValue(scale(index, middle), forKeyPath: "transform.scale")
            }
        }
    }

    /// Labels for these indices and a neighbour on each side; the others are removed.
    private func prepare(_ range: ClosedRange<Int>) {
        let side = count > 1 ? 1 : 0
        let needed = (range.lowerBound - side)...(range.upperBound + side)
        for (index, label) in labels where !needed.contains(index) {
            label.removeFromSuperview()
            labels[index] = nil
        }
        for index in needed where labels[index] == nil {
            let label = UILabel()
            label.font = .systemFont(ofSize: 64)
            label.text = text(index)
            label.sizeToFit()
            label.center = CGPoint(x: CGFloat(index) * Self.step, y: 0)
            labels[index] = label
            strip.addSubview(label)
        }
    }

    /// Slides to the nearest copy of the position on the circle.
    private func settle(to position: Int, duration: Double = 0.4) {
        let from = middle
        var target = Double(position)
        if count > 1 { target += Double(count) * ((from - target) / Double(count)).rounded() }
        guard target != from else { return }
        middle = target
        guard motion, count > 1, abs(target - from) <= 12 else { return place() }
        prepare(Int(min(from, target).rounded(.down))...Int(max(from, target).rounded(.up)))
        CATransaction.begin()
        CATransaction.setCompletionBlock { [weak self] in
            // Drop the flags passed on the way, unless another movement has begun.
            if let self, self.grabbed == nil, self.middle == target { self.place() }
        }
        Glide.animate(strip.layer, "position.x", to: offset(target), Glide.ease(duration, Self.timing))
        for (index, label) in labels {
            Glide.withoutImplicit { label.layer.setValue(scale(index, from), forKeyPath: "transform.scale") }
            Glide.animate(label.layer, "transform.scale", to: scale(index, target), Glide.ease(duration, Self.timing))
        }
        CATransaction.commit()
    }

    /// The flag in the middle, for the debug check.
    var shownFlag: String { labels[Int(middle.rounded())]?.text ?? "" }

    // MARK: Gestures

    /// Only sideways swipes; the page keeps the vertical ones.
    override func gestureRecognizerShouldBegin(_ recognizer: UIGestureRecognizer) -> Bool {
        // UIKit asks the touched view about the gestures of the views around it as well.
        guard recognizer.view === self else { return super.gestureRecognizerShouldBegin(recognizer) }
        guard let pan = recognizer as? SidePan else { return enabled }
        let way = pan.heading
        return swipes && abs(way.x) > abs(way.y)
    }

    @objc private func tapped() { if enabled { open() } }

    @objc private func panned(_ pan: UIPanGestureRecognizer) {
        switch pan.state {
        case .began: grab()
        case .changed: drag(pan.translation(in: self).x)
        case .ended: release(pan.translation(in: self).x)
        case .cancelled, .failed: release(0)
        default: break
        }
    }

    /// Takes the strip where it is seen now, also in the middle of a movement.
    func grab() {
        let x = (strip.layer.presentation() ?? strip.layer).position.x
        middle = Double((bounds.midX - x) / Self.step)
        grabbed = middle
        place()
    }

    func drag(_ x: CGFloat) {
        guard let grabbed else { return }
        middle = grabbed - Double(max(-1, min(1, x / Self.step)))
        place()
    }

    func release(_ x: CGFloat) {
        guard grabbed != nil else { return }
        grabbed = nil
        guard enabled, abs(x) >= Self.step * 0.25 else { return settle(to: position, duration: 0.3) }
        // Slide to the new flag at once when the model took it, back otherwise, so the flag and the
        // title below always name the same country.
        let next = wrap(position + (x < 0 ? 1 : -1))
        settle(to: select(next) ? next : position)
    }
}
