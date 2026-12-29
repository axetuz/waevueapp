import SwiftUI

struct RegistrationView: View {
    @EnvironmentObject private var model: AppModel
    @Environment(\.router) private var router
    @State private var name = ""
    @State private var mail = ""
    @State private var password = ""
    @State private var status = ""
    @State private var busy = false

    var body: some View {
        Page(title: "Создать аккаунт", centered: true) {
            Field(hint: "Ваше имя", text: $name, content: .name)
            Field(hint: "Ваша почта", text: $mail, content: .emailAddress, keyboard: .emailAddress)
            Field(hint: "Пароль (минимум 8 символов)", text: $password, secure: true, content: .newPassword)
            if !status.isEmpty { Note(status) }
            WideButton(title: "Зарегистрироваться", enabled: !busy, action: submit)
        }
        .navigationBarBackButtonHidden(busy)
    }

    private func submit() {
        let display = name.trimmed, email = mail.trimmed, secret = password
        guard !display.isEmpty, email.fullMatch("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}"),
              secret.count >= 8, secret.count <= 128 else {
            status = "Укажите имя, почту и пароль от 8 до 128 символов."
            return
        }
        busy = true
        password = ""
        status = "Создаём аккаунт…"
        DispatchQueue.global(qos: .userInitiated).async {
            do {
                try WaevueApi().register(name: display, email: email, password: secret)
                DispatchQueue.main.async {
                    busy = false
                    model.show("Аккаунт создан. Войдите в Waevue.")
                    router.pop()
                    router.push(.login)
                }
            } catch {
                let taken = (error as? WaevueApi.Failure)?.status == 422
                DispatchQueue.main.async {
                    busy = false
                    status = taken ? "Эта почта уже используется." : "Регистрация не удалась. Проверьте данные и соединение."
                }
            }
        }
    }
}
