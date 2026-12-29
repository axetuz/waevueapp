import SwiftUI

/// «Профиль → Настройки → Для разработчиков».
struct DevView: View {
    @EnvironmentObject private var model: AppModel
    @EnvironmentObject private var servers: ServerList
    @EnvironmentObject private var membership: Membership
    @EnvironmentObject private var vpn: Vpn
    @EnvironmentObject private var meter: TrafficMeter
    @Environment(\.router) private var router
    @ObservedObject private var log = HttpLog.shared
    @ObservedObject private var stats = DevStats.shared
    @AppStorage(DevMode.monitorKey, store: Shared.defaults) private var monitor = false
    @State private var tick = 0
    @State private var keychain = Keychain.probe()
    private let timer = Timer.publish(every: 2, on: .main, in: .common).autoconnect()

    var body: some View {
        Page(title: "Для разработчиков") {
            Text(console)
                .font(.system(size: 13, design: .monospaced))
                .foregroundStyle(Color(red: 0.62, green: 0.95, blue: 0.8))
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(16)
                .background(Color(red: 0.09, green: 0.106, blue: 0.106), in: RoundedRectangle(cornerRadius: 18, style: .continuous))
                .padding(.top, 12)
                .textSelection(.enabled)
            Panel {
                ToggleRow(icon: "gauge.with.dots.needle.67percent", title: "Монитор статистики",
                          detail: "Перемещаемое мини-окно поверх экранов", isOn: $monitor)
                Rule()
                LinkRow(icon: "arrow.left.arrow.right", title: "HTTP-ответы",
                        detail: log.paused ? "Пауза" : log.latest?.summary ?? "Пока нет запросов", value: Route.http)
                Rule()
                LinkRow(icon: "doc.text", title: "Журнал Xray", detail: XrayLogView.summary, value: Route.log)
                Rule()
                ActionRow(icon: "arrow.clockwise", title: "Обновить серверы", detail: servers.loading ? "Загрузка…" : nil) {
                    model.refresh(force: true)
                }
                if let device = membership.device {
                    Rule()
                    ActionRow(icon: "cpu", title: device.allowed ? "Отключить HWID" : "Включить HWID", detail: device.host) {
                        if !device.allowed { model.permitDevice(true) }
                        else if DevMode.debugBuild { router.push(.device) }
                        else { model.show("Отключение HWID доступно только в Debug-сборке") }
                    }
                }
            }
            Note("Режим разработчика показывает состояние ядра и запросы самого приложения. Журнал хранится только в памяти: метод, путь без параметров и идентификаторов, код и время ответа.")
            if !DevMode.debugBuild {
                WideButton(title: "Выключить режим разработчика", color: Palette.panel, text: Palette.red) {
                    Prefs.set(false, DevMode.key)
                    Prefs.set(false, DevMode.monitorKey)
                    router.pop()
                }
            }
        }
        .onReceive(timer) { _ in tick += 1 }
        .onAppear { stats.start() }
        .onDisappear { stats.stop() }
    }

    private var console: String {
        _ = tick
        let names = ["Отключён", "Запускается", "Подключён", "Заблокирован", "Остановка"]
        let status = vpn.status, load = meter.reading
        let (down, up) = vpn.traffic
        return [
            "DEV  \(Shared.version) (\(Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String ?? "?"))  /  iOS \(UIDevice.current.systemVersion)",
            "Сборка   \(DevMode.debugBuild ? "Debug" : "Release")",
            "Xray 26.11.9 · \(names[vpn.state.rawValue])\(vpn.switching ? " · смена" : "")",
            "Сервер   \(status.current ?? "-")",
            "Выход    \(status.exitIp ?? "-") \(status.exitCountry ?? "")",
            "Пинг     \(status.ping > 0 ? "\(status.ping) мс" : "-")",
            "Трафик   ↓ \(Bytes.format(down)) · ↑ \(Bytes.format(up))",
            "── Нагрузка приложения",
            "CPU      \(DevStats.percent(stats.app.cpu)) · потоков \(stats.app.threads)",
            "ОЗУ      \(Bytes.format(stats.app.memory)) · пик \(Bytes.format(stats.peakMemory))",
            "ПЗУ      \(stats.app.storage >= 0 ? Bytes.format(stats.app.storage) : "…") · свободно \(stats.app.free >= 0 ? Bytes.format(stats.app.free) : "…")",
            "── Расширение VPN",
            vpn.state == .off ? "не запущено" : "CPU \(DevStats.percent(load.cpu)) · ОЗУ \(load.memory >= 0 ? Bytes.format(load.memory) : "-") из ~50 МБ · потоков \(load.threads)",
            "──",
            "Профили  \(servers.entries.count) · \(servers.loading ? "загрузка" : "готово")",
            "HWID     \(membership.device?.allowed == true ? (membership.device?.hwidPreview() ?? "ошибка Keychain") : "отключён")",
            "Модель   \(DeviceInfo.model)",
            "UA       \(DeviceInfo.userAgent)",
            "MTU      \(Prefs.mtu)",
            "DNS      \(Dns.current().joined(separator: " / "))",
            "Keychain \(Keychain.sharedGroup ? "общая группа" : "без группы") · запись \(keychain == errSecSuccess ? "OK" : String(keychain))",
            "API      \(Shared.api)",
            servers.error ?? vpn.error ?? status.error ?? "Ошибок нет",
        ].joined(separator: "\n")
    }
}
