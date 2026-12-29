import SwiftUI

enum Tab: Int, CaseIterable {
    case servers, home, profile

    var title: String { ["Серверы", "Главная", "Профиль"][rawValue] }
    var icon: String { ["server.rack", "house.fill", "person.crop.circle"][rawValue] }
}

/// Where the user is. Used on the main thread only.
///
/// Screens take it with `@Environment(\.router)`: they call it but do not observe it, so opening a
/// page does not redraw the ones under it. Only RootView, TabPages and TabBar observe it.
final class Router: ObservableObject {
    @Published var path: [Route] = []
    @Published var tab = Tab.home
    /// The tab nearest to the finger during a swipe between tabs; the tab bar already shows it.
    @Published var nearTab: Tab?

    func push(_ route: Route) {
        if path.last != route { path.append(route) }
    }

    func pop() {
        if !path.isEmpty { path.removeLast() }
    }

    func home() {
        path = []
        tab = .home
    }
}

private struct RouterKey: EnvironmentKey { static let defaultValue = Router() }

extension EnvironmentValues {
    var router: Router {
        get { self[RouterKey.self] }
        set { self[RouterKey.self] = newValue }
    }
}
