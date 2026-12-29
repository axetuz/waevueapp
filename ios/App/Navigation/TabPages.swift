import SwiftUI

/// The three tabs, kept in a UIKit container that fades between them at the full rate of the screen.
struct TabPages: UIViewControllerRepresentable {
    let tab: Tab
    let motion: Bool
    let model: AppModel
    let router: Router

    func makeUIViewController(context: Context) -> TabPagesController {
        TabPagesController(model: model, router: router, motion: motion)
    }

    func updateUIViewController(_ controller: TabPagesController, context: Context) {
        controller.motion = motion
        controller.show(tab)
    }
}

/// A page is built once and then stays: switching changes only the opacity of its layer, a swipe only
/// its offset, so a transition costs the main thread nothing. Hidden pages are not drawn.
final class TabPagesController: UIViewController, UIGestureRecognizerDelegate {
    var motion: Bool {
        didSet {
            guard motion != oldValue else { return }
            for (tab, page) in pages { page.rootView = root(tab) }
        }
    }
    private let model: AppModel, router: Router
    private var pages: [Tab: UIHostingController<TabPage>] = [:]
    private var current: Tab?
    private var pageSwipe: PageSwipe?
    /// Counts the transitions, so that the end of an interrupted one changes nothing.
    private var transition = 0
    /// The place between the tabs where the finger came down; nil when no swipe goes on.
    private var grabbed: Double?
    /// The place under the finger: 1 is «Главная», 1.5 is halfway to «Профиль».
    private var middle: Double = 0
    /// How far the finger has moved, in widths of the screen; to the next tab is positive.
    private var pulled: Double = 0
    /// Pages are still sliding after a swipe.
    private var sliding = false

    init(model: AppModel, router: Router, motion: Bool) {
        self.model = model
        self.router = router
        self.motion = motion
        super.init(nibName: nil, bundle: nil)
    }

    required init?(coder: NSCoder) { fatalError("not used") }

    override func viewDidLoad() {
        super.viewDidLoad()
        let pan = SidePan(target: self, action: #selector(panned))
        pan.maximumNumberOfTouches = 1
        pan.delegate = self
        view.addGestureRecognizer(pan)
    }

    override func didMove(toParent parent: UIViewController?) {
        super.didMove(toParent: parent)
        attachPageSwipe()
    }

    /// Tried at every occasion: the app may start with a page open, and then the tabs do not appear.
    private func attachPageSwipe() {
        guard pageSwipe == nil, let navigationController else { return }
        // Not in the middle of the system's back swipe: it turns that gesture off, and the page would freeze.
        guard let coordinator = navigationController.transitionCoordinator else {
            pageSwipe = PageSwipe(navigationController)
            return
        }
        coordinator.animate(alongsideTransition: nil) { [weak self] _ in
            DispatchQueue.main.async { self?.attachPageSwipe() }
        }
    }

    override func viewDidAppear(_ animated: Bool) {
        super.viewDidAppear(animated)
        attachPageSwipe()
        // Build the other tabs while nothing moves, so that the first switch is smooth as well.
        for (i, tab) in Tab.allCases.enumerated() where pages[tab] == nil {
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.8 + 0.15 * Double(i)) { [weak self] in _ = self?.page(tab) }
        }
    }

    func show(_ tab: Tab) {
        attachPageSwipe()
        guard tab != current else { return }
        let next = page(tab), previous = current.flatMap { pages[$0] }
        if sliding, !next.view.isHidden, motion {
            // Chosen while the pages slide: go on sliding, a fade would lay one page over the other.
            grab()
            return slide(to: tab)
        }
        sliding = false
        current = tab
        release()
        next.view.isHidden = false
        guard motion, let previous else {
            hideOthers()
            return
        }
        view.bringSubviewToFront(next.view)
        animate {
            fade(next.view.layer, to: 1)
            fade(previous.view.layer, to: 0)
        }
    }

    private func animate(_ change: () -> Void) {
        transition += 1
        let mine = transition
        CATransaction.begin()
        CATransaction.setCompletionBlock { [weak self] in
            if let self, self.transition == mine { self.hideOthers() }
        }
        change()
        CATransaction.commit()
    }

    private func fade(_ layer: CALayer, to opacity: Float) {
        Glide.animate(layer, "opacity", to: opacity, Glide.ease(0.22))
    }

    /// Also after an interrupted transition: whatever is not current disappears.
    private func hideOthers() {
        sliding = false
        for (tab, page) in pages {
            let shown = tab == current
            page.view.isHidden = !shown
            shift(page.view.layer, to: 0)
            if shown == (page.view.layer.opacity == 0) {
                Glide.withoutImplicit { page.view.layer.opacity = shown ? 1 : 0 }
            }
        }
    }

    // MARK: Swipe

    private static let offset = "transform.translation.x"
    private static let last = Double(Tab.allCases.count - 1)
    private var width: CGFloat { max(1, view.bounds.width) }

    private func shift(_ layer: CALayer, to x: CGFloat) {
        layer.removeAnimation(forKey: Self.offset)
        Glide.withoutImplicit { layer.setValue(x, forKeyPath: Self.offset) }
    }

    /// The flags on «Главная» take their own swipes.
    func gestureRecognizer(_ recognizer: UIGestureRecognizer, shouldReceive touch: UITouch) -> Bool {
        var view = touch.view
        while let next = view, next !== self.view {
            if next is CascadeButton { return false }
            if let flags = next as? FlagStripView, flags.swipes { return false }
            view = next.superview
        }
        return true
    }

