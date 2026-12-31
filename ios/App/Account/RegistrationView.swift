import SwiftUI

/// «Создать аккаунт»: a 6-digit code confirms the address, then the account is created and signed in.
struct RegistrationView: View {
    @EnvironmentObject private var signIn: SignIn
    @Environment(\.router) private var router
    @State private var mail = ""
    @State private var code = ""
    @State private var username = ""
    @State private var password = ""
    @State private var invite = ""
    /// The second step: a code was sent to `mail`.
    @State private var sent = false
    @State private var busy = false
    @State private var status: String?
    @State private var failed = false
    /// When another code may be requested, and the seconds left until then.
    @State private var resendAt = Date.distantPast
    @State private var wait = 0

    var body: some View {
        Page(title: sent ? "Новый аккаунт" : "Создать аккаунт", centered: true) {
            Image(systemName: sent ? "envelope.badge" : "person.badge.plus")
                .font(.system(size: 44, weight: .regular)).symbolRenderingMode(.hierarchical)
                .foregroundStyle(.white).padding(.bottom, 8)
            if sent { codeStep } else { mailStep }
        }
        .navigationBarBackButtonHidden(busy)
        .task(id: resendAt) { await countDown() }
    }

    @ViewBuilder private var mailStep: some View {
        Note("Укажите почту. Мы пришлём код, чтобы подтвердить адрес.")
        Field(hint: "name@example.com", text: $mail, content: .emailAddress, keyboard: .emailAddress)
            .onSubmit(request)
            .submitLabel(.send)
            .disabled(busy)
        message
        WideButton(title: busy ? "Отправка…" : "Отправить код", enabled: !busy, action: request)
    }

    @ViewBuilder private var codeStep: some View {
        Note("Мы отправили на \(mail.trimmed) код из 6 цифр. Он действует 10 минут. В пароле должно быть от 8 символов.")
        SwiftUI.Group {
            Field(hint: "Код из письма", text: $code, content: .oneTimeCode, keyboard: .numberPad)
            Field(hint: "Никнейм", text: $username, content: .username)
            Field(hint: "Пароль", text: $password, secure: true, content: .newPassword)
            Field(hint: "Код приглашения, если есть", text: $invite)
        }
        .disabled(busy)
        message
        WideButton(title: busy ? "Подождите…" : "Создать аккаунт", enabled: !busy, action: confirm)
        HStack(spacing: 22) {
            Button(wait > 0 ? "Новый код через \(wait) с" : "Отправить код ещё раз", action: request).disabled(wait > 0)
            Button("Другая почта") {
                sent = false
                status = nil
                code = ""
            }
        }
        .font(.system(size: 15, weight: .medium))
        .foregroundStyle(Color(white: 0.72))
        .padding(.top, 18)
        .disabled(busy)
    }

    @ViewBuilder private var message: some View {
        if let status { Note(status, color: failed ? Palette.red : Palette.muted) }
    }

    // MARK: Requests

    private func request() {
        guard !busy else { return }
        let email = mail.trimmed
        guard email.fullMatch("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}") else {
            show("Введите адрес почты, например name@example.com.")
            return
        }
        busy = true
        status = nil
        DispatchQueue.global(qos: .userInitiated).async {
            let result = Result { try WaevueApi().requestSignUp(email: email) }
            DispatchQueue.main.async {
                busy = false
                requested(result)
            }
        }
    }

    private func requested(_ result: Result<Int, Error>) {
        switch result {
        case .success(let seconds):
            let again = sent
            sent = true
            code = ""
            resendAt = Date().addingTimeInterval(TimeInterval(seconds))
            if again { show("Новый код отправлен. Прежний больше не действует.", failed: false) }
        case .failure(let error):
            let failure = error as? WaevueApi.Failure
            if failure?.status == 429 {
                // A code may already be in the mail: let it be entered.
                sent = true
                resendAt = Date().addingTimeInterval(60)
                show("Код уже запрашивали недавно. Введите его или запросите новый позже: не чаще раза в минуту и 5 раз в час.")
            } else if failure?.code == "INVALID_EMAIL" {
                show("Проверьте почту.")
            } else if failure?.status == 409 || failure?.code.hasPrefix("USER_ALREADY_EXISTS") == true {
                show(Self.taken)
            } else {
                show("Не удалось отправить код. Проверьте соединение и повторите попытку.")
            }
        }
    }

    private func confirm() {
        guard !busy else { return }
        let digits = code.filter { !$0.isWhitespace && $0 != "-" }, nick = username.trimmed
        guard digits.fullMatch("[0-9]{6}") else { return show("Введите 6 цифр из письма.") }
        guard (8...128).contains(password.count) else { return show(Self.length) }
        guard !nick.isEmpty else { return show("Введите никнейм.") }
        let started = signIn.register(email: mail.trimmed, code: digits, username: nick, password: password,
                                      referredBy: invite.trimmed) { error in
            busy = false
            if let error { return show(Self.explain(error as? WaevueApi.Failure)) }
            password = ""
            // The sign-in page under this one has done its job too, unless it has something to say.
            if router.path.last == .registration { router.pop() }
        }
        guard started else { return show("Список серверов обновляется. Повторите через несколько секунд.") }
        busy = true
        status = nil
    }

    private static let length = "Пароль должен быть от 8 до 128 символов."
    private static let taken = "Эта почта уже используется. Войдите или сбросьте пароль."

    private static func explain(_ failure: WaevueApi.Failure?) -> String {
        let offline = "Не удалось создать аккаунт. Проверьте соединение и повторите попытку."
        guard let failure else { return offline }
        let code = failure.code
        if failure.status == 429 || code == "TOO_MANY_ATTEMPTS" { return "Слишком много попыток. Запросите новый код." }
        if code == "INVALID_CODE" { return "Код неверный или устарел. Проверьте его или запросите новый." }
        if code == "PASSWORD_TOO_SHORT" || code == "PASSWORD_TOO_LONG" { return length }
        if code == "INVALID_PASSWORD" { return "Сервер не принял этот пароль. Придумайте другой." }
        if code.contains("USERNAME") {
            return failure.status == 409 || code.contains("TAKEN") || code.contains("EXISTS")
                ? "Этот никнейм занят." : "Сервер не принял этот никнейм. Придумайте другой."
        }
        if code.contains("REFER") { return "Код приглашения не подходит. Проверьте его или оставьте поле пустым." }
        if code.contains("EMAIL") || code.hasPrefix("USER_ALREADY_EXISTS") { return taken }
        if failure.status == 409 { return "Почта или никнейм уже заняты." }
        if (400..<500).contains(failure.status) { return "Сервер не принял данные. Проверьте код, никнейм и пароль." }
        return offline
    }

    private func show(_ text: String, failed: Bool = true) {
        status = text
        self.failed = failed
    }

    private func countDown() async {
        while !Task.isCancelled {
            wait = max(0, Int(resendAt.timeIntervalSinceNow.rounded(.up)))
            if wait == 0 { return }
            try? await Task.sleep(nanoseconds: 1_000_000_000)
        }
    }
}
