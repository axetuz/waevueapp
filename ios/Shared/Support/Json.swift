import Foundation

/// Profiles are edited in place, as with org.json on Android: mutable containers keep reference semantics.
typealias JObject = NSMutableDictionary

typealias JArray = NSMutableArray

enum Json {
    struct Invalid: Error {}

    static func parse(_ data: Data) throws -> Any {
        try JSONSerialization.jsonObject(with: data, options: [.mutableContainers, .fragmentsAllowed])
    }

    static func parse(_ text: String) throws -> Any {
        try parse(Data(text.utf8))
    }

    static func object(_ data: Data) throws -> JObject {
        guard let value = try parse(data) as? JObject else { throw Invalid() }
        return value
    }

    static func data(_ value: Any) throws -> Data {
        guard JSONSerialization.isValidJSONObject(value) else { throw Invalid() }
        return try JSONSerialization.data(withJSONObject: value, options: [.withoutEscapingSlashes])
    }

    static func copy(_ value: JObject) throws -> JObject {
        try object(data(value))
    }

    static func isBool(_ value: Any?) -> Bool {
        guard let number = value as? NSNumber else { return false }
        return CFGetTypeID(number) == CFBooleanGetTypeID()
    }
}

extension NSDictionary {
    func str(_ key: String) -> String? { self[key] as? String }
    /// Like optString: the value when it is a string, otherwise the fallback.
    func text(_ key: String, _ fallback: String = "") -> String { self[key] as? String ?? fallback }
    func obj(_ key: String) -> JObject? { self[key] as? JObject }
    func arr(_ key: String) -> JArray? { self[key] as? JArray }
    func num(_ key: String) -> Int? {
        guard let number = self[key] as? NSNumber, !Json.isBool(number) else { return nil }
        return number.intValue
    }
    func int64(_ key: String) -> Int64? {
        guard let number = self[key] as? NSNumber, !Json.isBool(number) else { return nil }
        return number.int64Value
    }
    func flag(_ key: String) -> Bool { (self[key] as? NSNumber).map { Json.isBool($0) && $0.boolValue } ?? false }
    func has(_ key: String) -> Bool { self[key] != nil && !(self[key] is NSNull) }
    /// The first non-empty string among the keys, trimmed.
    func first(_ keys: String...) -> String {
        for key in keys {
            if let value = self[key] as? String {
                let trimmed = value.trimmingCharacters(in: .whitespacesAndNewlines)
                if !trimmed.isEmpty { return trimmed }
            }
        }
        return ""
    }
}

extension NSArray {
    func obj(_ i: Int) -> JObject? { i >= 0 && i < count ? self[i] as? JObject : nil }
}
