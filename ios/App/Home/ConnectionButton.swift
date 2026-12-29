import SwiftUI

/// The plug joins when the tunnel runs.
struct ConnectionButton: View {
    @EnvironmentObject private var model: AppModel
    @EnvironmentObject private var servers: ServerList
    @EnvironmentObject private var signIn: SignIn
    @EnvironmentObject private var membership: Membership
    @EnvironmentObject private var vpn: Vpn
    @Environment(\.router) private var router
    @Environment(\.motion) private var motion

    var body: some View {
        let state = vpn.state
        let loading = (servers.loading && state == .off) || state == .starting || state == .stopping
        let running = state == .running && !vpn.switching
        Button {
            model.toggleConnection(login: { router.push(.login) })
        } label: {
            HStack(spacing: 7) {
                if loading && motion {
                    ProgressView().tint(Palette.dark).frame(width: 40, height: 40)
                } else {
                    Plug(progress: running ? 1 : 0).stroke(Color.black, style: StrokeStyle(lineWidth: 3, lineCap: .round, lineJoin: .round))
                        .frame(width: 40, height: 40)
                }
                Text(title(state: state, loading: loading))
                    .font(.system(size: 26, weight: .bold)).foregroundStyle(.black)
                    .lineLimit(1).minimumScaleFactor(0.68)
            }
            .frame(maxWidth: .infinity, minHeight: 70)
            .contentShape(Capsule())
            .glass(Capsule(), tint: running ? Palette.green : Palette.paper)
            .animation(motion ? .timingCurve(0.22, 0.05, 0.16, 1, duration: 0.44) : nil, value: running)
        }
        .buttonStyle(PressStyle())
        .disabled(state == .stopping || (servers.loading && state == .off))
        .accessibilityLabel(state == .starting ? "Отменить подключение" : title(state: state, loading: loading))
    }

    private func title(state: TunnelState, loading: Bool) -> String {
        if state == .stopping { return "Отключение…" }
        if state == .off && loading { return "Загрузка…" }
        if loading { return "Подключение…" }
        if state != .off { return "Отключиться" }
        if membership.registrationRequired { return "Включить HWID" }
        return servers.canConnect ? "Подключиться" : signIn.account == nil ? "Войти" : "Обновить"
    }
}
