import SwiftUI

struct DnsView: View {
    @Environment(\.router) private var router
    @State private var mode = Dns.mode
    @State private var primary = Prefs.string("dnsPrimary")
    @State private var secondary = Prefs.string("dnsSecondary")
    @State private var error = false

    var body: some View {
        Page(title: "DNS") {
            Note("Выберите службу DNS или введите IP-адреса своих серверов. Изменения применятся при следующем подключении.")
            Choices(options: Dns.labels, selected: mode) { mode = $0 }
            if mode == 2 {
                Heading("Основной DNS")
                Field(hint: "IPv4 или IPv6", text: $primary, keyboard: .numbersAndPunctuation)
                Heading("Дополнительный DNS")
                Field(hint: "Необязательно", text: $secondary, keyboard: .numbersAndPunctuation)
            }
            if error { Note("Проверьте IP-адрес. URL и порты не поддерживаются.", color: Palette.red) }
            WideButton(title: "Сохранить") {
                let first = primary.trimmed, second = secondary.trimmed
                if mode == 2 && (try? Dns.custom(first, second)) == nil { error = true; return }
                Prefs.set(mode, "dnsMode")
                Prefs.set(first, "dnsPrimary")
                Prefs.set(second, "dnsSecondary")
                router.pop()
            }
        }
    }
}
