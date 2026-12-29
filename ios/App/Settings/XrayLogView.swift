import SwiftUI

/// While connected the lines come from the extension.
struct XrayLogView: View {
    static let levels = ["Выключен", "Ошибки", "Предупреждения", "Подробно", "Отладка"]
    private static let limit = 600

    static var summary: String {
        levels[max(0, min(4, Prefs.int("logLevel", 2)))] + (Prefs.bool("logAccess", false) ? " · Соединения" : "")
    }

    @EnvironmentObject private var model: AppModel
    @EnvironmentObject private var vpn: Vpn
    @State private var level = max(0, min(4, Prefs.int("logLevel", 2)))
    @State private var access = Prefs.bool("logAccess", false)
    @State private var lines: [String] = []
    @State private var seq: Int64 = 0
    @State private var remote = false
    @State private var follow = true
    private let timer = Timer.publish(every: 1, on: .main, in: .common).autoconnect()

    var body: some View {
        Page(title: "Журнал Xray") {
            Panel {
                RowLabel(icon: "slider.horizontal.3", title: "Уровень") {
                    Picker("Уровень", selection: $level) {
                        ForEach(Self.levels.indices, id: \.self) { Text(Self.levels[$0]).tag($0) }
                    }
                    .labelsHidden()
                    .tint(Palette.muted)
                }
                Rule()
                ToggleRow(icon: "globe", title: "Журнал соединений", detail: "Адреса и маршрут: VPN или напрямую", isOn: $access)
            }
            .onChange(of: level) { _ in apply() }
            .onChange(of: access) { _ in apply() }
            Note("Журнал хранится только в памяти и очищается при закрытии приложения или VPN. Журнал соединений показывает посещаемые сайты, не пересылайте его посторонним. «Подробно» и «Отладка» помогают найти причину ошибок подключения, но расходуют больше энергии.")
            ScrollViewReader { proxy in
                ScrollView {
                    Text(lines.isEmpty ? (level == 0 ? "Журнал выключен. Выберите уровень выше." : "Записей пока нет. Они появятся после подключения.")
                         : lines.joined(separator: "\n"))
                        .font(.system(size: 11, design: .monospaced))
                        .foregroundStyle(Color(red: 0.62, green: 0.94, blue: 0.82))
                        .textSelection(.enabled)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .padding(12)
                    Color.clear.frame(height: 1).id("end")
                }
                .frame(height: 380)
                .background(Color(red: 0.09, green: 0.106, blue: 0.106), in: RoundedRectangle(cornerRadius: 16))
                .padding(.top, 12)
                .onChange(of: lines.count) { _ in
                    if follow { proxy.scrollTo("end", anchor: .bottom) }
                }
            }
            HStack(spacing: 12) {
                WideButton(title: "Копировать") {
                    UIPasteboard.general.string = lines.joined(separator: "\n")
                    model.show("Журнал скопирован")
                }
                WideButton(title: "Очистить") {
                    if remote { vpn.send(TunnelRequest(command: .clearLogs)) } else { Core.clearLogs() }
                    lines = []
                }
            }
        }
        .onAppear(perform: poll)
        .onReceive(timer) { _ in poll() }
    }

    private func apply() {
        Prefs.set(level, "logLevel")
        Prefs.set(access, "logAccess")
        Core.applyLogSettings()
        vpn.send(TunnelRequest(command: .logLevel))
    }

    private func add(_ next: Int64, _ more: [String]) {
        seq = next
        lines.append(contentsOf: more.filter { !$0.isEmpty })
        if lines.count > Self.limit { lines.removeFirst(lines.count - Self.limit) }
    }

    private func poll() {
        let connected = vpn.state != .off
        if connected != remote {
            // The app and the extension keep separate logs: start over from the other one.
            remote = connected
            seq = 0
            lines = []
        }
        if remote {
            let after = seq
            vpn.send(TunnelRequest(command: .logs, after: after)) { data in
                guard remote, seq == after, let data, let chunk = try? JSONDecoder().decode(LogChunk.self, from: data) else { return }
                add(chunk.seq, chunk.lines)
            }
        } else {
            let chunk = Core.logs(after: seq)
            add(chunk.seq, chunk.lines)
        }
    }
}
