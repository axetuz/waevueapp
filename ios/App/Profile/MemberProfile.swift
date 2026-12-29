import SwiftUI

/// The profile tab with an account: avatar, plan, traffic history and settings.
struct MemberProfile: View {
    @EnvironmentObject private var signIn: SignIn
    @EnvironmentObject private var membership: Membership
    @Environment(\.router) private var router

    private var name: String {
        if let nickname = membership.dashboard?.nickname, !nickname.isEmpty { return nickname }
        return signIn.account ?? ""
    }

    var body: some View {
        let dashboard = membership.dashboard
        VStack(spacing: 0) {
            Button { router.push(.account) } label: { avatar(dashboard?.avatar) }
                .buttonStyle(PressStyle())
                .accessibilityLabel("Изменить профиль")
            Text(name).font(.system(size: 30, weight: .bold)).lineLimit(1).truncationMode(.tail)
                .padding(.top, 5).padding(.bottom, 16)
            HStack(spacing: 5) {
                FactCard(icon: "shield", label: "Тариф", value: dashboard?.plan ?? "-")
                FactCard(icon: "calendar", label: "До окончания", value: dashboard?.days ?? "-")
                FactCard(icon: "creditcard", label: "Баланс", value: dashboard?.balance ?? "-")
            }
            Button { router.push(.stats) } label: { statistics(dashboard?.history) }
                .buttonStyle(PressStyle())
            MainButton(icon: "gearshape", title: "Настройки") { router.push(.settings) }
        }
    }

    private func avatar(_ image: UIImage?) -> some View {
        ZStack {
            Circle().fill(Color(red: 0.188, green: 0.192, blue: 0.208))
            Text(name.drop { $0 == "@" }.prefix(1).uppercased()).font(.system(size: 32, weight: .medium))
            if let image { Image(uiImage: image).resizable().scaledToFill() }
        }
        .frame(width: 90, height: 90)
        .clipShape(Circle())
    }

    private func statistics(_ history: String?) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            Label("Статистика", systemImage: "chart.bar.fill").font(.system(size: 18, weight: .medium))
            ActivityMap(days: TrafficHistory.read(owner: history))
            Text(membership.usage ?? "Трафик на устройстве за 18 недель").font(.system(size: 12))
                .foregroundStyle(Color(white: 0.667)).padding(.top, 2)
        }
        .foregroundStyle(.white)
        .padding(.horizontal, 12).padding(.top, 20).padding(.bottom, 18)
    }
}

/// A light card with one fact about the account.
private struct FactCard: View {
    let icon: String, label: String, value: String

    var body: some View {
        ZStack(alignment: .topLeading) {
            RoundedRectangle(cornerRadius: 11).fill(Palette.paper)
            Image(systemName: icon).font(.system(size: 16, weight: .semibold))
                .foregroundStyle(.black).padding(4)
            Text(value).font(.system(size: 16, weight: .bold)).foregroundStyle(.black)
                .lineLimit(1).minimumScaleFactor(0.68).padding(.horizontal, 4).padding(.top, 14)
                .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
        .frame(height: 58)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(label + " · " + value)
    }
}
