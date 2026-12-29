import SwiftUI

/// The daily totals as a list (ProfileScreen.details).
struct StatsView: View {
    @EnvironmentObject private var membership: Membership

    var body: some View {
        let days = TrafficHistory.read(owner: membership.dashboard?.history)
        let format = DateFormatter()
        format.dateFormat = "dd.MM.yyyy"
        let rows: [(String, Int64)] = days.indices.reversed().compactMap { i in
            guard days[i] > 0, let date = Calendar.current.date(byAdding: .day, value: -(days.count - i - 1), to: Date()) else { return nil }
            return (format.string(from: date), days[i])
        }
        return Page(title: "Статистика") {
            Note("Суммарный трафик VPN на этом устройстве за 18 недель. Чем ярче ячейка, тем больше данных за день.")
            if rows.isEmpty {
                Note("История появится после первого сеанса VPN.")
            } else {
                Panel {
                    ForEach(rows.indices, id: \.self) { i in
                        if i > 0 { Rule(inset: 16) }
                        RowLabel(icon: nil, title: rows[i].0) {
                            Text(Bytes.format(rows[i].1)).font(.system(size: 15))
                        }
                    }
                }
            }
        }
    }
}
