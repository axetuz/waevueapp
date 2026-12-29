import UIKit

/// Closes a pushed page by a swipe from anywhere, the left edge included: the page follows the finger over
/// the one below. Before iOS 26 the system has only the edge; on iOS 26 it has a swipe from anywhere too,
/// but returns the page after a slow one.
///
/// SwiftUI is the delegate of the navigation controller. For the time of a swipe this object takes its
/// place to supply the transition, and passes every other call on.
final class PageSwipe: NSObject, UIGestureRecognizerDelegate, UINavigationControllerDelegate {
    private weak var navigation: UINavigationController?
    private weak var original: UINavigationControllerDelegate?
    private var interaction: Interaction?

    init(_ navigation: UINavigationController) {
        self.navigation = navigation
        super.init()
        let pan = SidePan(target: self, action: #selector(panned))
        pan.maximumNumberOfTouches = 1
        pan.delegate = self
        // One gesture with one rule, the edge included: the system's returns the page after a slow swipe.
        navigation.interactivePopGestureRecognizer?.isEnabled = false
        if #available(iOS 26.0, *) { navigation.interactiveContentPopGestureRecognizer?.isEnabled = false }
        navigation.view.addGestureRecognizer(pan)
    }

    // MARK: Gesture

    /// Switches and sliders move sideways themselves.
    func gestureRecognizer(_ recognizer: UIGestureRecognizer, shouldReceive touch: UITouch) -> Bool {
        var view = touch.view
        while let next = view {
            if next is UISwitch || next is UISlider { return false }
            view = next.superview
        }
        return true
    }

    func gestureRecognizerShouldBegin(_ recognizer: UIGestureRecognizer) -> Bool {
        guard let pan = recognizer as? SidePan, let navigation, navigation.viewControllers.count > 1,
              interaction == nil, navigation.transitionCoordinator == nil, navigation.presentedViewController == nil,
              // A page hides its back button while a request that must not be left is running.
              navigation.topViewController?.navigationItem.hidesBackButton != true else { return false }
        let way = pan.heading
        return way.x > abs(way.y)
    }

    @objc private func panned(_ pan: SidePan) {
        guard let navigation else { return }
        let width = max(1, navigation.view.bounds.width)
        switch pan.state {
        case .began:
            interaction = Interaction()
            original = navigation.delegate
            navigation.delegate = self
            if navigation.popViewController(animated: true) == nil { ended() }
        case .changed:
            interaction?.update(min(1, max(0, pan.distance / width)))
        case .ended:
            interaction?.decide(closes: pan.distance + pan.speed * 0.2 > width / 2)
        case .cancelled, .failed:
            interaction?.decide(closes: false)
        default: break
        }
    }

    private func ended() {
        interaction = nil
        if let navigation, navigation.delegate === self { navigation.delegate = original }
        original = nil
    }

    // MARK: Delegate

    override func responds(to selector: Selector!) -> Bool {
        super.responds(to: selector) || original?.responds(to: selector) == true
    }

    override func forwardingTarget(for selector: Selector!) -> Any? { original }

    func navigationController(_ navigation: UINavigationController, animationControllerFor operation: UINavigationController.Operation,
                              from: UIViewController, to: UIViewController) -> UIViewControllerAnimatedTransitioning? {
        guard operation == .pop, interaction != nil else { return nil }
        // After the navigation controller has told the original delegate how it ended.
        return Slide { DispatchQueue.main.async { [weak self] in self?.ended() } }
    }

    func navigationController(_ navigation: UINavigationController,
                              interactionControllerFor animation: UIViewControllerAnimatedTransitioning) -> UIViewControllerInteractiveTransitioning? {
        interaction
    }
}

private final class Interaction: UIPercentDrivenInteractiveTransition {
    private var started = false
    private var closes: Bool?

    override func startInteractiveTransition(_ context: UIViewControllerContextTransitioning) {
        completionCurve = .easeOut
        super.startInteractiveTransition(context)
        started = true
        // A flick may end before the transition starts.
        DispatchQueue.main.async { self.settle() }
    }

    func decide(closes: Bool) {
        self.closes = closes
        if started { settle() }
    }

    private func settle() {
        guard let closes else { return }
        self.closes = nil
        if closes { finish() } else { cancel() }
    }
}

/// The page leaves to the right, the one below comes from behind it, as in the system's transition.
private final class Slide: NSObject, UIViewControllerAnimatedTransitioning {
    private let done: () -> Void

    init(done: @escaping () -> Void) { self.done = done }

    func transitionDuration(using context: UIViewControllerContextTransitioning?) -> TimeInterval { 0.32 }

    func animateTransition(using context: UIViewControllerContextTransitioning) {
        guard let page = context.view(forKey: .from), let below = context.view(forKey: .to),
              let target = context.viewController(forKey: .to) else { return context.completeTransition(false) }
        let box = context.containerView, width = box.bounds.width
        below.frame = context.finalFrame(for: target)
        box.insertSubview(below, belowSubview: page)
        let shade = UIView(frame: box.bounds)
        shade.backgroundColor = UIColor.black.withAlphaComponent(0.35)
        shade.isUserInteractionEnabled = false
        box.insertSubview(shade, belowSubview: page)
        below.transform = CGAffineTransform(translationX: -width * 0.3, y: 0)
        UIView.animate(withDuration: transitionDuration(using: context), delay: 0, options: .curveLinear) {
            page.transform = CGAffineTransform(translationX: width, y: 0)
            below.transform = .identity
            shade.alpha = 0
        } completion: { _ in
            page.transform = .identity
            below.transform = .identity
            shade.removeFromSuperview()
            context.completeTransition(!context.transitionWasCancelled)
        }
    }

    func animationEnded(_ completed: Bool) { done() }
}