    /// Only sideways swipes; the page keeps the vertical ones.
    func gestureRecognizerShouldBegin(_ recognizer: UIGestureRecognizer) -> Bool {
        guard let pan = recognizer as? SidePan else { return true }
        let way = pan.heading
        return current != nil && abs(way.x) > abs(way.y)
    }

    @objc private func panned(_ pan: SidePan) {
        switch pan.state {
        case .began:
            grab()
            drag(pan.distance)
        case .changed: drag(pan.distance)
        case .ended:
            drag(pan.distance)
            settle(speed: pan.speed)
        case .cancelled, .failed: settle(speed: nil)
        default: break
        }
    }

    /// Takes the pages where they are seen now, also in the middle of a movement.
    func grab() {
        guard let current, let layer = pages[current]?.view.layer else { return }
        let x = (layer.presentation() ?? layer).value(forKeyPath: Self.offset) as? CGFloat ?? 0
        let place = Double(current.rawValue) - Double(x / width)
        transition += 1
        grabbed = place
        view.endEditing(true)
        arrange(0)
    }

    func drag(_ x: CGFloat) {
        guard grabbed != nil else { return }
        arrange(x)
        let nearest = Tab(rawValue: Int(min(Self.last, max(0, middle)).rounded()))
        if router.nearTab != nearest { router.nearTab = nearest }
    }

    private func arrange(_ x: CGFloat) {
        guard let grabbed, let current else { return }
        let home = Double(current.rawValue)
        pulled = -Double(x / width)
        middle = min(home + 1, max(home - 1, grabbed + pulled))
        // Past the first and the last tab the page gives way a little and returns.
        if middle < 0 { middle *= 0.25 }
        if middle > Self.last { middle = Self.last + (middle - Self.last) * 0.25 }
        for tab in Tab.allCases {
            let place = Double(tab.rawValue) - middle, near = abs(place) < 1
            guard near || pages[tab] != nil else { continue }
            let page = page(tab)
            page.view.isHidden = !near
            page.view.layer.removeAnimation(forKey: "opacity")
            Glide.withoutImplicit { page.view.layer.opacity = near ? 1 : 0 }
            shift(page.view.layer, to: near ? CGFloat(place) * width : 0)
        }
    }

    /// Slides to the tab where the movement would end by itself; nil: the touch was cancelled.
    func settle(speed: CGFloat?) {
        guard grabbed != nil, let from = current else { return }
        let flight = -Double((speed ?? 0) / width) * 0.2
        var end = speed == nil ? from.rawValue : Int((middle + flight).rounded())
        // The second of two quick swipes starts between the tabs, before the first one has settled.
        // It leads to the next tab by its own movement, wherever it started.
        if speed != nil, abs(pulled + flight) > 0.35 {
            end = pulled + flight > 0 ? max(end, from.rawValue + 1) : min(end, from.rawValue - 1)
        }
        let lowest = max(0, from.rawValue - 1), highest = min(Tab.allCases.count - 1, from.rawValue + 1)
        slide(to: Tab(rawValue: min(highest, max(lowest, end))) ?? from)
    }

    private func slide(to target: Tab) {
        grabbed = nil
        FlagStripView.yieldsUntil = CACurrentMediaTime() + 0.6
        current = target
        if router.tab != target { router.tab = target }
        if router.nearTab != nil { router.nearTab = nil }
        guard motion else { return hideOthers() }
        sliding = true
        animate {
            for (tab, page) in pages where !page.view.isHidden {
                let layer = page.view.layer
                Glide.animate(layer, Self.offset, from: layer.value(forKeyPath: Self.offset),
                              to: CGFloat(tab.rawValue - target.rawValue) * width,
                              Glide.spring(response: 0.34, damping: 1))
            }
        }
    }

    /// A tab chosen in another way during a swipe or its end: the pages stand in place again.
    private func release() {
        if grabbed != nil {
            grabbed = nil
            DispatchQueue.main.async { [router] in router.nearTab = nil }
        }
        for page in pages.values { shift(page.view.layer, to: 0) }
    }

    private func root(_ tab: Tab) -> TabPage {
        TabPage(tab: tab, motion: motion, model: model, router: router)
    }

    private func page(_ tab: Tab) -> UIHostingController<TabPage> {
        if let ready = pages[tab] { return ready }
        let page = UIHostingController(rootView: root(tab))
        pages[tab] = page
        page.additionalSafeAreaInsets.bottom = TabBar.height
        addChild(page)
        page.view.backgroundColor = .clear
        page.view.frame = view.bounds
        page.view.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        page.view.layer.opacity = 0
        page.view.isHidden = true
        view.addSubview(page.view)
        page.didMove(toParent: self)
        page.view.layoutIfNeeded()
        return page
    }
}

struct TabPage: View {
    let tab: Tab
    let motion: Bool
    let model: AppModel
    let router: Router

    var body: some View {
        content
            .tint(.white)
            .environment(\.motion, motion)
            .appEnvironment(model, router)
    }

    @ViewBuilder private var content: some View {
        switch tab {
        case .servers: ServersView()
        case .home: HomeView()
        case .profile: ProfileView()
        }
    }
}
