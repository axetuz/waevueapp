import SwiftUI

/// The rules of one action.
struct RuleListView: View {
    let group: Int
    @State private var rows: [(rule: String, detail: String)] = []

    var body: some View {
        Page(title: RuleStore.actions[group]) {
            NavigationLink(value: Route.rule(group: group, old: nil)) { AddRuleLabel() }.buttonStyle(PressStyle())
            if rows.isEmpty {
                Note("Здесь появятся добавленные сайты, сети и списки.")
            } else {
                Panel {
                    ForEach(rows.indices, id: \.self) { i in
                        if i > 0 { Rule(inset: 16) }
                        LinkRow(icon: nil, title: rows[i].rule, detail: rows[i].detail,
                                value: Route.rule(group: group, old: rows[i].rule))
                    }
                }
                .padding(.top, 6)
            }
        }
        .onAppear { read(GeoCatalog.loaded) }
        .task { read(await GeoCatalog.load()) }
    }

    private func read(_ catalog: GeoCatalog?) {
        rows = RuleStore.entries(group).map { ($0, catalog?.problem($0) ?? Rules.explain($0, catalog)) }
    }
}
