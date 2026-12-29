import PhotosUI
import SwiftUI

struct AccountView: View {
    @EnvironmentObject private var model: AppModel
    @Environment(\.router) private var router
    @State private var id: String?
    @State private var originalName = ""
    @State private var originalUsername = ""
    @State private var name = ""
    @State private var username = ""
    @State private var email = ""
    @State private var image: UIImage?
    @State private var replacement: UIImage?
    @State private var delete = false
    @State private var status = "Загрузка профиля…"
    @State private var busy = true
    @State private var picked: PhotosPickerItem?

    var body: some View {
        let ready = !busy && id != nil
        Page(title: "Настройки аккаунта") {
            VStack(spacing: 0) {
                ZStack {
                    Circle().fill(Color(white: 0.2))
                    if let image { Image(uiImage: image).resizable().scaledToFill() } else { Mark(size: 60) }
                }
                .frame(width: 88, height: 88)
                .clipShape(Circle())
                .accessibilityLabel("Аватар")
                HStack {
                    PhotosPicker(selection: $picked, matching: .images) {
                        Text("Выбрать фото").frame(maxWidth: .infinity, minHeight: 48)
                    }
                    Button("Удалить") {
                        replacement = nil
                        delete = true
                        image = nil
                        status = "Аватар будет удалён при сохранении"
                    }
                    .frame(maxWidth: .infinity, minHeight: 48)
                }
                .font(.system(size: 15))
                .disabled(!ready)
                Text(email).font(.system(size: 14)).multilineTextAlignment(.center).padding(.bottom, 16)
            }
            .frame(maxWidth: .infinity)
            .padding(.top, 14)
            Heading("Имя")
            Field(hint: "Введите имя", text: $name, content: .name).disabled(!ready)
            Heading("Никнейм")
            Field(hint: "Введите никнейм", text: $username, content: .nickname).disabled(!ready)
            Text(status).font(.system(size: 13)).frame(minHeight: 44).padding(.horizontal, 12)
            WideButton(title: "Сохранить", enabled: ready, action: save)
        }
        .navigationBarBackButtonHidden(busy && id != nil)
        .task { load() }
        .onChange(of: picked) { item in
            guard let item else { return }
            busy = true
            status = "Обработка фото…"
            Task {
                let data = try? await item.loadTransferable(type: Data.self)
                let result = data.flatMap { $0.count <= 16 * 1024 * 1024 ? (try? Avatar.crop($0)) : nil }
                await MainActor.run {
                    busy = false
                    picked = nil
                    if let result {
                        image = result
                        replacement = result
                        delete = false
                        status = "Фото будет отправлено при сохранении"
                    } else {
                        status = "Выберите изображение до 16 МБ"
                    }
                }
            }
        }
    }

    private func load() {
        guard id == nil else { return }
        DispatchQueue.global(qos: .userInitiated).async {
            do {
                guard let session = try WaevueApi.read() else { throw Http.Failure() }
                let user = try WaevueApi().account(session)
                let link = user.str("image")
                let picture = link.flatMap { try? WaevueApi.picture($0) }.flatMap { try? Avatar.crop($0) }
                DispatchQueue.main.async {
                    id = session.id
                    originalName = user.text("name")
                    originalUsername = user.text("username")
                    name = originalName
                    username = originalUsername
                    email = user.text("email") + (user.flag("emailVerified") ? "\nПочта подтверждена" : "\nПочта не подтверждена")
                    image = picture
                    busy = false
                    status = link != nil && picture == nil ? "Предпросмотр недоступен" : ""
                }
            } catch {
                DispatchQueue.main.async {
                    busy = false
                    status = "Не удалось получить профиль. Откройте настройки заново."
                }
            }
        }
    }

    private func save() {
        let display = name.trimmed, nick = username.trimmed
        if display.isEmpty { status = "Введите имя"; return }
        if originalUsername != nick && nick.isEmpty { status = "Введите никнейм"; return }
        let photo = replacement, clear = delete, expected = id
        let (oldName, oldNick) = (originalName, originalUsername)
        busy = true
        status = "Сохранение…"
        DispatchQueue.global(qos: .userInitiated).async {
            var changed = false
            do {
                guard let session = try WaevueApi.read(), session.id == expected else { throw Http.Failure() }
                var updates: [String: Any] = [:]
                if oldName != display { updates["name"] = display }
                if oldNick != nick { updates["username"] = nick }
                if !updates.isEmpty {
                    try WaevueApi().update(session, changes: updates)
                    changed = true
                    DispatchQueue.main.async {
                        originalName = display
                        originalUsername = nick
                        model.signIn.renamed(nick.isEmpty ? display : nick)
                    }
                }
                if clear || photo != nil {
                    var jpeg: Data?
                    if !clear, let photo { jpeg = try Avatar.jpeg(photo) }
                    try WaevueApi().avatar(session, jpeg: jpeg)
                }
                DispatchQueue.main.async {
                    busy = false
                    model.membership.reloadDashboard()
                    model.show("Профиль сохранён")
                    router.pop()
                }
            } catch {
                let message = changed ? "Имя сохранено. Аватар обновить не удалось."
                    : (error as? WaevueApi.Failure)?.status == 409 ? "Никнейм занят" : "Не удалось сохранить. Проверьте данные и соединение."
                DispatchQueue.main.async {
                    busy = false
                    status = message
                }
            }
        }
    }
}
