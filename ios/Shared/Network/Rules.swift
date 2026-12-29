import Foundation

/// The text of routing rules: how the user writes them, how they are stored and how the core reads them.
/// Domains: example.org or domain: (with subdomains), full:, keyword:, regexp:, geosite:list[@attribute].
/// Addresses: an IP, a network, geoip:ru and geoip:!ru for everything else.
enum Rules {
    struct Invalid: Error, LocalizedError {
        let message: String
        var errorDescription: String? { message }
    }

    static let limit = 512
    private static let regexp = "regexp:"

    private static func isRegexp(_ rule: String) -> Bool { rule.lowercased().hasPrefix(regexp) }

    /// Stored rules stand on lines of their own. Older versions also split them by commas and spaces,
    /// which a regular expression may contain.
    static func split(_ text: String) -> [String] {
        text.components(separatedBy: .newlines).flatMap { line -> [String] in
            let line = line.trimmed
            if isRegexp(line) { return [line] }
            return line.components(separatedBy: separators).filter { !$0.isEmpty }
        }
    }
    private static let separators = CharacterSet.whitespaces.union(CharacterSet(charactersIn: ","))

    /// One rule from what the user typed or pasted: a link becomes its site.
    static func clean(_ text: String) throws -> String {
        // The keyboard makes one dash of two, as in xn--p1ai.
        var rule = text.trimmed.replacingOccurrences(of: "-", with: "--")
        if isRegexp(rule) { return regexp + String(rule.dropFirst(regexp.count)).trimmed }
        rule = rule.lowercased()
        for scheme in ["https://", "http://"] where rule.hasPrefix(scheme) {
            // Not URLComponents: before iOS 17 it does not read names in other alphabets.
            var host = String(rule.dropFirst(scheme.count).prefix { !"/?#".contains($0) })
            if host.hasPrefix("[") {
                host = String(host.dropFirst().prefix { $0 != "]" })
            } else {
                host = String(host.prefix { $0 != ":" || host.contains("@") })
            }
            guard !host.isEmpty, !host.contains("@") else { throw Invalid(message: "Проверьте ссылку") }
            rule = host
        }
        if rule.hasPrefix("*.") { rule.removeFirst(2) }
        if rule.hasSuffix("."), !rule.fullMatch("[0-9.]+") { rule.removeLast() }
        if rule.isEmpty { throw Invalid(message: "Укажите сайт, адрес или категорию") }
        return rule
    }

    /// The rule as the core reads it: names in other alphabets are encoded.
    static func encoded(_ rule: String) -> String {
        if rule.hasPrefix(regexp) { return rule }
        var value = rule.lowercased(), prefix = ""
        for kind in ["domain:", "full:"] where value.hasPrefix(kind) {
            prefix = kind
            value.removeFirst(kind.count)
        }
        if value.utf8.allSatisfy({ $0 < 128 }) { return prefix + value }
        return prefix + Punycode.host(value)
    }

    /// Checks the rules of one group and sorts them for the core.
    static func parse(_ text: String) throws -> (domains: [String], ips: [String]) {
        var domains: [String] = [], ips: [String] = []
        for rule in split(text) {
            if domains.count + ips.count >= limit { throw Invalid(message: "Максимум \(limit) правил") }
            let ready = encoded(rule)
            switch Core.ruleKind(ready) {
            case .domain: domains.append(ready)
            case .address: ips.append(ready)
            case .invalid: throw Invalid(message: "Проверьте «\(rule.prefix(40))»")
            }
        }
        return (domains, ips)
    }
}
