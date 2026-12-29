import SwiftUI

/// Adds or changes a rule. While it is typed the hints under the field offer how to go on.
struct RuleEditorView: View {
    let group: Int
    let old: String?
    @Environment(\.router) private var router
    @State private var text = ""
    @State private var typing = false
    @State private var action = 1
    @State private var error: String?
    @State private var catalog = GeoCatalog.loaded
    @State private var hints = Completion.none
    @State private var about: String?
    private static let help = "Можно вставить ссылку или несколько правил сразу. «geosite:» - готовые списки сайтов, "
        + "«geoip:» - адреса страны, остальное подскажет поле."

    var body: some View {
        Page(title: old == nil ? "Новое правило" : "Изменить правило") {
            Heading("Сайт, адрес, сеть или список")
            Field(hint: "example.org или geosite:google", text: $text, keyboard: .webSearch, typing: $typing, tab: complete)
            HintList(result: hints, typed: text) { text = $0 }
            Note(about ?? Self.help, color: about == nil ? Palette.muted : Palette.paper)
            Heading("Действие")
            Choices(options: RuleStore.actions, selected: action) { action = $0 }
            Note(error ?? "Если имя сайта скрыто, используйте его IP-адрес.", color: error == nil ? Palette.muted : Palette.red)
            WideButton(title: "Сохранить", action: save)
            if let old {
                WideButton(title: "Удалить правило", color: Palette.panel, text: Palette.red) {
                    RuleStore.remove(old, group: group)
                    router.pop()
                }
            }
        }
        .onAppear {
            if text.isEmpty { text = old ?? "" }
            action = group
            suggest()
        }
        .onChange(of: text) { _ in suggest() }
        .onChange(of: typing) { _ in suggest() }
        .task {
            catalog = await GeoCatalog.load()
            suggest()
        }
    }

    /// Takes the first hint, as the Tab key does.
    private func complete() {
        if let first = hints.hints.first { text = first.text }
    }

    private func suggest() {
        // A saved rule is not a question: the hints wait for the first change.
        hints = typing && text != old ? Completion(text, catalog) : .none
        about = meaning
    }

    private var meaning: String? {
        let rules = Rules.split(text)
        if rules.count > 1 { return "Правил: \(rules.count)" }
        // What is wrong with an unfinished rule is said when saving.
        guard rules.count == 1, let rule = try? Rules.clean(text) else { return nil }
        if let problem = catalog?.problem(rule) { return hints.hints.isEmpty ? problem : nil }
        let words = Rules.explain(rule, catalog)
        return words.isEmpty ? nil : words
    }

    private func save() {
        do {
            var rules: [String] = []
            for part in Rules.split(text) {
                let rule = try Rules.clean(part)
                if !rules.contains(rule) { rules.append(rule) }
            }
            if rules.isEmpty { _ = try Rules.clean("") }
            for rule in rules {
                _ = try Rules.parse(rule)
                if let problem = catalog?.problem(rule) { throw Rules.Invalid(message: problem) }
            }
            try RuleStore.save(rules, group: action, replacing: old, from: group)
            router.pop()
        } catch {
            self.error = (error as? LocalizedError)?.errorDescription ?? "Проверьте адрес"
        }
    }
}
