import Foundation
import UIKit

final class WaevueApi {
    struct Failure: Error {
        let status: Int
        var code = ""
    }

    struct Challenge: Error {
        fileprivate let value: String
        let totp: Bool, backup: Bool
        let deadline: Date

        init(_ data: NSDictionary) throws {
            guard let value = data.str("challenge"), !value.isEmpty, let seconds = data.num("expiresIn"), seconds > 0,
                  let methods = data.arr("methods") else { throw Json.Invalid() }
            self.value = value
            deadline = Date().addingTimeInterval(TimeInterval(seconds))
            let list = methods.compactMap { $0 as? String }
            totp = list.contains("totp")
            backup = list.contains("backup_code")
            if !totp && !backup { throw Json.Invalid() }
        }
    }

    struct Session {
        let id: String
        let label: String
        fileprivate let token: String

        init(token: String, user: NSDictionary) throws {
            guard !token.isEmpty, token.count <= 8192, token.fullMatch("[!-~]+"), let id = user.str("id"),
                  !id.isEmpty, id != ".", id != ".." else { throw Json.Invalid() }
            self.token = token
            self.id = id
            let name = user.first("username", "email", "name")
            label = name.isEmpty ? "Аккаунт Waevue" : name
        }

        func store() throws {
            let saved: [String: Any] = ["api": Shared.api + "/auth/app", "token": token, "id": id, "name": label]
            guard Keychain.write(Vault.session, try Json.data(saved)) else { throw Failure(status: 0) }
        }
    }

    static func exists() -> Bool { Keychain.read(Vault.session) != nil }

    static func read() throws -> Session? {
        guard let raw = Keychain.read(Vault.session) else { return nil }
        let saved = try Json.object(raw)
        guard saved.text("api") == Shared.api + "/auth/app" else { throw Failure(status: 401) }
        return try Session(token: saved.text("token"), user: saved)
    }

    static func clear() { Keychain.remove(Vault.session) }

    struct Profile {
        let countries: JArray
        let url: String
        let limit: Int64, used: Int64

        init(_ data: NSDictionary) throws {
            guard let vpn = data.obj("subscription") else { throw Failure(status: 404, code: "NO_SUBSCRIPTION") }
            guard vpn.flag("active"), vpn.text("status") == "ACTIVE" else { throw Failure(status: 410, code: "INACTIVE") }
            var link = vpn.text("subscriptionUrl").trimmed
            if link.hasPrefix("/") && !link.hasPrefix("//"), let base = URL(string: Shared.api), let full = URL(string: link, relativeTo: base) {
                link = full.absoluteString
            }
            guard link.hasPrefix("https://"), let address = URL(string: link), let host = address.host, !host.isEmpty, address.user == nil else {
                throw Failure(status: 404, code: "NO_LINK")
            }
            url = link
            guard let list = data.arr("countries") else { throw Json.Invalid() }
            countries = list
            limit = vpn.int64("trafficLimitBytes") ?? -1
            used = vpn.int64("usedTrafficBytes") ?? -1
        }
    }

    private var pending: Challenge?

    // MARK: Transport

    private func exchange(_ method: String, _ path: String, token: String?, body: Data?, type: String = "application/json") throws -> JObject {
        var request = try Http.request(Shared.api + path)
        request.httpMethod = method
        if let token { request.setValue("Bearer " + token, forHTTPHeaderField: "Authorization") }
        if let body {
            request.setValue(type, forHTTPHeaderField: "Content-Type")
            request.httpBody = body
        }
        let response = try Http.send(request, limit: 512 * 1024)
        guard (200..<300).contains(response.status) else {
            let code = (try? Json.object(response.body.prefix(4096)))?.text("code") ?? ""
            throw Failure(status: response.status, code: code)
        }
        if response.status == 204 || response.body.isEmpty || path == "/auth/app/sign-out" {
            let ok = JObject()
            ok["success"] = true
            return ok
        }
        return try Json.object(response.body)
    }

    private func call(_ path: String, token: String? = nil, body: [String: Any]? = nil) throws -> JObject {
        try exchange(body == nil ? "GET" : "POST", path, token: token, body: body.map { try Json.data($0) })
    }

    private func payload(_ path: String, token: String? = nil, body: [String: Any]? = nil) throws -> Any {
        let envelope = try call(path, token: token, body: body)
        guard envelope.flag("success") else { throw Failure(status: 400, code: envelope.text("code")) }
        return envelope["data"] ?? NSNull()
    }

