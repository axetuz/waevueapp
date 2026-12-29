import SwiftUI

/// Pages pushed over the tabs, as Submenu pages on Android.
enum Route: Hashable {
    case settings, login, registration, account, device, logout
    case updates, ping, xray, log, dns, ipv6, sites, rules(Int), rule(group: Int, old: String?)
    case protection, onDemand, netcheck, stats
    case dev, http, liveActivity, appUpdate, forgot
}

extension Route {
    @ViewBuilder var page: some View {
        switch self {
        case .settings: SettingsView()
        case .login: LoginView()
        case .registration: RegistrationView()
        case .account: AccountView()
        case .device: DeviceAccessView()
        case .logout: LogoutView()
        case .updates: UpdatesView()
        case .ping: PingModeView()
        case .xray: XraySettingsView()
        case .log: XrayLogView()
        case .dns: DnsView()
        case .ipv6: Ipv6View()
        case .sites: SitesView()
        case .rules(let group): RuleListView(group: group)
        case .rule(let group, let old): RuleEditorView(group: group, old: old)
        case .protection: ProtectionView()
        case .onDemand: OnDemandView()
        case .netcheck: NetCheckView()
        case .stats: StatsView()
        case .dev: DevView()
        case .http: HttpLogView()
        case .liveActivity: LiveActivityView()
        case .appUpdate: AppUpdateView()
        case .forgot: ForgotPasswordView()
        }
    }
}
