import SwiftUI

struct AddRuleLabel: View {
    var body: some View {
        Text("Добавить правило").font(.system(size: 17, weight: .semibold)).foregroundStyle(.black)
            .frame(maxWidth: .infinity, minHeight: 52)
            .contentShape(Capsule())
            .glass(Capsule(), tint: Palette.paper)
            .padding(.top, 14)
    }
}
