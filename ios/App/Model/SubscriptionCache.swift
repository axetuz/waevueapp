import Foundation

/// The checked servers kept on the device for one subscription link.
struct SubscriptionCache {
    private let source: String
    private let digest: String
    /// Rows checked last time, nil when they came from another link.
    private let rows: JArray?

    init(source: String) {
        self.source = source
        let saved = Servers.cache()
        let same = saved.text("source") == source
        digest = saved.text("digest")
        rows = same ? saved.arr("rows") ?? JArray() : nil
        if !same { Vault.remove(Vault.account) }
    }

    func entries(permitted: NSArray) -> [ServerEntry] {
        rows.map { Servers.entries(ProfileValidator.ordered($0, permitted)) } ?? []
    }

    /// Checks the downloaded text and stores the result.
    func update(_ text: String, permitted: NSArray) throws -> JArray {
        // Checking a profile builds a whole Xray instance in this process. When neither the subscription
        // nor the allowed countries changed, the rows checked last time are used as they are.
        let countries = (try? Json.data(permitted)).map { String(decoding: $0, as: UTF8.self) } ?? ""
        let next = Hash.sha256(Shared.version + "\n" + countries + "\n" + text)
        let valid: JArray
        if let rows, rows.count > 0, digest == next {
            valid = rows
        } else {
            valid = try ProfileValidator.rows(from: text, permitted: permitted)
            Core.trim()
        }
        if valid.count == 0 {
            Vault.remove(Vault.account)
            throw WaevueApi.Failure(status: 422, code: "UNSUPPORTED")
        }
        try Servers.write(source: source, rows: valid, digest: next)
        return valid
    }
}
