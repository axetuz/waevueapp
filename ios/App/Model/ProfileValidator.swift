import Foundation

/// Turns a downloaded subscription into the rows the tunnel can run.
enum ProfileValidator {
    /// Parses the text, keeps the allowed countries and checks every profile with the core.
    static func rows(from text: String, permitted: NSArray) throws -> JArray {
        let parsed = try Subscription.parse(text)
        if isPlaceholder(parsed) { throw WaevueApi.Failure(status: 424, code: "PLACEHOLDER") }
        if parsed.count == 0 { throw WaevueApi.Failure(status: 422, code: "NO_PROFILES") }
        let allowed = ordered(parsed, permitted)
        if allowed.count == 0 { throw WaevueApi.Failure(status: 422, code: "NO_MATCH") }
        return checked(allowed)
    }

    /// The mobile API controls availability and ordering. Credentials come only from the subscription.
    static func ordered(_ rows: NSArray, _ countries: NSArray) -> JArray {
        let result = JArray()
        var seen = Set<String>()
        for case let country as NSDictionary in countries {
            let code = country.text("code").trimmed.uppercased()
            guard code.fullMatch("[A-Z]{2}"), seen.insert(code).inserted else { continue }
            for case let row as JObject in rows where Subscription.leadingFlag(row.obj("config")) == code {
                row["code"] = code
                result.add(row)
            }
        }
        return result
    }

    private static func isPlaceholder(_ rows: NSArray) -> Bool {
        rows.count > 0 && rows.allSatisfy { row in
            guard let row = row as? NSDictionary else { return true }
            return Subscription.placeholder(row.obj("config") ?? JObject())
        }
    }

    /// Profiles the core accepts, with unique names.
    private static func checked(_ candidates: NSArray) -> JArray {
        let result = JArray()
        var names = Set<String>()
        for case let row as JObject in candidates {
            guard let config = row.obj("config"), isRunnable(config) else { continue }
            let base = row.text("name")
            var name = base, n = 2
            while !names.insert(name).inserted {
                name = "\(base) · \(n)"
                n += 1
            }
            row["name"] = name
            result.add(row)
        }
        return result
    }

    /// Adapts the profile for a phone in place, then builds it in the core from a copy with a test address.
    private static func isRunnable(_ config: JObject) -> Bool {
        do {
            try Subscription.mobileProfile(config)
            let copy = try Json.copy(config)
            try ServerAddress().prepare(copy, validation: true)
            return Core.validate(try Json.data(copy))
        } catch {
            return false
        }
    }
}
