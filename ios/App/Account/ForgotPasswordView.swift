import SwiftUI

/// «Забыли пароль?»: the server mails a 6-digit code, and the code sets a new password.
struct ForgotPasswordView: View {
    @EnvironmentObject private var model: AppModel
    @Environment(\.router) private var router
    @State private var mail = ""
    @State private var code = ""
    @State private var password = ""
    /// The second step: a code was sent to `mail`.
    @State private var sent = false
    @State private var busy = false
    @State private var status: String?
    @State private var failed = false
    /// When another code may be requested, and the seconds left until then.
    @State private var resendAt = Date.distantPast
    @State private var wait = 0

    var body: some View {
        Page(title: sent ? "Новый пароль" : "Сброс пароля", centered: true) {
            Image(systemName: sent ? "envelope.badge" : "key.horizontal")
                .font(.system(size: 44, weight: .regular)).symbolRenderingMode(.hierarchical)
                .foregroundStyle(.white).padding(.bottom, 8)
            if sent { codeStep } else { mailStep }
        }
        .navigationBarBackButtonHidden(busy)
        .task(id: resendAt) { await countDown() }
    }

    @ViewBuilder private var mailStep: some View {
        Note("Укажите почту аккаунта. Мы пришлём код, с которым можно задать новый пароль.")
        Field(hint: "name@example.com", text: $mail, content: .emailAddress, keyboard: .emailAddress)
            .onSubmit(request)
            .submitLabel(.send)
            .disabled(busy)
        message
        WideButton(title: busy ? "Отправка…" : "Отправить код", enabled: !busy, action: request)
    }

    @ViewBuilder private var codeStep: some View {
        Note("Если аккаунт с почтой \(mail.trimmed) существует, мы отправили на неё код из 6 цифр. Он действует 10 минут. В новом пароле должно быть от 8 символов.")
        Field(hint: "Код из письма", text: $code, content: .oneTimeCode, keyboard: .numberPad)
            .disabled(busy)
        Field(hint: "Новый пароль", text: $password, secure: true, content: .newPassword)
            .onSubmit(confirm)
            .submitLabel(.done)
            .disabled(busy)
        message
        WideButton(title: busy ? "Подождите…" : "Сохранить пароль", enabled: !busy, action: confirm)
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
        Note("После смены пароля вход завершится на всех устройствах.")
    }

    @ViewBuilder private var message: some View {
        if let status { Note(status, color: failed ? Palette.red : Palette.muted) }
    }

    // MARK: Requests

    private func request() {
        let email = mail.trimmed
        guard email.fullMatch("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}") else {
            show("Введите почту, указанную в аккаунте. Имя пользователя здесь не подходит.")
            return
        }
        send({ try WaevueApi().requestPasswordReset(email: email) }) { result in
            switch result {
            case .success(let seconds):
                let again = sent
                sent = true
                code = ""
                resendAt = Date().addingTimeInterval(TimeInterval(seconds))
                if again { show("Новый код отправлен. Прежний больше не действует.", failed: false) }
            case .failure(let error) where (error as? WaevueApi.Failure)?.status == 429:
                // A code may already be in the mail: let it be entered.
                sent = true
                resendAt = Date().addingTimeInterval(60)
                show("Код уже запрашивали недавно. Введите его или запросите новый позже: не чаще раза в минуту и 5 раз в час.")
            case .failure(let error):
                show((error as? WaevueApi.Failure)?.code == "INVALID_EMAIL" ? "Проверьте почту."
                     : "Не удалось отправить код. Проверьте соединение и повторите попытку.")
            }
        }
    }

    private func confirm() {
        let digits = code.filter { !$0.isWhitespace && $0 != "-" }, email = mail.trimmed, secret = password
        guard digits.fullMatch("[0-9]{6}") else { return show("Введите 6 цифр из письма.") }
        guard (8...128).contains(secret.count) else { return show(Self.length) }
        send({ try WaevueApi().confirmPasswordReset(email: email, code: digits, password: secret) }) { result in
            switch result {
            case .success:
                password = ""
                model.show("Пароль изменён. Войдите с новым паролем.")
                if router.path.last == .forgot { router.pop() }
            case .failure(let error):
                show(Self.explain(error as? WaevueApi.Failure))
            }
        }
    }

    private static let length = "Пароль должен быть от 8 до 128 символов."

    private static func explain(_ failure: WaevueApi.Failure?) -> String {
        switch (failure?.status, failure?.code) {
        case (429, _): return "Слишком много попыток. Запросите новый код."
        case (_, "INVALID_CODE"): return "Код неверный или устарел. Проверьте его или запросите новый."
        case (_, "PASSWORD_TOO_SHORT"), (_, "PASSWORD_TOO_LONG"): return length
        case (_, "INVALID_PASSWORD"): return "Сервер не принял этот пароль. Придумайте другой."
        default: return "Не удалось изменить пароль. Проверьте соединение и повторите попытку."
        }
    }

    private func send<T>(_ work: @escaping () throws -> T, then done: @escaping (Result<T, Error>) -> Void) {
        guard !busy else { return }
        busy = true
        status = nil
        DispatchQueue.global(qos: .userInitiated).async {
            let result = Result(catching: work)
            DispatchQueue.main.async {
                busy = false
                done(result)
            }
        }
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
