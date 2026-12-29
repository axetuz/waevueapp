import CryptoKit
import Foundation
import Security

/// Encrypted files in the App Group container, like Profiles on Android (AES-GCM, slot as AAD).
enum Vault {
    struct Failure: Error {}
    /// The keychain refused a read or write (the status is in Keychain.lastStatus).
    struct KeychainFailure: Error {}
    static let session = "session", account = "account"

    private static func key() throws -> SymmetricKey {
        if let raw = Keychain.read("cacheKey"), raw.count == 32 { return SymmetricKey(data: raw) }
        let key = SymmetricKey(size: .bits256)
        let raw = key.withUnsafeBytes { Data($0) }
        guard Keychain.write("cacheKey", raw) else { throw Failure() }
        return key
    }

    private static func file(_ slot: String) -> URL {
        Shared.container.appendingPathComponent("server-" + slot)
    }

    static func exists(_ slot: String) -> Bool {
        FileManager.default.fileExists(atPath: file(slot).path)
    }

    @discardableResult
    static func remove(_ slot: String) -> Bool {
        guard exists(slot) else { return true }
        return (try? FileManager.default.removeItem(at: file(slot))) != nil
    }

    static func write(_ slot: String, _ data: Data) throws {
        let box = try AES.GCM.seal(data, using: key(), authenticating: Data(slot.utf8))
        guard let combined = box.combined else { throw Failure() }
        try combined.write(to: file(slot), options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
    }

    static func read(_ slot: String) throws -> Data {
        let box = try AES.GCM.SealedBox(combined: Data(contentsOf: file(slot)))
        return try AES.GCM.open(box, using: key(), authenticating: Data(slot.utf8))
    }
}
