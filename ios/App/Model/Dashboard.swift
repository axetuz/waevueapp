import Foundation
import UIKit

final class Dashboard {
    let nickname: String, key: String, days: String, picture: String, history: String
    var plan: String, balance: String
    var avatar: UIImage?

    init(_ data: NSDictionary) throws {
        guard let user = data.obj("user"), let id = user.str("id") else { throw Json.Invalid() }
        let nick = user.first("displayUsername", "username")
        nickname = nick.isEmpty ? user.first("name") : "@" + nick.regexReplaceFirst("^@+", with: "")
        picture = user.first("image")
        history = TrafficHistory.file(user: id)
        let vpn = data.obj("subscription")
        key = vpn?.first("presetKey") ?? ""
        plan = vpn == nil ? "Нет тарифа" : key.isEmpty ? "Подписка" : key
        days = vpn == nil ? "-" : Dashboard.remaining(vpn!.first("expireAt"), now: Date())
        balance = Dashboard.money(user["balance"])
    }

    static func money(_ value: Any?) -> String {
        guard let value, !(value is NSNull) else { return "-" }
        let text = (value as? NSNumber)?.stringValue ?? (value as? String) ?? ""
        guard text.fullMatch("-?[0-9]+(\\.[0-9]{1,6})?"), let amount = Decimal(string: text, locale: Locale(identifier: "en_US_POSIX")),
              abs(amount) <= 1_000_000_000 else { return "-" }
        var shown = "\(amount)"
        if shown.contains(".") {
            while shown.hasSuffix("0") { shown.removeLast() }
            if shown.hasSuffix(".") { shown.removeLast() }
        }
        return shown.replacingOccurrences(of: ".", with: ",") + " ₽"
    }

    static func remaining(_ expiry: String, now: Date) -> String {
        let parser = ISO8601DateFormatter()
        parser.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        var date = parser.date(from: expiry)
        if date == nil {
            parser.formatOptions = [.withInternetDateTime]
            date = parser.date(from: expiry)
        }
        guard let date else { return "-" }
        let seconds = Int64(date.timeIntervalSince(now))
        if seconds <= 0 { return "Истекла" }
        let n = (seconds + 86399) / 86400
        let word = n % 100 >= 11 && n % 100 <= 14 ? "дней" : n % 10 == 1 ? "день" : (2...4).contains(n % 10) ? "дня" : "дней"
        return "\(n) \(word)"
    }
}
