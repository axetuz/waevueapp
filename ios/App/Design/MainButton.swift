import SwiftUI

struct MainButton: View {
    let icon: String
    let title: String
    let action: () -> Void
    var body: some View {
        Button(action: action) {
            Label(title, systemImage: icon).font(.system(size: 23, weight: .bold)).foregroundStyle(Palette.dark)
                .frame(width: 250, height: 58)
                .contentShape(Capsule())
                .glass(Capsule(), tint: Palette.paper)
        }
        .buttonStyle(PressStyle())
    }
}
