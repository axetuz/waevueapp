import SwiftUI

struct ServersView: View {
    @EnvironmentObject private var model: AppModel
    @EnvironmentObject private var servers: ServerList
    @EnvironmentObject private var vpn: Vpn
    @Environment(\.router) private var router

    var body: some View {
        GeometryReader { geo in
            ScrollView {
                ZStack(alignment: .top) {
                    list
                        .frame(width: 340)
                        .padding(.vertical, 18)
                        // A short list sits in the middle under the header, a long one scrolls from the top.
                        .frame(maxWidth: .infinity, minHeight: geo.size.height - tabHeaderHeight)
                        .padding(.top, tabHeaderHeight)
                    TabHeader()
                }
            }
            .refreshable { whenSettled { model.refresh(force: true) } }
        }
    }

    private var list: some View {
        let selected = servers.position
        return VStack(spacing: 12) {
            Text("Серверы").font(.system(size: 28, weight: .semibold))
            HStack(spacing: 10) {
                ToolButton(title: servers.loading ? "Обновление…" : "Обновить серверы") {
                    whenSettled { model.refresh(force: true) }
                }
                ToolButton(title: servers.pinging ? "Замер…" : "Измерить пинг") {
                    whenSettled { servers.measureAll() }
                }
                .disabled(servers.pinging || !servers.canConnect)
            }
            if let error = servers.error {
                Text(error).font(.system(size: 14)).multilineTextAlignment(.center).padding(.horizontal, 8)
            }
            VStack(spacing: 12) {
                ForEach(0..<servers.count, id: \.self) { position in
                    let entry = servers.entry(at: position)
                    if servers.isChain(position) {
                        CascadePicker {
                            if servers.select(position) { router.tab = .home }
                        }
                    } else {
                        ServerRow(flag: entry?.flag ?? ServerList.autoFlag, name: entry?.name ?? "Автоподключение",
                                  ping: entry.flatMap { servers.pings[$0.name] }, selected: position == selected) {
                            if servers.select(position) { router.tab = .home }
                        }
                        .equatable()
                    }
                }
            }
            .glassGroup(spacing: 0)
        }
    }

    private func whenSettled(_ action: () -> Void) {
        if vpn.settled { action() } else { model.show("Дождитесь подключения") }
    }
}

private struct ToolButton: View {
    let title: String
    let action: () -> Void
    @Environment(\.isEnabled) private var enabled

    var body: some View {
        Button(action: action) {
            Text(title).font(.system(size: 15, weight: .medium)).foregroundStyle(.white)
                .frame(maxWidth: .infinity, minHeight: 46)
                .contentShape(Capsule())
                .glass(Capsule())
        }
        .buttonStyle(PressStyle())
        .opacity(enabled ? 1 : 0.5)
    }
}
