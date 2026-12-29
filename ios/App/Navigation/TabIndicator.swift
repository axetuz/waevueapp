import SwiftUI

/// The light oval behind the selected tab, sliding to the next one.
struct TabIndicator: UIViewRepresentable {
    let index: Int, count: Int
    let spacing: CGFloat
    let motion: Bool

    func makeUIView(context: Context) -> TabIndicatorView { TabIndicatorView(count: count, spacing: spacing) }

    func updateUIView(_ view: TabIndicatorView, context: Context) { view.move(to: index, animated: motion) }
}

final class TabIndicatorView: UIView {
    private let oval = CALayer()
    private let count: Int, spacing: CGFloat
    private var index = 0

    init(count: Int, spacing: CGFloat) {
        self.count = count
        self.spacing = spacing
        super.init(frame: .zero)
        isUserInteractionEnabled = false
        oval.backgroundColor = UIColor(Palette.paper).cgColor
        oval.cornerCurve = .continuous
        layer.addSublayer(oval)
    }

    required init?(coder: NSCoder) { fatalError("not used") }

    private var cell: CGFloat { (bounds.width - spacing * CGFloat(count - 1)) / CGFloat(count) }
    private var middle: CGFloat { (cell + spacing) * CGFloat(index) + cell / 2 }

    override func layoutSubviews() {
        super.layoutSubviews()
        Glide.withoutImplicit {
            oval.bounds = CGRect(x: 0, y: 0, width: cell, height: bounds.height)
            oval.position = CGPoint(x: middle, y: bounds.midY)
            oval.cornerRadius = min(cell, bounds.height) / 2
        }
    }

    func move(to next: Int, animated: Bool) {
        guard next != index else { return }
        index = next
        guard animated, bounds.width > 0 else { setNeedsLayout(); return }
        Glide.animate(oval, "position.x", to: middle, Glide.spring(response: 0.32, damping: 0.82))
    }
}
