import SwiftUI

struct PingModeView: View {
    @EnvironmentObject private var servers: ServerList
    @State private var selected = AutoSelect.mode

    var body: some View {
        Page(title: "Способ пинга") {
            Choices(options: AutoSelect.modes, selected: selected) { index in
                selected = index
                Prefs.set(index, Prefs.ping)
                servers.clearPings()
            }
            Note(AutoSelect.notes[selected])
            Note("Способ применяется к кнопке «Измерить пинг» и к автоподключению. При автоподключении сервер с лучшим прямым пингом всё равно проверяется через прокси.")
        }
    }
}
