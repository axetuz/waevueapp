import Foundation

/// The subtitles of the settings rows.
struct SettingsSummary: Equatable {
    var updates = "", ping = "", dns = "", ipv6 = "", routes = "", activity = "", release = ""
}

extension SettingsSummary {
    @MainActor init(_ vpn: Vpn) {
        updates = ServerRefresher.intervals[ServerRefresher.interval]
        ping = AutoSelect.modes[AutoSelect.mode]
        dns = Dns.current().joined(separator: " · ")
        ipv6 = Self.ipv6(vpn)
        routes = Routes.summary
        activity = LiveActivity.enabled ? "При подключении" : "Выключена"
        release = AppUpdate.summary
    }

    /// The IPv6 mode, with the automatic decision spelled out.
    @MainActor private static func ipv6(_ vpn: Vpn) -> String {
        let mode = Ipv6.mode
        if mode != 0 { return Ipv6.modes[mode] }
        if !Ipv6.network() { return "Авто · выключен, в сети нет IPv6" }
        if vpn.state == .running, let live = vpn.status.ipv6 {
            return live ? "Авто · включён" : "Авто · выключен, сервер не поддерживает"
        }
        return "Авто · включён"
    }
}
