import SwiftUI

struct LogoutView: View {
    @EnvironmentObject private var signIn: SignIn
    @EnvironmentObject private var servers: ServerList
    @Environment(\.router) private var router

    var body: some View {
        Page(title: "Выйти из аккаунта?") {
            Note("Сессия завершится, а серверы аккаунта будут удалены с устройства.")
            WideButton(title: "Выйти", enabled: !servers.loading) {
                router.home()
                signIn.logout()
            }
        }
    }
}
