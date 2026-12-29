import SwiftUI

struct HomeView: View {
    var body: some View {
        GeometryReader { geo in
            ScrollView {
                // The controls sit in the exact middle of the screen; the header on top does not push them.
                ZStack(alignment: .top) {
                    HomeControls().frame(maxWidth: .infinity, maxHeight: .infinity)
                    TabHeader()
                }
                .frame(width: geo.size.width, height: max(geo.size.height, 600))
            }
            .scrollIndicators(.hidden)
        }
    }
}

/// Flags, the server's name, the button and the lines around it.
private struct HomeControls: View {
    @EnvironmentObject private var servers: ServerList
    @EnvironmentObject private var signIn: SignIn
    @EnvironmentObject private var membership: Membership
    @EnvironmentObject private var vpn: Vpn
    @Environment(\.router) private var router
    @Environment(\.motion) private var motion

    var body: some View {
        // Empty rows take no space, so the block stays in the exact middle whatever it shows.
        let hint = self.hint, notice = self.notice
        VStack(spacing: 0) {
            FlagStrip(position: servers.position, count: servers.count, flag: servers.flag(at:),
                      select: servers.select, open: { router.tab = .servers })
                .disabled(!canChoose)
                .frame(width: 300, height: 104)
                .accessibilityLabel("Выбрать страну")
            Text(location).font(.system(size: 28, weight: .semibold)).tracking(-0.6)
                .lineLimit(1).minimumScaleFactor(0.7).truncationMode(.tail).frame(maxWidth: 330)
                .padding(.top, 2)
            if let hint {
                Text(hint).font(.system(size: 13)).foregroundStyle(Color(white: 0.62))
                    .lineLimit(2).multilineTextAlignment(.center).frame(maxWidth: 330)
                    .padding(.top, 2)
                    .accessibilityAddTraits(.updatesFrequently)
                    .transition(.opacity)
            }
            if servers.canConnect {
                CascadePicker { _ = servers.select(0) }
                    .frame(width: 300).padding(.top, 10)
            }
            ConnectionButton()
                .frame(width: 300)
                .padding(.top, 16)
            if let notice {
                Text(notice).font(.system(size: 13)).multilineTextAlignment(.center)
                    .frame(maxWidth: 330)
                    .padding(.top, 8)
                    .transition(.opacity)
            }
            if showsTraffic {
                TrafficView().padding(.top, 10).transition(.opacity.combined(with: .offset(y: 12)))
            }
        }
        // `active` too: with a known plan the usage bar is always here and only the counters come and go.
        .animation(motion ? .timingCurve(0.22, 0.05, 0.16, 1, duration: 0.5) : nil, value: [showsTraffic, vpn.active])
        .animation(motion ? .easeOut(duration: 0.26) : nil, value: notice)
        .animation(motion ? .easeOut(duration: 0.26) : nil, value: hint == nil)
    }

    private var canChoose: Bool { vpn.settled || vpn.state == .blocked || vpn.switching }
    private var showsTraffic: Bool { membership.usedBytes >= 0 || vpn.active }

    private var location: String {
        if membership.registrationRequired { return "Доступ к подписке" }
        if servers.entries.isEmpty && signIn.account == nil && !servers.loading { return "Waevue" }
        if servers.chainSelected { return "Мультикаскад" }
        if servers.showsRunning, let current = vpn.status.current { return current }
        return servers.label(at: servers.position)
    }

    /// Exit address and ping of the running session, otherwise a message that needs attention.
    private var hint: String? {
        if servers.showsRunning { return exit }
        if let message = signIn.message { return message }
        return vpn.state == .off ? servers.error ?? vpn.error : nil
    }

    private var exit: String? {
        let status = vpn.status
        let ping = status.ping > 0 ? "\(status.ping) мс" : nil
        guard let ip = status.exitIp else { return ping }
        var address = ip
        // The exit country by Cloudflare: the subscription's flag may name another one.
        if let code = status.exitCountry?.uppercased(), code.count == 2 {
            let country = code == status.currentCode ? "" : Subscription.country(code) + " · "
            address = Subscription.flag(code) + " " + country + ip
        }
        return [address, ping].compactMap { $0 }.joined(separator: " · ")
    }

    private var notice: String? {
        if vpn.switching { return "Смена сервера · трафик заблокирован" }
        if vpn.state == .blocked { return "Трафик заблокирован · выберите другую страну" }
        guard vpn.state == .running else { return nil }
        // The selection changed but the tunnel kept its server (it applies at the next connection).
        if !servers.showsRunning, let current = vpn.status.current { return "Сейчас подключено: " + current }
        return vpn.status.error
    }
}

// A distinct control lets the tab pager yield horizontal swipes over the route.
final class CascadeButton: UIButton {
    var choose: (() -> Void)?
    var removeChain: (() -> Void)?

