import SwiftUI

struct RootView: View {
    @ObservedObject var router: Router
    @EnvironmentObject private var model: AppModel
    @EnvironmentObject private var signIn: SignIn
    @AppStorage("motion", store: Shared.defaults) private var motionSetting = true
    @AppStorage(DevMode.monitorKey, store: Shared.defaults) private var devMonitor = false
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    private var motion: Bool {
        motionSetting && !reduceMotion && !ProcessInfo.processInfo.isLowPowerModeEnabled
    }

    var body: some View {
        NavigationStack(path: $router.path) {
            // The bar floats over the pages as an oval: no strip under it, lists scroll behind it
            // and still end above it, see TabPagesController.
            ZStack(alignment: .bottom) {
                TabPages(tab: router.tab, motion: motion, model: model, router: router).ignoresSafeArea()
                TabBar(router: router)
            }
                .background(Palette.dark.ignoresSafeArea())
                .toolbar(.hidden, for: .navigationBar)
                .navigationDestination(for: Route.self) { $0.page }
        }
        .tint(.white)
        .environment(\.motion, motion)
        .overlay(alignment: .topLeading) {
            if devMonitor && DevMode.enabled {
                DevMonitor().padding(.leading, 14).padding(.top, 60)
            }
        }
        .overlay(alignment: .bottom) { ToastView(router: router, motion: motion) }
        .onAppear { LaunchOptions.apply(router, model) }
        .onChange(of: signIn.challenge != nil) { pending in
            // The second sign-in step appears where the first one was.
            if pending && router.path.last != .login { router.push(.login) }
        }
        .onReceive(AppUpdate.shared.$available) { release in
            // A mandatory update opens its page; it can be closed, the link may need the VPN.
            if release?.required == true { router.push(.appUpdate) }
        }
        .onChange(of: signIn.account != nil) { signedIn in
            if signedIn && router.path.last == .login { router.pop() }
            if !signedIn && router.path.contains(.account) { router.path.removeAll { $0 == .account } }
        }
    }
}

private struct ToastView: View {
    let router: Router
    let motion: Bool
    @EnvironmentObject private var toaster: Toaster

    var body: some View {
        ZStack {
            if let message = toaster.message {
                toast(message).id(message.id)
                    .transition(.opacity.combined(with: .offset(y: 28)).combined(with: .scale(scale: 0.94)))
            }
        }
        .padding(.horizontal, 16)
        .padding(.bottom, 96)
        .animation(motion ? .spring(response: 0.42, dampingFraction: 0.82) : nil, value: toaster.message)
    }

    @ViewBuilder private func toast(_ message: Toaster.Message) -> some View {
        if let route = message.route {
            Button {
                toaster.hide()
                router.push(route)
            } label: { label(message.text, opens: true) }
                .buttonStyle(PressStyle())
        } else {
            label(message.text, opens: false).accessibilityAddTraits(.updatesFrequently)
        }
    }

    private func label(_ text: String, opens: Bool) -> some View {
        HStack(spacing: 8) {
            Text(text)
            if opens { Image(systemName: "chevron.right").font(.system(size: 12, weight: .semibold)).opacity(0.6) }
        }
        .font(.system(size: 14, weight: .medium)).foregroundStyle(.white)
        .padding(.horizontal, 18).padding(.vertical, 12)
        .glass(Capsule(), interactive: opens)
        .contentShape(Capsule())
    }
}
