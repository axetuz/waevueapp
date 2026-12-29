import SwiftUI

struct HttpLogView: View {
    @ObservedObject private var log = HttpLog.shared
    @State private var errorsOnly = false

    var body: some View {
        let rows = log.entries.filter { !errorsOnly || !$0.ok }
        let time = DateFormatter()
        time.dateFormat = "HH:mm:ss"
        return Page(title: "HTTP-ответы") {
            Panel {
                ToggleRow(icon: "pause.circle", title: "Пауза", isOn: $log.paused)
                Rule()
                ToggleRow(icon: "exclamationmark.triangle", title: "Только ошибки", isOn: $errorsOnly)
                Rule()
                ActionRow(icon: "trash", title: "Очистить") { log.clear() }
            }
            if rows.isEmpty {
                Note("Записей нет. Обновите серверы или откройте профиль.")
            } else {
                Panel {
                    ForEach(rows.indices, id: \.self) { i in
                        let entry = rows[i]
                        if i > 0 { Rule(inset: 16) }
                        VStack(alignment: .leading, spacing: 4) {
                            HStack {
                                Text("\(entry.method) \(entry.path)").font(.system(size: 14, weight: .semibold, design: .monospaced))
                                Spacer()
                                Text(entry.status > 0 ? String(entry.status) : "ERR")
                                    .font(.system(size: 14, weight: .bold, design: .monospaced))
                                    .foregroundStyle(entry.ok ? Palette.green : Palette.red)
                            }
                            Text("\(time.string(from: entry.date)) · \(entry.ms) мс" + (entry.failure.map { " · " + $0 } ?? ""))
                                .font(.system(size: 12)).foregroundStyle(Palette.muted)
                        }
                        .foregroundStyle(.white)
                        .padding(.horizontal, 16).padding(.vertical, 10)
                    }
                }
            }
        }
    }
}
