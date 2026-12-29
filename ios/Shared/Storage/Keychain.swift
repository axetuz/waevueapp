import CryptoKit
import Foundation
import Security

/// Keychain items shared through the access group, readable after the first unlock so the
/// extension can start while the phone is locked.
enum Keychain {
    /// The shared group needs the keychain-access-groups entitlement. Unsigned builds (the simulator
    /// without a team) lack it and every call fails with errSecMissingEntitlement; they fall back to
    /// the app's default group, which is enough there because the extension does not run.
    private static let lock = NSLock()
    private static var groupMissing = false

    private static func query(_ account: String, shared: Bool) -> [String: Any] {
        var query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: "app.waevue",
            kSecAttrAccount as String: account,
        ]
        if shared, let group = Shared.keychainGroup { query[kSecAttrAccessGroup as String] = group }
        return query
    }

    /// Runs the call with the shared group, and once more without it when the entitlement is missing.
    private static func perform(_ account: String, _ call: ([String: Any]) -> OSStatus) -> OSStatus {
        lock.lock()
        let missing = groupMissing
        lock.unlock()
        if !missing && Shared.keychainGroup != nil {
            let status = call(query(account, shared: true))
            guard status == errSecMissingEntitlement else { return status }
            lock.lock()
            groupMissing = true
            lock.unlock()
        }
        let status = call(query(account, shared: false))
        lock.lock()
        lastStatus = status
        lock.unlock()
        return status
    }

    /// The last result of a call without the shared group, for diagnostics and error messages.
    private(set) static var lastStatus: OSStatus = errSecSuccess

    /// Writes, reads and removes a test item. Returns the first failing status or errSecSuccess.
    static func probe() -> OSStatus {
        let data = Data("probe".utf8)
        guard write("probe", data) else { return lastStatus == errSecSuccess ? errSecIO : lastStatus }
        guard read("probe") == data else { return errSecItemNotFound }
        remove("probe")
        return errSecSuccess
    }

    static func read(_ account: String) -> Data? {
        var result: AnyObject?
        let status = perform(account) { base in
            var query = base
            query[kSecReturnData as String] = true
            query[kSecMatchLimit as String] = kSecMatchLimitOne
            return SecItemCopyMatching(query as CFDictionary, &result)
        }
        guard status == errSecSuccess else { return nil }
        return result as? Data
    }

    @discardableResult
    static func write(_ account: String, _ data: Data) -> Bool {
        let update: [String: Any] = [kSecValueData as String: data,
                                     kSecAttrAccessible as String: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly]
        let status = perform(account) { base in
            let status = SecItemUpdate(base as CFDictionary, update as CFDictionary)
            guard status == errSecItemNotFound else { return status }
            var add = base
            add.merge(update) { $1 }
            return SecItemAdd(add as CFDictionary, nil)
        }
        return status == errSecSuccess
    }

    /// The item and the status of the lookup, so a missing item can be told from a keychain that
    /// is unavailable (locked, no entitlement). shared: false looks only in the app's default group.
    static func lookup(_ account: String, shared: Bool? = nil) -> (Data?, OSStatus) {
        var result: AnyObject?
        let run: ([String: Any]) -> OSStatus = { base in
            var query = base
            query[kSecReturnData as String] = true
            query[kSecMatchLimit as String] = kSecMatchLimitOne
            return SecItemCopyMatching(query as CFDictionary, &result)
        }
        let status = shared == false ? run(query(account, shared: false)) : perform(account, run)
        return (status == errSecSuccess ? result as? Data : nil, status)
    }

    /// Adds an item and never replaces one that exists: errSecDuplicateItem then.
    static func add(_ account: String, _ data: Data) -> OSStatus {
        perform(account) { base in
            var add = base
            add[kSecValueData as String] = data
            add[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
            return SecItemAdd(add as CFDictionary, nil)
        }
    }

    @discardableResult
    static func remove(_ account: String) -> Bool {
        let status = perform(account) { SecItemDelete($0 as CFDictionary) }
        return status == errSecSuccess || status == errSecItemNotFound
    }

    /// For diagnostics: whether items live in the group shared with the extension.
    static var sharedGroup: Bool {
        lock.lock()
        defer { lock.unlock() }
        return !groupMissing && Shared.keychainGroup != nil
    }
}
