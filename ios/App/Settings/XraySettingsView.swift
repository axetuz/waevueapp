import SwiftUI

struct XraySettingsView: View {
    private static let sizes = [1280, 1360, 1400, 1420, 1500]
    @State private var mtu = Prefs.mtu

    var body: some View {
        Page(title: "Настройки Xray") {
            Panel {
                LinkRow(icon: "doc.text", title: "Журнал Xray", detail: XrayLogView.summary, value: Route.log)
            }
            Heading("MTU туннеля")
            Choices(options: Self.sizes.map(String.init), selected: Self.sizes.firstIndex(of: mtu) ?? -1) { index in
                mtu = Self.sizes[index]
                Prefs.set(mtu, Prefs.mtuKey)
            }
            Note("По умолчанию 1400. Изменения применятся при следующем подключении.")
        }
    }
}
