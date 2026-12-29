import SwiftUI

struct SettingsView: View {
    @EnvironmentObject private var vpn: Vpn
    /// Read when the page appears, also on the way back from a subpage, and not on every redraw.
    @State private var summary = SettingsSummary()

    var body: some View {
        Page(title: "Настройки") {
            AccountSection()
            ConnectionSection(summary: summary)
            RoutingSection(summary: summary)
            AppSection(summary: summary)
            LogoutButton()
            VersionSection()
        }
        .onAppear(perform: update)
        .onChange(of: vpn.state) { _ in update() }
        .onChange(of: vpn.status.ipv6) { _ in update() }
    }

    private func update() {
        let next = SettingsSummary(vpn)
        if next != summary { summary = next }
    }
}

// MARK: - Sections

private struct AccountSection: View {
    @EnvironmentObject private var model: AppModel
    @EnvironmentObject private var signIn: SignIn
    @EnvironmentObject private var membership: Membership

    var body: some View {
        Panel {
            if signIn.account != nil {
                LinkRow(icon: "person.crop.circle", title: "Настройки аккаунта", detail: "Имя, никнейм и фото", value: Route.account)
                if membership.registrationRequired {
                    Rule()
                    ActionRow(icon: "checkmark.shield", title: "Включить HWID", detail: "Отключён в диагностике") { model.permitDevice(true) }
                }
            } else {
                LinkRow(icon: "arrow.right.circle", title: "Вход в Waevue", value: Route.login)
            }
        }
    }
}

private struct ConnectionSection: View {
    let summary: SettingsSummary
    @EnvironmentObject private var servers: ServerList
    @State private var auto = Prefs.bool(Prefs.auto, true)

    var body: some View {
        Heading("Подключение")
        Panel {
            ToggleRow(icon: "bolt", title: "Автоподключение", detail: "Строка вверху списка стран", isOn: $auto)
                .onChange(of: auto) { servers.setAutomatic($0) }
            Rule()
            LinkRow(icon: "server.rack", title: "Автообновление серверов", detail: summary.updates, value: Route.updates)
            Rule()
            LinkRow(icon: "chart.bar", title: "Способ пинга", detail: summary.ping, value: Route.ping)
            Rule()
            LinkRow(icon: "slider.horizontal.3", title: "Xray", detail: "MTU и журнал", value: Route.xray)
            Rule()
            LinkRow(icon: "globe", title: "DNS", detail: summary.dns, value: Route.dns)
            Rule()
            LinkRow(icon: "network", title: "IPv6", detail: summary.ipv6, value: Route.ipv6)
        }
        Note("Автоподключение выбирает сервер с наименьшим пингом выбранным способом и проверяет его через прокси. Страну можно сменить без отключения: туннель остаётся, и на время смены трафик блокируется.")
    }
}

private struct RoutingSection: View {
    let summary: SettingsSummary
    @EnvironmentObject private var vpn: Vpn

    var body: some View {
        Heading("Маршрутизация")
        Panel {
            LinkRow(icon: "globe", title: "Сайты и IP-адреса", detail: summary.routes, value: Route.sites)
            Rule()
            LinkRow(icon: "lock.shield", title: "Системная защита",
                    detail: vpn.protection ? "Включена" : vpn.onDemand ? (vpn.rules.everywhere ? "Постоянная VPN" : "Постоянная VPN по правилам") : "Выключена", value: Route.protection)
        }
        Note("Выбор приложений для VPN на iOS доступен только на управляемых устройствах, поэтому через VPN идут все приложения.")
    }
}

private struct AppSection: View {
    let summary: SettingsSummary
    @AppStorage("motion", store: Shared.defaults) private var motion = true
    @Environment(\.router) private var router
    @State private var netCheck = NetCheck.enabled

    var body: some View {
        Heading("Приложение")
        Panel {
            ToggleRow(icon: "sparkles", title: "Анимации", isOn: $motion)
            Rule()
            LinkRow(icon: "platter.filled.top.and.arrow.up.iphone", title: "Live-активность", detail: summary.activity, value: Route.liveActivity)
            Rule()
            LinkRow(icon: "arrow.down.app", title: "Обновление приложения", detail: summary.release, value: Route.appUpdate)
            Rule()
            ToggleRow(icon: "dot.radiowaves.left.and.right", title: "Проверка доступности сети",
                      detail: "Добровольно, напрямую через ваш интернет", isOn: $netCheck)
                .onChange(of: netCheck, perform: changeNetCheck)
                .onAppear { netCheck = NetCheck.enabled }
        }
        Note(ProcessInfo.processInfo.isLowPowerModeEnabled ? "Анимации приостановлены для экономии энергии."
             : "В режиме энергосбережения анимации отключаются автоматически.")
    }

    private func changeNetCheck(_ value: Bool) {
        guard value != NetCheck.enabled else { return }
        if value {
            // Turning it on needs the agreement; leaving the page without it keeps it off.
            netCheck = false
            router.push(.netcheck)
        } else {
            NetCheck.disable()
        }
    }
}

private struct LogoutButton: View {
    @EnvironmentObject private var signIn: SignIn
    @Environment(\.router) private var router

    var body: some View {
        if signIn.account != nil {
            Button { router.push(.logout) } label: {
                Text("Выйти из аккаунта").font(.system(size: 17, weight: .semibold)).foregroundStyle(Palette.red)
                    .frame(maxWidth: .infinity, minHeight: 52)
                    .contentShape(Capsule())
                    .glass(Capsule())
            }
            .buttonStyle(PressStyle())
            .padding(.top, 14)
        }
    }
}

/// The version line. Seven taps on it turn developer mode on, as on Android phones.
private struct VersionSection: View {
    @EnvironmentObject private var model: AppModel
    @Environment(\.router) private var router
    @AppStorage(DevMode.key, store: Shared.defaults) private var unlocked = false
    @State private var taps = 0

    var body: some View {
        if DevMode.debugBuild || unlocked {
            Heading("Для разработчиков")
            Panel {
                LinkRow(icon: "hammer", title: "Диагностика", detail: DevMode.debugBuild ? "Debug-сборка" : "Режим разработчика включён", value: Route.dev)
            }
        }
        Note("Waevue \(Shared.version)   ·   Xray 26.11.9")
            .contentShape(Rectangle())
            .onTapGesture(perform: tapped)
            .onAppear { taps = 0 }
    }

    private func tapped() {
        guard !DevMode.enabled else { router.push(.dev); return }
        taps += 1
        if taps >= 7 {
            unlocked = true
            model.show("Режим разработчика включён")
            router.push(.dev)
        } else if taps >= 4 {
            model.show("Ещё \(7 - taps) - и режим разработчика включится")
        }
    }
}
