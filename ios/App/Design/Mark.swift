import SwiftUI

/// The Waevue mark: four parallel strokes.
struct Mark: View {
    var size: CGFloat = 80
    var body: some View {
        Canvas { context, canvas in
            let scale = min(canvas.width / 45, canvas.height / 50)
            var path = Path()
            for (x, y) in [(2.5, 32.0), (3.0, 49.0), (25.0, 29.0), (26.0, 46.0)] {
                path.move(to: CGPoint(x: x * scale, y: y * scale))
                path.addLine(to: CGPoint(x: (x + 16) * scale, y: (y - 28) * scale))
            }
            context.stroke(path, with: .color(.white), lineWidth: 5.5 * scale)
        }
        .frame(width: size * 45 / 80, height: size * 50 / 80)
        .frame(width: size, height: size)
        .accessibilityHidden(true)
    }
}

/// Room the tab header takes at the top.
let tabHeaderHeight: CGFloat = 88

/// The header of the three tabs: the mark at the very same place on each, scrolling with the page.
struct TabHeader<Trailing: View>: View {
    static var height: CGFloat { tabHeaderHeight }
    @ViewBuilder var trailing: Trailing
    var body: some View {
        ZStack(alignment: .trailing) {
            Mark(size: 72).frame(maxWidth: .infinity)
            trailing.padding(.trailing, 14)
        }
        .frame(height: 80)
        .padding(.top, 8)
        .frame(maxWidth: .infinity, alignment: .top)
    }
}

extension TabHeader where Trailing == EmptyView {
    init() { trailing = EmptyView() }
}
