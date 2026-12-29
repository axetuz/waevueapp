import SwiftUI

/// «Настройки → Live-активность».
struct LiveActivityView: View {
    @EnvironmentObject private var vpn: Vpn
    @State private var enabled = LiveActivity.enabled
    @State private var options = ActivityPrefs.options.map { Prefs.bool($0.key, $0.fallback) }

    var body: some View {
        Page(title: "Live-активность") {
            Panel {
                ToggleRow(icon: "platter.filled.top.and.arrow.up.iphone", title: "Показывать при подключении",
                          detail: "Экран блокировки и Dynamic Island", isOn: $enabled)
            }
            .onChange(of: enabled) { value in
                Prefs.set(value, ActivityPrefs.enabled)
                LiveActivity.shared.sync(vpn, force: true)
            }
            if enabled {
                Heading("Что показывать")
                Panel {
                    ForEach(ActivityPrefs.options.indices, id: \.self) { i in
                        if i > 0 { Rule(inset: 16) }
                        ToggleRow(icon: nil, title: ActivityPrefs.options[i].title, isOn: $options[i])
                    }
                }
                .onChange(of: options) { values in
                    for (i, value) in values.enumerated() { Prefs.set(value, ActivityPrefs.options[i].key) }
                    LiveActivity.shared.sync(vpn, force: true)
                }
            }
            if !LiveActivity.allowed {
                Note("Live-активности выключены в iOS. Включите их в «Настройки → Waevue → Live Activities».", color: Palette.red)
            }
            Note("Активность появляется при подключении и исчезает после отключения. Время подключения идёт само, а трафик обновляется, пока открыто приложение: iOS не даёт расширению VPN менять активность.")
        }
    }
}