    private func object(_ path: String, token: String? = nil, body: [String: Any]? = nil) throws -> JObject {
        guard let data = try payload(path, token: token, body: body) as? JObject else { throw Json.Invalid() }
        return data
    }

    // MARK: Sign-in

    func signIn(login: String, password: String) throws -> Session {
        cancelChallenge()
        let data = try object("/auth/app/sign-in", body: ["login": login, "password": password])
        if data.text("status") == "two_factor_required" {
            let challenge = try Challenge(data)
            pending = challenge
            throw challenge
        }
        return try completed(data)
    }

    func cancelChallenge() { pending = nil }

    func verifyCode(method: String, code: String) throws -> Session {
        guard let challenge = pending, Date() < challenge.deadline else {
            cancelChallenge()
            throw Failure(status: 401, code: "CHALLENGE_EXPIRED")
        }
        let app = method == "totp" && challenge.totp
        let backup = method == "backup_code" && challenge.backup
        if (!app && !backup) || code.isEmpty || (app && !code.fullMatch("[0-9]{6}")) {
            throw Failure(status: 400, code: "INVALID_CODE")
        }
        do {
            let data = try object("/auth/app/two-factor/verify", body: ["challenge": challenge.value, "code": code])
            cancelChallenge()
            return try completed(data)
        } catch let e as Failure {
            if e.status == 403 || e.status == 429 || ["CHALLENGE_EXPIRED", "USER_NOT_FOUND", "TOO_MANY_ATTEMPTS"].contains(e.code) {
                cancelChallenge()
            }
            throw e
        }
    }

    private func completed(_ data: NSDictionary) throws -> Session {
        guard data.text("status") == "authenticated", let token = data.str("token"), let user = data.obj("user") else { throw Json.Invalid() }
        return try Session(token: token, user: user)
    }

    func verify(_ saved: Session) throws -> Session {
        let data = try object("/auth/app/session", token: saved.token)
        guard data.obj("session") != nil, let user = data.obj("user") else { throw Failure(status: 401) }
        let verified = try Session(token: saved.token, user: user)
        guard verified.id == saved.id else { throw Failure(status: 401) }
        return verified
    }

    /// Mails a 6-digit code that confirms the address of a new account.
    /// Returns the seconds until another code can be requested.
    func requestSignUp(email: String) throws -> Int {
        max(0, try object("/auth/app/sign-up/request", body: ["email": email]).num("resendAfter") ?? 60)
    }

    /// Uses the code up, creates the account and signs it in. An empty referral code is not sent.
    func confirmSignUp(email: String, code: String, username: String, password: String, referredBy: String) throws -> Session {
        var body = ["email": email, "code": code, "username": username, "password": password]
        if !referredBy.isEmpty { body["referredByCode"] = referredBy }
        return try completed(try object("/auth/app/sign-up/confirm", body: body))
    }

    /// Mails a 6-digit code. The server answers the same whether or not the address has an account.
    /// Returns the seconds until another code can be requested.
    func requestPasswordReset(email: String) throws -> Int {
        max(0, try object("/auth/app/password-reset/request", body: ["email": email]).num("resendAfter") ?? 60)
    }

    /// Uses the code up, sets the password and signs the account out on every device.
    func confirmPasswordReset(email: String, code: String, password: String) throws {
        let reply = try call("/auth/app/password-reset/confirm", body: ["email": email, "code": code, "newPassword": password])
        guard reply.flag("success") else { throw Failure(status: 400, code: reply.text("code")) }
    }

    /// Whether a newer version of the app is published.
    func appUpdate(version: String) throws -> JObject {
        let value = version.addingPercentEncoding(withAllowedCharacters: .alphanumerics.union(CharacterSet(charactersIn: ".-"))) ?? version
        return try object("/app/updates?platform=ios&version=" + value)
    }

    func signOut(_ session: Session) throws {
        _ = try call("/auth/app/sign-out", token: session.token, body: [:])
    }

    // MARK: Account data

    func appData(_ session: Session) throws -> JObject {
        let data = try object("/app/me", token: session.token)
        guard data.obj("user")?.text("id") == session.id else { throw Failure(status: 401) }
        return data
    }

    func planName(_ session: Session, key: String) throws -> String {
        guard let presets = try payload("/subscriptions/presets", token: session.token) as? NSArray else { throw Json.Invalid() }
        for case let preset as NSDictionary in presets where preset.text("key") == key {
            return preset.text("name", key)
        }
        return key
    }

