import SwiftUI

struct UpdatesView: View {
    @State private var selected = ServerRefresher.interval

    var body: some View {
        Page(title: "Автообновление серверов") {
            Choices(options: ServerRefresher.intervals, selected: selected) { index in
                selected = index
                Prefs.set(index, Prefs.update)
            }
            Note("Список серверов обновляется, пока открыто приложение или работает VPN. Во время сеанса загрузка идёт через туннель, а новый список применяется при смене страны или следующем подключении.")
        }
    }
}
