import Foundation

extension String {
    var ns: NSString { self as NSString }
    var whole: NSRange { NSRange(location: 0, length: utf16.count) }

    /// Full match, like Java's String.matches.
    func fullMatch(_ pattern: String) -> Bool {
        guard let re = try? NSRegularExpression(pattern: "^(?:" + pattern + ")$", options: [.dotMatchesLineSeparators]) else { return false }
        return re.firstMatch(in: self, range: whole) != nil
    }

    func regexReplace(_ pattern: String, with template: String, options: NSRegularExpression.Options = []) -> String {
        guard let re = try? NSRegularExpression(pattern: pattern, options: options) else { return self }
        return re.stringByReplacingMatches(in: self, range: whole, withTemplate: template)
    }

    func regexReplaceFirst(_ pattern: String, with template: String) -> String {
        guard let re = try? NSRegularExpression(pattern: pattern),
              let match = re.firstMatch(in: self, range: whole) else { return self }
        return ns.replacingCharacters(in: match.range, with: re.replacementString(for: match, in: self, offset: 0, template: template))
    }

    func regexSplit(_ pattern: String, limit: Int = 0) -> [String] {
        guard let re = try? NSRegularExpression(pattern: pattern) else { return [self] }
        var parts: [String] = []
        var start = 0
        for match in re.matches(in: self, range: whole) {
            if limit > 0 && parts.count == limit - 1 { break }
            if match.range.length == 0 { continue }
            parts.append(ns.substring(with: NSRange(location: start, length: match.range.location - start)))
            start = match.range.location + match.range.length
        }
        parts.append(ns.substring(from: start))
        if limit == 0 { while parts.last == "" && parts.count > 1 { parts.removeLast() } }
        return parts
    }

    var trimmed: String { trimmingCharacters(in: .whitespacesAndNewlines) }
}
