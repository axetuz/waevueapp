import Foundation
import UIKit

/// The device id lives in the keychain, so it survives reinstalls
/// as ANDROID_ID survives app updates.
struct SubscriptionDevice: Equatable {
    static let key = "subscriptionDevice"
    let host: String
    private let scope: String

    init(source: String, account: String) throws {
        guard let url = URL(string: source), let host = url.host?.lowercased() else { throw Http.Failure() }
        self.host = host
        scope = Hash.sha256(Shared.api + "\n" + account + "\n" + host + ":" + String(url.port ?? -1))
    }

    /// The subscription needs the device id, so it is always sent without asking. Only a Debug build
    /// can turn it off for one subscription, to test how the provider answers without it.
    var allowed: Bool { Prefs.string(Self.key) != Self.off + scope }
    private static let off = "off:"

    func permit(_ allow: Bool) {
        #if !DEBUG
        if !allow { return }
        #endif
        Prefs.set(allow ? nil : Self.off + scope, Self.key)
    }

    private static let idLock = NSLock()
    private static var cachedId: String?

    /// One random id per device, kept in the keychain «this device only»: it survives reinstalls,
    /// is not synced through iCloud and is not restored onto another phone from a backup, so two
    /// devices never share it. It is created only when the keychain says there is none; any other
    /// keychain failure sends no HWID rather than a new one, which would take another device slot.
    static func deviceId() throws -> String {
        idLock.lock()
        defer { idLock.unlock() }
        if let cachedId { return cachedId }
        let key = "deviceId"
        func decode(_ data: Data?) -> String? {
            guard let data, let id = String(data: data, encoding: .utf8), UUID(uuidString: id) != nil else { return nil }
            return id
        }
        var (data, status) = Keychain.lookup(key)
        if status == errSecItemNotFound && Keychain.sharedGroup {
            // An unsigned build kept it in the default group: move it, do not make a new one.
            let (local, localStatus) = Keychain.lookup(key, shared: false)
            if let id = decode(local) {
                let added = Keychain.add(key, Data(id.utf8))
                guard added == errSecSuccess || added == errSecDuplicateItem else { throw Vault.KeychainFailure() }
                (data, status) = Keychain.lookup(key)
                if decode(data) == nil { data = local; status = errSecSuccess }
            } else if localStatus != errSecItemNotFound {
                throw Vault.KeychainFailure()
            }
        }
        if let id = decode(data) { cachedId = id; return id }
        guard status == errSecItemNotFound else { throw Vault.KeychainFailure() }
        let fresh = UUID().uuidString.lowercased()
        let added = Keychain.add(key, Data(fresh.utf8))
        if added == errSecDuplicateItem, let id = decode(Keychain.lookup(key).0) { cachedId = id; return id }
        guard added == errSecSuccess else { throw Vault.KeychainFailure() }
        cachedId = fresh
        return fresh
    }

    /// The first characters of the HWID, for the diagnostics.
    func hwidPreview() -> String? {
        guard let value = try? header() else { return nil }
        return String(value.prefix(10)) + "…"
    }

    func header() throws -> String? {
        guard allowed else { return nil }
        return Hash.sha256("waevue-v1\n" + scope + "\n" + (try Self.deviceId()))
    }

    struct Refused: Error { let missing: Bool }

    static func check(_ response: Http.Response) throws {
        func on(_ name: String) -> Bool { response.header(name)?.lowercased() == "true" }
        let missing = on("x-hwid-not-supported")
        if missing || on("x-hwid-max-devices-reached") || on("x-hwid-limit") { throw Refused(missing: missing) }
    }
}
