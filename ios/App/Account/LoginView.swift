import SwiftUI

/// Password first, then the second factor when the server asks.
struct LoginView: View {
    @EnvironmentObject private var signIn: SignIn
    @EnvironmentObject private var servers: ServerList
    @State private var login = ""
    @State private var password = ""
    @State private var code = ""
    @State private var backup = false
    @State private var invalid: String?
    @FocusState private var focus: Int?

    var body: some View {
        let challenge = signIn.challenge
        let busy = servers.loading
        Page(title: challenge == nil ? "Вход в Waevue" : "Подтверждение входа", centered: true) {
            Mark(size: 64).padding(.bottom, 10)
            if let challenge {
                if challenge.totp && challenge.backup {
                    Picker("Способ", selection: $backup) {
                        Text("Приложение-аутентификатор").tag(false)
                        Text("Резервный код").tag(true)
                    }
                    .pickerStyle(.segmented)
                    .padding(.top, 14)
                    .onChange(of: backup) { _ in code = ""; invalid = nil }
                }
                Field(hint: backup ? "Резервный код" : "Код подтверждения", text: $code,
                      content: backup ? nil : .oneTimeCode, keyboard: backup ? .default : .numberPad)
                    .focused($focus, equals: 2)
                    .onSubmit(send)
                    .disabled(busy)
            } else {
                Field(hint: "Почта или имя пользователя", text: $login, content: .username, keyboard: .emailAddress)
                    .focused($focus, equals: 0)
                    .submitLabel(.next)
                    .onSubmit { focus = 1 }
                    .disabled(busy)
                Field(hint: "Пароль", text: $password, secure: true, content: .password)
                    .focused($focus, equals: 1)
                    .submitLabel(.go)
                    .onSubmit(send)
                    .disabled(busy)
            }
            if let message = invalid ?? signIn.message {
                Text(message).font(.system(size: 14)).foregroundStyle(Color(red: 1, green: 0.714, blue: 0.675))
                    .padding(.top, 12)
                    .accessibilityAddTraits(.updatesFrequently)
            }
            WideButton(title: signIn.authenticating ? "Подождите…" : challenge == nil ? "Войти" : "Подтвердить", enabled: !busy, action: send)
            if challenge == nil {
                HStack(spacing: 22) {
                    NavigationLink(value: Route.forgot) { Text("Забыли пароль?") }
                    NavigationLink(value: Route.registration) { Text("Создать аккаунт") }
                }
                .font(.system(size: 15, weight: .medium))
                .foregroundStyle(Color(white: 0.72))
                .padding(.top, 18)
                .disabled(busy)
            }
        }
        .interactiveDismissDisabled(signIn.authenticating)
        .onAppear {
            backup = !(signIn.challenge?.totp ?? true)
        }
        .onChange(of: challenge == nil) { _ in
            code = ""
            invalid = nil
            backup = !(signIn.challenge?.totp ?? true)
        }
        .onDisappear {
            password = ""
            code = ""
            if signIn.account == nil { signIn.cancelFactor(nil) }
        }
    }

    private func send() {
        guard !servers.loading else { return }
        invalid = nil
        if signIn.challenge != nil {
            // Authenticator apps copy codes as "123 456"; backup codes may come with dashes.
            let value = backup ? code.trimmed : code.filter { !$0.isWhitespace && $0 != "-" }
            if value.isEmpty { invalid = "Введите код"; return }
            if !backup && !value.fullMatch("[0-9]{6}") { invalid = "Введите 6 цифр из приложения"; return }
            code = ""
            signIn.confirm(method: backup ? "backup_code" : "totp", code: value)
            return
        }
        let id = login.trimmed
        if id.isEmpty { invalid = "Введите почту или имя"; return }
        if password.count > 128 { invalid = "Максимум 128 символов"; return }
        if password.isEmpty { invalid = "Введите пароль"; return }
        signIn.login(id, password: password)
        password = ""
    }
}
