import SwiftUI

struct ProfileView: View {
    @EnvironmentObject private var signIn: SignIn
    @Environment(\.router) private var router

    var body: some View {
        GeometryReader { geo in
            ScrollView {
                ZStack(alignment: .top) {
                    if signIn.account == nil {
                        // Without an account the sign-in button is in the exact middle of the screen.
                        guest.frame(width: geo.size.width, height: max(geo.size.height, 300))
                    } else {
                        // In the middle of the screen below the header; a taller one scrolls.
                        MemberProfile().frame(maxWidth: 370).padding(.horizontal, 16)
                            .padding(.vertical, 12)
                            .frame(maxWidth: .infinity, minHeight: geo.size.height - tabHeaderHeight)
                            .padding(.top, tabHeaderHeight)
                    }
                    TabHeader {
                        if signIn.account == nil {
                            Button { router.push(.settings) } label: {
                                Image(systemName: "gearshape").font(.system(size: 24)).foregroundStyle(.white)
                                    .frame(width: 50, height: 50)
                                    .glass(Circle())
                            }
                            .accessibilityLabel("Настройки")
                        }
                    }
                }
            }
            .scrollIndicators(.hidden)
        }
    }

    private var guest: some View {
        VStack(spacing: 0) {
            MainButton(icon: "arrow.right.circle", title: "Войти") { router.push(.login) }
            Button { router.push(.registration) } label: {
                Label("У меня нет аккаунта", systemImage: "arrow.up.right.square")
                    .font(.system(size: 15)).foregroundStyle(Color(white: 0.604))
                    .frame(minHeight: 50)
            }
            .buttonStyle(PressStyle())
        }
    }
}
