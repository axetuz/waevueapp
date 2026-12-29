import SwiftUI

/// A grouped page as Submenu: dark background, scrolling column.
struct Page<Content: View>: View {
    let title: String
    /// Forms (sign-in, registration, password reset): the column sits in the middle of the screen
    /// and the text in it, typed text included, is centred.
    var centered = false
    @ViewBuilder var content: Content
    var body: some View {
        GeometryReader { geo in
            ScrollView {
                column
                    .multilineTextAlignment(centered ? .center : .leading)
                    .padding(.horizontal, 18)
                    .padding(.bottom, 26)
                    .frame(maxWidth: centered ? 420 : 560)
                    .frame(maxWidth: .infinity, minHeight: centered ? geo.size.height : nil)
            }
        }
        .scrollDismissesKeyboard(.interactively)
        .background(Palette.dark.ignoresSafeArea())
        .navigationTitle(title)
        .navigationBarTitleDisplayMode(.inline)
        .nativeBar()
    }

    /// Not a LazyVStack: it guesses the heights of the hidden sections, and on the settings page SwiftUI
    /// kept recounting them without end, which froze the app.
    @ViewBuilder private var column: some View {
        if centered {
            VStack(spacing: 0) { content }
        } else {
            VStack(alignment: .leading, spacing: 0) { content }
        }
    }
}

struct Panel<Content: View>: View {
    @ViewBuilder var content: Content
    var body: some View {
        VStack(spacing: 0) { content }
            .background(Palette.panel.opacity(0.92), in: RoundedRectangle(cornerRadius: 26, style: .continuous))
            .padding(.top, 8)
    }
}

struct Heading: View {
    let text: String
    init(_ text: String) { self.text = text }
    var body: some View {
        Text(text).font(.system(size: 17, weight: .semibold)).foregroundStyle(.white)
            .padding(.top, 22).padding(.horizontal, 12)
    }
}

struct Note: View {
    @Environment(\.multilineTextAlignment) private var alignment
    let text: String
    var color: Color = Palette.muted
    init(_ text: String, color: Color = Palette.muted) { self.text = text; self.color = color }
    var body: some View {
        Text(text).font(.system(size: 14)).foregroundStyle(color)
            .padding(.horizontal, 12).padding(.top, 12)
            .frame(maxWidth: .infinity, alignment: alignment == .center ? .center : .leading)
            .fixedSize(horizontal: false, vertical: true)
    }
}

struct Rule: View {
    var inset: CGFloat = 62
    var body: some View { Rectangle().fill(Color(white: 0.196)).frame(height: 1).padding(.leading, inset) }
}
