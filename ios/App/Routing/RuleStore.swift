import Foundation

/// The user's own rules in the settings: three groups, one for each action. Port of RuleStore.java.
enum RuleStore {
    static let actions = ["Блокировать", "Через VPN", "Напрямую без VPN"]
    private static let limit = 16000

    static func entries(_ group: Int) -> [String] { Rules.split(Prefs.string("routes." + Routes.keys[group])) }

    /// Puts the rules into a group. A rule stands in one group only; old is the edited one, or nil.
    static func save(_ rules: [String], group: Int, replacing old: String?, from: Int) throws {
        var texts: [String] = []
        for i in actions.indices {
            var list = entries(i)
            let place = i == from ? old.flatMap { list.firstIndex(of: $0) } : nil
            if let place { list.remove(at: place) }
            list.removeAll { item in rules.contains { $0.caseInsensitiveCompare(item) == .orderedSame } }
            // An edited rule keeps its place in the list.
            if i == group { list.insert(contentsOf: rules, at: min(place ?? list.count, list.count)) }
            let text = list.joined(separator: "\n")
            if text.utf16.count > limit { throw Rules.Invalid(message: "Список заполнен") }
            _ = try Rules.parse(text)
            texts.append(text)
        }
        for i in actions.indices { Prefs.set(texts[i], "routes." + Routes.keys[i]) }
    }

    static func remove(_ rule: String, group: Int) {
        var list = entries(group)
        if let place = list.firstIndex(of: rule) { list.remove(at: place) }
        Prefs.set(list.joined(separator: "\n"), "routes." + Routes.keys[group])
    }
}
