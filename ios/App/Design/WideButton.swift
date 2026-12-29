import SwiftUI

/// The large light button of the Android pages.
struct WideButton: View {
    let title: String
    var color: Color = Palette.paper
    var text: Color = .black
    var enabled = true
    let action: () -> Void
    var body: some View {
        Button(action: action) {
            Text(title).font(.system(size: 17, weight: .semibold)).foregroundStyle(text)
                .frame(maxWidth: .infinity, minHeight: 52)
                .contentShape(Capsule())
                .glass(Capsule(), tint: color)
        }
        .buttonStyle(PressStyle())
        .disabled(!enabled)
        .opacity(enabled ? 1 : 0.5)
        .padding(.top, 14)
    }
}
