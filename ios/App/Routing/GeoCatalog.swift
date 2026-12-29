import Foundation

/// The categories of geoip.dat and geosite.dat: what the hints offer and what a rule may name.
final class GeoCatalog {
    struct Category {
        let ip: Bool
        let code: String, title: String
        /// The title for the search.
        let search: String
        let count: Int
        let attributes: [String]
        var rule: String { (ip ? "geoip:" : "geosite:") + code }
    }

    /// The best known lists, the most useful first: an empty search shows them in this order.
    private static let known = [
        ("category-ads-all", "Реклама и трекеры"), ("category-ru", "Сайты России"),
        ("category-gov-ru", "Госсайты России"), ("category-bank-ru", "Банки России"),
        ("category-media-ru", "СМИ России"), ("google", "Google"), ("youtube", "YouTube"), ("telegram", "Телеграм"),
        ("whatsapp", "WhatsApp, Ватсап"), ("instagram", "Инстаграм"), ("facebook", "Фейсбук"), ("twitter", "Твиттер"),
        ("x", "X, Твиттер"), ("tiktok", "ТикТок"), ("discord", "Дискорд"), ("openai", "OpenAI, ChatGPT"),
        ("anthropic", "Anthropic, Claude"), ("category-ai-!cn", "Нейросети"), ("netflix", "Нетфликс"),
        ("spotify", "Спотифай"), ("twitch", "Твич"), ("steam", "Стим"), ("category-games", "Игры"),
        ("category-social-media-!cn", "Социальные сети"), ("category-communication", "Мессенджеры и звонки"),
        ("category-entertainment", "Развлечения, видео и музыка"), ("category-porn", "Сайты для взрослых"),
        ("category-finance", "Финансы"), ("category-cryptocurrency", "Криптовалюты"),
        ("category-dev", "Для разработчиков"), ("category-ecommerce", "Магазины"),
        ("category-public-tracker", "Торрент-трекеры"), ("category-speedtest", "Проверка скорости"),
        ("category-vpnservices", "VPN-сервисы"), ("category-ip-geo-detect", "Определение страны по IP"),
        ("github", "GitHub"), ("microsoft", "Microsoft, Windows"), ("apple", "Apple, iCloud"), ("amazon", "Amazon"),
        ("cloudflare", "Cloudflare"), ("yandex", "Яндекс"), ("vk", "ВКонтакте"), ("mailru", "Mail.ru"),
        ("ozon", "Озон"), ("wildberries", "Вайлдберриз"), ("avito", "Авито"), ("sberbank", "Сбербанк"),
        ("kinopoisk", "Кинопоиск"), ("tld-ru", "Домены .ru, .рф, .su"), ("private", "Локальные имена"),
        ("cn", "Китай"), ("geolocation-cn", "Сайты Китая"), ("geolocation-!cn", "Всё, кроме Китая")
    ]
    private static let titles = Dictionary(uniqueKeysWithValues: known)
    private static let order = ["private", "ru", "ua", "by", "kz", "us", "de", "nl", "fi", "gb", "fr", "tr", "cn"]
    private static let attributes = ["ads": "только реклама", "telemetry": "только сбор данных",
                                     "cn": "только доступное из Китая", "!cn": "только недоступное из Китая"]
    private static let russian = Locale(identifier: "ru_RU")

    // MARK: Loading

    @MainActor private(set) static var loaded: GeoCatalog?
    private static let queue = DispatchQueue(label: "app.waevue.geo", qos: .userInitiated)

    /// Reads the lists once, in the background. nil when they cannot be read: the rules can still be typed.
    @MainActor static func load() async -> GeoCatalog? {
        if let loaded { return loaded }
        let catalog = await withCheckedContinuation { done in
            queue.async { done.resume(returning: Core.geoIndex().map(GeoCatalog.init)) }
        }
        if loaded == nil { loaded = catalog }
        return loaded
    }

    let sites: [Category], countries: [Category]
    private let all: [String: Category]

    init(_ text: String) {
        var sites: [Category] = [], countries: [Category] = []
        for line in text.split(separator: "\n") {
            let part = line.split(separator: "\t").map(String.init)
            guard part.count > 2, let count = Int(part[2]) else { continue }
            let ip = part[0] == "ip", title = Self.title(ip: ip, part[1])
            let category = Category(ip: ip, code: part[1], title: title, search: title.lowercased(), count: count,
                                    attributes: part.count > 3 ? part[3].components(separatedBy: ",") : [])
            if ip { countries.append(category) } else { sites.append(category) }
        }
        all = Dictionary((sites + countries).map { ($0.rule, $0) }, uniquingKeysWith: { first, _ in first })
        self.sites = Self.sorted(sites, Self.known.map(\.0))
        self.countries = Self.sorted(countries, Self.order)
    }

