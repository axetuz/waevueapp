import SwiftUI

/// The floating tab bar: Liquid Glass with a tinted indicator on iOS 26, a blurred oval before it.
struct TabBar: View {
    @ObservedObject var router: Router
    @Environment(\.motion) private var motion
    /// The buttons have fixed sizes, so the height is known: pages end above the bar by it.
    static let height: CGFloat = 88
    private static let spacing: CGFloat = 6

    private var shown: Tab { router.nearTab ?? router.tab }

    var body: some View {
        HStack(spacing: Self.spacing) {
            ForEach(Tab.allCases, id: \.self) { button($0) }
        }
        .background {
            TabIndicator(index: shown.rawValue, count: Tab.allCases.count, spacing: Self.spacing, motion: motion)
        }
        .padding(5)
        .animation(motion ? .easeOut(duration: 0.2) : nil, value: shown)
        .frame(maxWidth: 360)
        .barSurface()
        .padding(.horizontal, 16)
        .padding(.vertical, 10)
    }

    private func button(_ tab: Tab) -> some View {
        let selected = shown == tab
        return Button { router.tab = tab } label: {
            VStack(spacing: 3) {
                Image(systemName: tab.icon)
                    .font(.system(size: IconSize.tab, weight: .medium))
                    .symbolRenderingMode(.hierarchical)
                Text(tab.title).font(.system(size: 11, weight: .semibold))
            }
            .foregroundStyle(selected ? Palette.dark : .white)
            .frame(maxWidth: .infinity, minHeight: 58)
            .contentShape(Capsule())
        }
        .buttonStyle(PressStyle())
        .accessibilityLabel(tab.title)
        .accessibilityAddTraits(selected ? .isSelected : [])
    }
}
