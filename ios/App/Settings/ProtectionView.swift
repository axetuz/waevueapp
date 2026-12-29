import SwiftUI

/// «Системная защита»: the iOS counterpart of always-on VPN with lockdown.
struct ProtectionView: View {
    @EnvironmentObject private var vpn: Vpn
    @State private var onDemand = true
    @State private var lockdown = false

    var body: some View {
        Page(title: "Системная защита") {
            Panel {
                ToggleRow(icon: "arrow.triangle.2.circlepath", title: "Постоянная VPN",
                          detail: "Переподключение при смене сети и после перезагрузки", isOn: $onDemand)
                if onDemand {
                    Rule()
                    LinkRow(icon: "wifi", title: "Правила On Demand", detail: vpn.rules.summary, value: Route.onDemand)
                }
                Rule()
                ToggleRow(icon: "lock.shield", title: "Блокировать соединения без VPN",
                          detail: "Трафик только через туннель", isOn: $lockdown)
            }
            .onChange(of: onDemand) { value in
                guard value != vpn.onDemand else { return }
                Task { await vpn.setOnDemand(value) }
            }
            .onChange(of: lockdown) { value in
                guard value != vpn.lockdown else { return }
                Task { await vpn.setLockdown(value) }
            }
            Note("Постоянная VPN включена по умолчанию: iOS сам подключает туннель снова при смене сети, после сбоя и перезагрузки. В каких сетях это делать, задают правила On Demand. «Отключиться» приостанавливает её до следующего подключения.")
            Note("Блокировка не выпускает трафик мимо туннеля, пока VPN не подключён. Локальная сеть остаётся доступной. Изменения применяются сразу или при следующем подключении.")
        }
        .onAppear { onDemand = vpn.onDemand; lockdown = vpn.lockdown }
    }
}
