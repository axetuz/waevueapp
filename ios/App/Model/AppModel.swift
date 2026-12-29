import Foundation

/// Puts the parts of the app together and holds the actions that involve several of them.
/// Screens observe the part they show (`servers`, `signIn`, `membership`, `vpn`), not this object:
/// it publishes nothing, so a change in one part does not redraw the others.
@MainActor
final class AppModel: ObservableObject {
    let vpn: Vpn
    let toaster: Toaster
    let servers: ServerList
    let signIn: SignIn
    let membership: Membership
    private let refresher: ServerRefresher
    private var ticker: Timer?

    init() {
        Core.applyLogSettings()
        vpn = Vpn.make()
        toaster = Toaster()
        servers = ServerList(vpn: vpn, toaster: toaster)
        membership = Membership(vpn: vpn)
        signIn = SignIn(vpn: vpn, servers: servers, membership: membership)
        refresher = ServerRefresher(vpn: vpn, servers: servers, signIn: signIn, membership: membership)
        signIn.onSignedIn = { [refresher] session in
            DispatchQueue.main.async { refresher.forgetLastFetch() }
            refresher.loadAccount(session)
        }
        signIn.onSignedOut = { [refresher] in refresher.refresh(force: true) }
    }

    // MARK: Lifecycle

    /// The app came to the foreground: refresh as onResume does and keep updating every minute.
    func resume() {
        refresh(force: false)
        AppUpdate.shared.checkIfDue(toaster)
        LiveActivity.shared.sync(vpn, force: true)
        ticker?.invalidate()
        ticker = Timer.scheduledTimer(withTimeInterval: 60, repeats: true) { [weak self] _ in
            Task { @MainActor in
                self?.refresh(force: false)
                self?.runNetCheck()
            }
        }
    }

    func pause() {
        ticker?.invalidate()
        ticker = nil
        // In the background iOS ends apps with the largest footprint first.
        Backend.queue.async { Core.trim() }
    }

    func show(_ message: String) { toaster.show(message) }

    func refresh(force: Bool) { refresher.refresh(force: force) }

    /// The big button: connect, disconnect, or whatever is missing for a connection.
    func toggleConnection(login: () -> Void) {
        if vpn.state != .off {
            vpn.stop()
        } else if membership.registrationRequired {
            // Only after HWID was turned off in the Debug diagnostics: turn it back on without asking.
            permitDevice(true)
        } else if servers.canConnect {
            Task { await vpn.start() }
        } else if signIn.account == nil {
            login()
        } else {
            refresh(force: true)
        }
    }

    func permitDevice(_ allow: Bool) {
        guard let device = membership.device, !servers.loading else { return }
        device.permit(allow)
        refresh(force: true)
    }

    /// The voluntary availability check, when the user agreed to it.
    func runNetCheck() { NetCheck.maybeRun(vpn: vpn) }
}
