import SwiftUI

/// «Системная защита → Правила On Demand»: in which networks iOS starts the VPN by itself.
/// Edits a copy: half of a rule applied at once could drop the running connection.
struct OnDemandView: View {
    @EnvironmentObject private var vpn: Vpn
    @Environment(\.router) private var router
    @State private var rules = OnDemandRules.saved
    @State private var name = ""
    @State private var error: String?

    private static let wifi = ["Во всех сетях", "Во всех, кроме выбранных", "Только в выбранных", "Не подключать"]
    private static let other = ["Отключать VPN", "Не менять состояние VPN"]

    var body: some View {
        Page(title: "Правила On Demand") {
            Note("Выберите, в каких сетях iOS подключает VPN сам.")
            Heading("Wi-Fi")
            Choices(options: Self.wifi, selected: rules.wifi.rawValue) { index in
                rules.wifi = OnDemandRules.Wifi(rawValue: index) ?? .any
                error = nil
            }
            if rules.needsNetworks { networks }
            Heading("Мобильная сеть")
            Panel {
                ToggleRow(icon: "antenna.radiowaves.left.and.right", title: "Подключать в мобильной сети", isOn: $rules.cellular)
            }
            if !rules.everywhere {
                Heading("В остальных сетях")
                Choices(options: Self.other, selected: rules.disconnects ? 0 : 1) { rules.disconnects = $0 == 0 }
                Note(rules.disconnects
                     ? "Там трафик пойдёт без VPN. Подключение вручную iOS тоже может сразу разорвать."
                     : "Включённый VPN продолжит работать, выключенный не включится. Подключиться можно вручную.")
                if vpn.lockdown && rules.disconnects {
                    Note("Включено «Блокировать соединения без VPN»: в этих сетях интернет может не работать.", color: Palette.red)
                }
            }
            if let error { Note(error, color: Palette.red) }
            WideButton(title: "Сохранить", action: save)
            Note("Если VPN подключён, правила применяются сразу, иначе - при следующем подключении.")
        }
    }

    @ViewBuilder private var networks: some View {
        Heading(rules.wifi == .except ? "Сети-исключения" : "Выбранные сети")
        if !rules.networks.isEmpty {
            Panel {
                ForEach(rules.networks, id: \.self) { network in
                    if network != rules.networks.first { Rule(inset: 16) }
                    RowLabel(icon: nil, title: network) {
                        Button { rules.networks.removeAll { $0 == network } } label: {
                            Image(systemName: "minus.circle").font(.system(size: IconSize.row)).foregroundStyle(Palette.red)
                                .frame(width: 44, height: 34).contentShape(Rectangle())
                        }
                        .buttonStyle(PressStyle())
                        .accessibilityLabel("Удалить \(network)")
                    }
                }
            }
        }
        Field(hint: "Название сети Wi-Fi", text: $name)
            .submitLabel(.done)
            .onSubmit { add() }
        WideButton(title: "Добавить сеть", color: Palette.control, text: .white, enabled: !name.trimmed.isEmpty) { add() }
        Note("Введите название точно как в настройках Wi-Fi, с учётом регистра.")
    }

    /// Adds the typed name. False when it cannot be a Wi-Fi name.
    @discardableResult private func add() -> Bool {
        let network = name.trimmed
        guard !network.isEmpty else { return true }
        guard network.utf8.count <= 32 else {
            error = "Слишком длинное название: у сетей Wi-Fi оно не больше 32 байт."
            return false
        }
        if !rules.networks.contains(network) { rules.networks.append(network) }
        name = ""
        error = nil
        return true
    }

    private func save() {
        if rules.needsNetworks {
            // A name left in the field counts: it is easy to forget the button.
            guard add() else { return }
            if rules.networks.isEmpty { error = "Добавьте хотя бы одну сеть Wi-Fi."; return }
        }
        let rules = rules
        Task { await vpn.setRules(rules) }
        router.pop()
    }
}