    func balance(_ session: Session) throws -> String {
        let wallet = try object("/account/me/wallet/transactions?limit=1", token: session.token)
        guard let last = wallet.arr("items")?.obj(0) else { return "-" }
        return Dashboard.money(last["balanceAfter"])
    }

    func subscription(_ session: Session, data: JObject) throws -> Profile {
        if let sub = data.obj("subscription"), sub.flag("active"), sub.text("status") == "ACTIVE",
           sub.text("subscriptionUrl").trimmed.isEmpty {
            let id = session.id.addingPercentEncoding(withAllowedCharacters: .urlPathAllowed.subtracting(CharacterSet(charactersIn: "/"))) ?? session.id
            let own = try object("/subscriptions/" + id, token: session.token)
            guard own.text("authUserId") == session.id, own.text("status") == "ACTIVE" else { throw Failure(status: 403) }
            sub["subscriptionUrl"] = own.text("subscriptionUrl")
        }
        return try Profile(data)
    }

    func account(_ session: Session) throws -> JObject {
        let user = try object("/account/me", token: session.token)
        guard user.text("id") == session.id else { throw Failure(status: 401) }
        return user
    }

    func update(_ session: Session, changes: [String: Any]) throws {
        let result = try exchange("PATCH", "/account/me", token: session.token, body: Json.data(changes))
        guard result.flag("success") else { throw Failure(status: 400, code: result.text("code")) }
    }

    func avatar(_ session: Session, jpeg: Data?) throws {
        if let jpeg, jpeg.count > 256 * 1024 { throw Failure(status: 413) }
        let result = try exchange(jpeg == nil ? "DELETE" : "PUT", "/account/me/avatar", token: session.token, body: jpeg, type: "image/jpeg")
        guard result.flag("success") else { throw Failure(status: 400, code: result.text("code")) }
    }

    /// The avatar from the Waevue origin only.
    static func picture(_ image: String) throws -> Data? {
        let origin = String(Shared.api.dropLast("/api/v1".count))
        var path = image
        if path.hasPrefix(origin + "/") { path = String(path.dropFirst(origin.count)) }
        guard path.fullMatch("/api/v1/account/avatars/[a-zA-Z0-9_-]+(\\?v=[a-zA-Z0-9._-]+)?") else { return nil }
        var request = try Http.request(origin + path)
        request.setValue("image/*", forHTTPHeaderField: "Accept")
        let response = try Http.send(request, limit: 256 * 1024)
        guard response.status == 200 else { throw Failure(status: response.status) }
        return response.body
    }

    func countries() throws -> JArray {
        guard let list = try payload("/app/countries") as? JArray else { throw Json.Invalid() }
        return list
    }

    // MARK: Voluntary availability checks

    func netcheckTasks() throws -> JObject { try object("/app/netcheck/tasks") }

    func netcheckResults(_ report: [String: Any]) throws {
        let envelope = try call("/app/netcheck/results", body: report)
        guard envelope.flag("success") else { throw Failure(status: 400, code: envelope.text("code")) }
    }

    // MARK: Subscription download

    /// The account's bearer token is never sent here: the subscription may live on another host.
    static func download(_ source: String, hwid: String?) throws -> String {
        var request = try Http.request(source)
        if let hwid {
            request.setValue(hwid, forHTTPHeaderField: "x-hwid")
            request.setValue(DeviceInfo.system, forHTTPHeaderField: "x-device-os")
            request.setValue(DeviceInfo.systemVersion, forHTTPHeaderField: "x-ver-os")
            request.setValue(DeviceInfo.model, forHTTPHeaderField: "x-device-model")
        }
        let response = try Http.send(request, limit: 4 * 1024 * 1024)
        try SubscriptionDevice.check(response)
        guard response.status == 200 else { throw Http.StatusError(status: response.status) }
        guard let text = String(data: response.body, encoding: .utf8) else { throw Http.Failure() }
        // A web page instead of profiles: a firewall in front of the subscription wants a browser check
        // (it lets through only the clients it knows). Nothing here can pass it; the server must allow Waevue.
        let type = response.header("Content-Type")?.lowercased() ?? ""
        let start = text.prefix(64).trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        if type.contains("text/html") || start.hasPrefix("<!doctype html") || start.hasPrefix("<html") {
            throw Http.Challenge()
        }
        return text
    }
}