    /// The known ones in their order, then the rest by name.
    private static func sorted(_ list: [Category], _ order: [String]) -> [Category] {
        let places = Dictionary(uniqueKeysWithValues: order.enumerated().map { ($1, $0) })
        return list.map { (places[$0.code] ?? order.count, $0.title.isEmpty ? $0.code : $0.title, $0) }
            .sorted { ($0.0, $0.1) < ($1.0, $1.1) }.map(\.2)
    }

    // MARK: Questions

    func find(ip: Bool, _ code: String) -> Category? { all[(ip ? "geoip:" : "geosite:") + code] }

    /// Why the core would refuse the category of a rule, or nil.
    func problem(_ rule: String) -> String? {
        let ip = rule.hasPrefix("geoip:")
        guard ip || rule.hasPrefix("geosite:") else { return nil }
        let parts = rule.dropFirst(ip ? 6 : 8).components(separatedBy: "@")
        let code = ip && parts[0].hasPrefix("!") ? String(parts[0].dropFirst()) : parts[0]
        guard let category = find(ip: ip, code) else {
            return "В " + (ip ? "GeoIP нет страны" : "GeoSite нет списка") + " «\(code)»"
        }
        return parts.dropFirst().first { !category.attributes.contains($0) }.map { "У списка «\(code)» нет отметки @\($0)" }
    }

    /// iOS gives a VPN about 50 MB. The lists of sites fit all together, the largest countries do not:
    /// 680 000 networks took 45 MB, 1 100 000 took 56.
    func tooLarge(_ rules: [String]) -> Bool {
        let codes = Set(rules.filter { $0.hasPrefix("geoip:") }.map { $0.dropFirst(6).replacingOccurrences(of: "!", with: "") })
        return codes.reduce(0) { $0 + (find(ip: true, $1)?.count ?? 0) } > 500_000
    }

    static func title(ip: Bool, _ code: String) -> String {
        if !ip { return titles[code] ?? "" }
        if code == "private" { return "Локальная сеть" }
        return code.count == 2 ? russian.localizedString(forRegionCode: code.uppercased()) ?? code : code
    }

    static func attribute(_ key: String) -> String { attributes[key] ?? "@" + key }

    static func size(_ category: Category) -> String {
        let n = category.count
        return number.string(from: n as NSNumber)! + " "
            + (category.ip ? plural(n, "сеть", "сети", "сетей") : plural(n, "запись", "записи", "записей"))
    }

    private static let number: NumberFormatter = {
        let format = NumberFormatter()
        format.locale = russian
        format.numberStyle = .decimal
        return format
    }()

    private static func plural(_ n: Int, _ one: String, _ few: String, _ many: String) -> String {
        if (11...14).contains(n % 100) { return many }
        return n % 10 == 1 ? one : (2...4).contains(n % 10) ? few : many
    }
}

extension Rules {
    /// What a rule covers, in words. "" while it is not finished.
    static func explain(_ rule: String, _ catalog: GeoCatalog?) -> String {
        let parts = rule.split(separator: ":", maxSplits: 1, omittingEmptySubsequences: false).map(String.init)
        let kind = parts.count > 1 ? parts[0] : "", value = parts.last ?? ""
        switch Core.ruleKind(encoded(rule)) {
        case .invalid: return ""
        case .address:
            if kind != "geoip" { return rule.contains("/") ? "Сеть" : "Один адрес" }
            return value.hasPrefix("!") ? "Все адреса, кроме: " + GeoCatalog.title(ip: true, String(value.dropFirst()))
                : "Адреса: " + GeoCatalog.title(ip: true, value)
        case .domain:
            switch kind {
            case "geosite": return sites(value, catalog)
            case "full": return "Только этот домен, без поддоменов"
            case "keyword": return "Все домены, в имени которых есть «\(value)»"
            case "regexp": return "Домены по регулярному выражению"
            default: return "Домен и все поддомены"
            }
        }
    }

    private static func sites(_ value: String, _ catalog: GeoCatalog?) -> String {
        let parts = value.components(separatedBy: "@"), title = GeoCatalog.title(ip: false, parts[0])
        var text = [title.isEmpty ? "Список сайтов" : title]
        if parts.count > 1 { text += parts.dropFirst().map(GeoCatalog.attribute) }
        else if let found = catalog?.find(ip: false, parts[0]) { text.append(GeoCatalog.size(found)) }
        return text.joined(separator: " · ")
    }
}
