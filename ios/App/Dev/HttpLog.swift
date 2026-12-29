import SwiftUI

/// The app's own requests: method, path without ids and parameters, status and time. No headers or bodies.
final class HttpLog: ObservableObject {
    static let shared = HttpLog()
    static let limit = 50

    struct Entry: Identifiable {
        let id = UUID()
        let date = Date()
        let method: String
        let path: String
        let status: Int
        let ms: Int
        let failure: String?

        var ok: Bool { failure == nil && (200..<300).contains(status) }
        var summary: String { "\(status > 0 ? String(status) : "ERR") · \(ms) мс · \(path)" }
    }

    @Published private(set) var entries: [Entry] = []
    @Published var paused = false

    var latest: Entry? { entries.first }

    func record(_ request: URLRequest, status: Int, started: Date, failure: Error?) {
        guard DevMode.enabled, !paused else { return }
        let entry = Entry(method: request.httpMethod ?? "GET", path: Self.label(request.url), status: status,
                          ms: Int(Date().timeIntervalSince(started) * 1000),
                          failure: failure.map { ($0 as NSError).localizedDescription })
        DispatchQueue.main.async {
            self.entries.insert(entry, at: 0)
            if self.entries.count > Self.limit { self.entries.removeLast(self.entries.count - Self.limit) }
        }
    }

    func clear() { entries = [] }

    /// Only Waevue paths are shown, with ids replaced; the subscription and other hosts are named, not spelled out.
    static func label(_ url: URL?) -> String {
        guard let url else { return "-" }
        let text = url.absoluteString
        if text.hasPrefix(Shared.api) {
            let path = url.path.dropFirst(URL(string: Shared.api)?.path.count ?? 0)
            return path.split(separator: "/").map { part in
                let s = String(part)
                return s.count >= 16 || s.fullMatch(".*\\d{3,}.*") ? ":id" : s
            }.reduce("") { $0 + "/" + $1 }
        }
        if url.path.contains("/account/avatars/") { return "Аватар" }
        return "Подписка"
    }
}
