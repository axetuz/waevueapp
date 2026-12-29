import SwiftUI

/// «Настройки → Обновление приложения».
struct AppUpdateView: View {
    @ObservedObject private var update = AppUpdate.shared
    @Environment(\.openURL) private var openURL
    @State private var automatic = AppUpdate.automatic

    var body: some View {
        Page(title: "Обновление приложения") {
            Panel {
                RowLabel(icon: "app.badge", title: "Waevue \(Shared.version)", detail: "Сборка \(AppUpdate.build)") { EmptyView() }
                Rule()
                ToggleRow(icon: "clock.arrow.circlepath", title: "Проверять автоматически", detail: "При запуске и раз в 6 часов", isOn: $automatic)
                    .onChange(of: automatic) { AppUpdate.setAutomatic($0) }
            }
            if let release = update.available {
                Heading("Доступна версия \(release.version)")
                if release.required { Note("Это обязательное обновление: установленная версия может перестать работать.", color: Palette.red) }
                if !release.notes.isEmpty { Note(release.notes) }
                if let url = release.url {
                    WideButton(title: release.size > 0 ? "Установить · \(Bytes.format(release.size))" : "Установить") { openURL(url) }
                } else {
                    Note("Ссылка на установку не указана. Обновите приложение через TestFlight или Xcode.")
                }
            }
            if let message = update.message { Note(message) }
            WideButton(title: update.checking ? "Проверка…" : "Проверить обновления", color: Palette.panel, text: .white,
                       enabled: !update.checking) { update.check() }
        }
    }
}
