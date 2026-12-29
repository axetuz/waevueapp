import SwiftUI

/// Built-in rules, the ad block and the user's own rules. Port of SitesPage.java.
private let applyNote = "Изменения применятся при следующем подключении."

struct SitesView: View {
    @State private var mask = Routes.mask
    @State private var ads = Prefs.bool(Prefs.ads, false)
    @State private var counts = [0, 0, 0]
    @State private var tooLarge = false

    var body: some View {
        Page(title: "Сайты и IP-адреса") {
            Heading("Встроенные правила")
            Panel {
                ForEach(Routes.presets.indices, id: \.self) { i in
                    let bit = 1 << i
                    ToggleRow(icon: "globe", title: Routes.presets[i],
                              detail: i == 0 ? "Российские IP и домены заблокированы" : nil,
                              isOn: Binding(get: { mask & bit != 0 }, set: { on in
                        let next = i == 0 ? 1 : (on ? (mask & ~1) | bit : mask & ~bit)
                        mask = next == 0 ? 1 : next
                        Prefs.set(mask, "routeMask")
                    }))
                }
            }
            Note("Российские IP и домены заблокированы, пока выключена «Россия напрямую». Первый режим выбирается отдельно. При конфликте правил локальной сети действует блокировка.")
            Note("При прямом соединении трафик идёт вне туннеля.")
            Panel {
                ToggleRow(icon: "shield.slash", title: "Блокировка рекламы", detail: "GeoSite category-ads-all", isOn: $ads)
            }
            .padding(.top, 8)
            .onChange(of: ads) { Prefs.set($0, Prefs.ads) }
            Note("Реклама и трекеры блокируются до правил VPN и прямого доступа.")
            Heading("Мои правила")
            Panel {
                ForEach(0..<3, id: \.self) { group in
                    if group > 0 { Rule() }
                    LinkRow(icon: ["xmark.circle", "lock.shield", "arrow.up.right.square"][group], title: RuleStore.actions[group],
                            detail: counts[group] == 0 ? "Нет правил" : "Правил · \(counts[group])", value: Route.rules(group))
                }
            }
            NavigationLink(value: Route.rule(group: 1, old: nil)) { AddRuleLabel() }.buttonStyle(PressStyle())
            if tooLarge {
                Note("В правилах очень много адресов. iOS даёт VPN около 50 МБ памяти, и туннель может не запуститься: "
                     + "оставьте меньше крупных стран GeoIP.", color: Palette.red)
            }
            Note("Сайты, адреса и готовые списки GeoSite и GeoIP. Блокировку России без режима «Россия напрямую» нельзя отменить личными правилами. Сначала проверяется блокировка, затем VPN и прямой доступ. " + applyNote)
        }
        .onAppear { read(GeoCatalog.loaded) }
        // By the time a rule is typed its hints are ready.
        .task { read(await GeoCatalog.load()) }
    }

    private func read(_ catalog: GeoCatalog?) {
        let rules = (0..<3).map(RuleStore.entries)
        counts = rules.map(\.count)
        tooLarge = catalog?.tooLarge(rules.flatMap { $0 }) ?? false
    }
}
