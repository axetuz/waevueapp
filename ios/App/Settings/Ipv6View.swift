import SwiftUI

struct Ipv6View: View {
    @EnvironmentObject private var vpn: Vpn
    @State private var selected = Ipv6.mode

    var body: some View {
        Page(title: "IPv6") {
            Choices(options: Ipv6.modes, selected: selected) { index in
                guard index != Ipv6.mode else { return }
                selected = index
                Prefs.set(index, Ipv6.modeKey)
                Ipv6.forget()
                // Rebuild the tunnel right away; traffic stays blocked while it switches.
                if vpn.state == .running, let live = vpn.status.ipv6, live != Ipv6.enabled(server: vpn.status.current) {
                    vpn.reconnect { _ in }
                }
            }
            Note("Автоматически: IPv6 включается, только если он есть в вашей сети и работает через выбранный сервер. Это проверяется после подключения. Если сервер не отвечает по IPv6, туннель пересобирается без него. Без IPv6 приложения сразу переходят на IPv4 и не ждут таймаутов.")
            Note("На iOS IPv6 всегда проходит через туннель, чтобы не обходить VPN. Когда IPv6 выключен, такие соединения сразу закрываются.")
        }
    }
}
