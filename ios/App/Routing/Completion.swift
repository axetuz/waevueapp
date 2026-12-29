import Foundation

/// What the rule being typed may become: prefixes, lists of sites, countries and attributes.
struct Completion {
    struct Hint {
        /// The text of the field after the choice.
        let text: String, detail: String
        var flag = ""
    }

    private static let prefixes = [
        ("geosite:", "Готовый список сайтов: реклама, соцсети, сервисы"), ("geoip:", "Все адреса страны"),
        ("domain:", "Домен и его поддомены"), ("full:", "Только этот домен"),
        ("keyword:", "Слово в имени сайта"), ("regexp:", "Регулярное выражение"),
    ]

    private(set) var hints: [Hint] = []
    /// How many more fit the text.
    private(set) var more = 0
    // Up to 1800 may fit. Only those that are shown are made.
    private var found: [() -> Hint] = []

    static let none = Completion()
    private init() {}

    /// catalog: nil while the lists are being read.
    init(_ typed: String, _ catalog: GeoCatalog?, limit: Int = 8) {
        let text = typed.trimmed.lowercased()
        if !text.isEmpty && text.utf8.allSatisfy({ (46...58).contains($0) }) || text.contains("://") { return } // 0-9 . : /
        let parts = text.split(separator: ":", maxSplits: 1, omittingEmptySubsequences: false).map(String.init)
        if parts.count < 2 {
            for (prefix, detail) in Self.prefixes where prefix.hasPrefix(text) { found.append { Hint(text: prefix, detail: detail) } }
            if let catalog, text.count > 1 { everywhere(text, catalog) }
        } else if let catalog, parts[0] == "geosite" {
            if parts[1].contains("@") { attributes(parts[1], catalog) } else { categories(catalog.sites, parts[1]) }
        } else if let catalog, parts[0] == "geoip" {
            let except = parts[1].hasPrefix("!")
            categories(catalog.countries, except ? String(parts[1].dropFirst()) : parts[1], except ? "!" : "")
        }
        hints = found.prefix(limit).map { $0() }
        more = found.count - hints.count
        // The only hint that is already there says nothing new.
        if found.count == 1 && hints[0].text == text { hints = [] }
        found = []
    }

    /// Without a prefix: «россия», «telegram» or a site such as youtube.com find their lists.
    private mutating func everywhere(_ text: String, _ catalog: GeoCatalog) {
        let labels = text.split(separator: ".").map(String.init)
        if text.contains(".") {
            let name = text.hasSuffix(".") ? labels.last : labels.dropLast().last
            if let name, let site = catalog.find(ip: false, name) { found.append { Self.hint(site) } }
            return
        }
        let before = found
        categories(catalog.countries, text)
        // Two letters are a country, longer words are more often a service.
        guard text.count > 2 else { return categories(catalog.sites, text) }
        let countries = found.dropFirst(before.count).prefix(3)
        found = before
        categories(catalog.sites, text)
        found.insert(contentsOf: countries, at: min(before.count + 3, found.count))
    }

    private mutating func categories(_ list: [GeoCatalog.Category], _ text: String, _ sign: String = "") {
        // Inside a rank the list keeps its own order: the known categories first.
        var ranks = [[GeoCatalog.Category]](repeating: [], count: 5)
        for category in list {
            if let rank = text.isEmpty ? 1 : Self.rank(category, text) { ranks[rank].append(category) }
        }
        for category in ranks.joined() {
            found.append { Self.hint(category, sign) }
            if category.code == text {
                for key in category.attributes {
                    found.append { Hint(text: category.rule + "@" + key, detail: GeoCatalog.attribute(key)) }
                }
            }
        }
    }

    /// 0 is the best match.
    private static func rank(_ category: GeoCatalog.Category, _ text: String) -> Int? {
        if category.code == text { return 0 }
        // A country is asked for by its name, a list by its code.
        let named = category.search.hasPrefix(text), coded = category.code.hasPrefix(text)
        if named || coded { return (category.ip ? named : coded) ? 1 : 2 }
        guard category.code.contains(text) || category.search.contains(text) else { return nil }
        return category.search.contains(" " + text) || category.code.contains("-" + text) ? 3 : 4
    }

    private static func hint(_ category: GeoCatalog.Category, _ sign: String = "") -> Hint {
        let size = GeoCatalog.size(category)
        let title = (sign.isEmpty ? "" : "Все, кроме: ") + category.title
        return Hint(text: (category.ip ? "geoip:" + sign : "geosite:") + category.code,
                    detail: title.isEmpty ? size : title + " · " + size,
                    flag: category.ip && category.code.count == 2 ? Subscription.flag(category.code.uppercased()) : "")
    }

    private mutating func attributes(_ value: String, _ catalog: GeoCatalog) {
        var parts = value.components(separatedBy: "@")
        let typed = parts.removeLast(), before = parts.joined(separator: "@")
        guard let category = catalog.find(ip: false, parts[0]) else { return }
        for key in category.attributes where key.hasPrefix(typed) && !parts.dropFirst().contains(key) {
            found.append { Hint(text: "geosite:" + before + "@" + key, detail: GeoCatalog.attribute(key)) }
        }
    }
}