    override init(frame: CGRect) {
        super.init(frame: frame)
        titleLabel?.font = .systemFont(ofSize: 17, weight: .medium)
        titleLabel?.adjustsFontSizeToFitWidth = true
        addTarget(self, action: #selector(tapped), for: .touchUpInside)
        let swipe = UISwipeGestureRecognizer(target: self, action: #selector(swiped))
        swipe.direction = .left
        addGestureRecognizer(swipe)
    }

    required init?(coder: NSCoder) { fatalError("not used") }
    @objc private func tapped() { choose?() }
    @objc private func swiped() { removeChain?() }
}

private struct CascadeStrip: UIViewRepresentable {
    let title: String
    let choose: () -> Void
    let remove: () -> Void

    func makeUIView(context: Context) -> CascadeButton { CascadeButton(frame: .zero) }
    func updateUIView(_ view: CascadeButton, context: Context) {
        view.setTitle(title, for: .normal)
        view.accessibilityLabel = "Мультикаскад " + title
        view.accessibilityHint = "Смахните влево, чтобы удалить"
        view.choose = choose
        view.removeChain = remove
    }
}

struct CascadePicker: View {
    @EnvironmentObject private var servers: ServerList
    @EnvironmentObject private var vpn: Vpn
    @State private var editing = false
    @State private var deleting = false
    let choose: () -> Void

    var body: some View {
        HStack(spacing: 0) {
            if servers.hasChain {
                CascadeStrip(title: servers.diagram, choose: choose, remove: { deleting = true })
                    .frame(maxWidth: .infinity)
                Button { editing = true } label: {
                    Image(systemName: "pencil").frame(width: 46, height: 46)
                }
                .accessibilityLabel("Изменить мультикаскад")
            } else {
                Button { editing = true } label: {
                    Label("Мультикаскад", systemImage: "plus").frame(maxWidth: .infinity, minHeight: 46)
                }
            }
        }
        .frame(height: 48)
        .foregroundStyle(.white)
        .background(servers.chainSelected ? Color.green.opacity(0.23) : Color.white.opacity(0.09), in: Capsule())
        .overlay(Capsule().stroke(servers.chainSelected ? Color.green.opacity(0.6) : .clear))
        .sheet(isPresented: $editing) { CascadeEditor() }
        .alert("Удалить мультикаскад?", isPresented: $deleting) {
            Button("Удалить", role: .destructive) { servers.deleteChain() }
            Button("Отмена", role: .cancel) {}
        } message: {
            Text(servers.chainSelected && vpn.state != .off
                 ? "VPN будет отключён. Серверы останутся в подписке." : "Серверы останутся в подписке.")
        }
    }
}

private struct CascadeEditor: View {
    @EnvironmentObject private var servers: ServerList
    @EnvironmentObject private var vpn: Vpn
    @Environment(\.dismiss) private var dismiss
    @State private var names = Servers.chain
    @State private var deleting = false

    private var available: [ServerEntry] { servers.entries.filter { !names.contains($0.name) } }

    var body: some View {
        NavigationStack {
            List {
                Section {
                    ForEach(Array(names.enumerated()), id: \.element) { index, name in
                        HStack {
                            Text(servers.flag(for: name)).font(.title2)
                            VStack(alignment: .leading) {
                                Text(index == 0 ? "Вход" : index == names.count - 1 ? "Выход" : "Узел " + String(index + 1))
                                    .font(.caption).foregroundStyle(.secondary)
                                Text(name).font(.subheadline)
                            }
                            Spacer()
                            Button { names.swapAt(index, index - 1) } label: {
                                Image(systemName: "arrow.up").frame(width: 32, height: 44)
                            }.disabled(index == 0).accessibilityLabel("Выше")
                            Button { names.swapAt(index, index + 1) } label: {
                                Image(systemName: "arrow.down").frame(width: 32, height: 44)
                            }.disabled(index + 1 == names.count).accessibilityLabel("Ниже")
                            Button { names.removeAll { $0 == name } } label: {
                                Image(systemName: "xmark").frame(width: 32, height: 44)
                            }.accessibilityLabel("Удалить узел")
                        }
                        .buttonStyle(.borderless)
                    }
                    if !available.isEmpty && names.count < 32 {
                        Menu {
                            ForEach(available, id: \.name) { entry in
                                Button(entry.flag + "  " + entry.name) { names.append(entry.name) }
                            }
                        } label: { Label("Добавить сервер", systemImage: "plus") }
                    }
                } footer: {
                    Text("Выберите от 2 до 32 серверов. Стрелками задайте порядок подключения от входа к выходу.")
                }
                Button("Сохранить и выбрать") {
                    Prefs.set(names, "cascade")
                    if servers.select(0) { dismiss() }
                }.disabled(names.count < 2 || !servers.canConnect || vpn.state == .starting || vpn.state == .stopping)
                if servers.hasChain {
                    Button("Удалить цепочку", role: .destructive) { deleting = true }
                }
            }
            .navigationTitle("Мультикаскад")
            .toolbar { Button("Отмена") { dismiss() } }
            .alert("Удалить мультикаскад?", isPresented: $deleting) {
                Button("Удалить", role: .destructive) { servers.deleteChain(); dismiss() }
                Button("Отмена", role: .cancel) {}
            } message: { Text("При удалении активной цепочки VPN отключится.") }
        }
    }
}
