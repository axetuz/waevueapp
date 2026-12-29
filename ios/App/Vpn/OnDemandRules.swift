import Foundation
import NetworkExtension

/// The networks where «Постоянная VPN» connects by itself. By default all of them.
struct OnDemandRules: Codable, Equatable {
    enum Wifi: Int, Codable, CaseIterable { case any, except, only, never }

    var wifi = Wifi.any
    /// Wi-Fi names for `except` and `only`, compared by iOS letter for letter.
    var networks: [String] = []
    var cellular = true
    /// What happens in the other networks: the VPN is turned off, or left as it is.
    var disconnects = true

    // MARK: Storage

    private static let key = "onDemandRules"

    static var saved: OnDemandRules {
        guard let data = Prefs.string(key).data(using: .utf8) else { return OnDemandRules() }
        return (try? JSONDecoder().decode(OnDemandRules.self, from: data)) ?? OnDemandRules()
    }

    func save() {
        guard let data = try? JSONEncoder().encode(self) else { return }
        Prefs.set(String(decoding: data, as: UTF8.self), Self.key)
    }

    // MARK: Meaning

    var needsNetworks: Bool { wifi == .except || wifi == .only }
    /// The VPN connects by itself in every network.
    var everywhere: Bool { cellular && (wifi == .any || (wifi == .except && networks.isEmpty)) }
    var nowhere: Bool { !cellular && (wifi == .never || (wifi == .only && networks.isEmpty)) }

    var summary: String {
        if everywhere { return "Во всех сетях" }
        if nowhere { return "Ни в одной сети" }
        let names = networks.count == 1 ? "«\(networks[0])»" : "выбранных: \(networks.count)"
        let place: String
        switch wifi {
        case .any: place = "Wi-Fi"
        case .except: place = networks.isEmpty ? "Wi-Fi" : "Wi-Fi, кроме \(names)"
        case .only: place = networks.isEmpty ? "" : networks.count == 1 ? "Wi-Fi \(names)" : "Wi-Fi из \(names)"
        case .never: place = ""
        }
        return [cellular ? "Мобильная сеть" : "", place].filter { !$0.isEmpty }.joined(separator: " · ")
    }

    /// iOS takes the first rule that matches the current network. An empty list of names would match
    /// every Wi-Fi, so a rule with names is made only when there are some.
    var system: [NEOnDemandRule] {
        var rules: [NEOnDemandRule] = []
        switch wifi {
        case .any: rules.append(rule(true, .wiFi))
        case .except:
            if !networks.isEmpty { rules.append(rule(false, .wiFi, networks)) }
            rules.append(rule(true, .wiFi))
        case .only:
            if !networks.isEmpty { rules.append(rule(true, .wiFi, networks)) }
            rules.append(rule(false, .wiFi))
        case .never: rules.append(rule(false, .wiFi))
        }
        // Everything that is not Wi-Fi, a wired adapter too, follows the choice for the mobile network.
        rules.append(rule(cellular, .any))
        return rules
    }

    private func rule(_ connects: Bool, _ interface: NEOnDemandRuleInterfaceType, _ names: [String] = []) -> NEOnDemandRule {
        let rule = connects ? NEOnDemandRuleConnect() : disconnects ? NEOnDemandRuleDisconnect() : NEOnDemandRuleIgnore()
        rule.interfaceTypeMatch = interface
        if !names.isEmpty { rule.ssidMatch = names }
        return rule
    }
}
