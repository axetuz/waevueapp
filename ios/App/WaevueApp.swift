import SwiftUI

@main
struct WaevueApp: App {
    @StateObject private var model = AppModel()
    @StateObject private var router = Router()
    @Environment(\.scenePhase) private var phase

    var body: some Scene {
        WindowGroup {
            RootView(router: router)
                .appEnvironment(model, router)
                .preferredColorScheme(.dark)
                .onChange(of: phase) { next in
                    if next == .active {
                        model.resume()
                        Task { await model.vpn.load() }
                    } else if next == .background {
                        model.pause()
                    }
                }
        }
    }
}

extension View {
    /// Everything the screens take from the environment. Also needed at the root of every hosting controller.
    func appEnvironment(_ model: AppModel, _ router: Router) -> some View {
        environmentObject(model)
            .environmentObject(model.vpn)
            .environmentObject(model.vpn.meter)
            .environmentObject(model.servers)
            .environmentObject(model.signIn)
            .environmentObject(model.membership)
            .environmentObject(model.toaster)
            .environment(\.router, router)
    }
}
