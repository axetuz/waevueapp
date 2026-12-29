import Foundation

/// The VPN as the screens see it: state, status and commands. What TunnelService's static state is
/// on Android. The work is done by the subclasses: SystemVpn drives the packet tunnel extension,
/// DemoVpn imitates it in a build without one.
@MainActor
class Vpn: ObservableObject {
    @Published private(set) var state: TunnelState = .off
    /// Without the traffic and load numbers: those are in `meter`.
    @Published private(set) var status = TunnelStatus()
    @Published var error: String?
    /// «Постоянная VPN»: iOS starts the tunnel again on any network change. On by default; the
    /// choice is kept in settings, so «Отключиться» pauses it only until the next connection.
    @Published private(set) var onDemand = Prefs.bool(Vpn.onDemandKey, true)
    /// «Блокировать соединения без VPN»: includeAllNetworks, the iOS kill switch. Off by default.
    @Published private(set) var lockdown = Prefs.bool(Vpn.lockdownKey, false)
    /// The networks where «Постоянная VPN» works.
    @Published private(set) var rules = OnDemandRules.saved
    let meter = TrafficMeter()

    private static let onDemandKey = "onDemand", lockdownKey = "lockdown"

    /// A build made by `scripts/ios.sh device --no-vpn` has no tunnel extension, for a free Apple ID.
    static let isDemo: Bool = {
        #if DEBUG
        if UserDefaults.standard.bool(forKey: "demo") { return true }
        #endif
        return Bundle.main.object(forInfoDictionaryKey: "WaevueNoVpn") as? Bool ?? false
    }()

    static func make() -> Vpn { isDemo ? DemoVpn() : SystemVpn() }

    var switching: Bool { status.switching }
    /// Both parts of «Системная защита» are on.
    var protection: Bool { onDemand && lockdown }
    /// The connection is up, a server switch included. Not while it is being set up or closed.
    var active: Bool { state == .running || state == .blocked || (state == .starting && switching) }
    /// Off, or running without a server switch: the moment when servers may be refreshed or measured.
    var settled: Bool { state == .off || (state == .running && !switching) }

    /// Bytes of this session: received and sent.
    var traffic: (down: Int64, up: Int64) {
        state == .off ? (0, 0) : (meter.reading.down, meter.reading.up)
    }

    /// Publishes only what changed: every assignment to a @Published property redraws its observers.
    func present(_ next: TunnelState, _ value: TunnelStatus) {
        meter.show(value.reading)
        let settled = value.settled
        if settled != status { status = settled }
        if next != state { state = next }
        LiveActivity.shared.sync(self)
    }

    // MARK: Commands, implemented by the subclasses

    /// Reads the saved profile and the current state from the system.
    func load() async {}
    func start() async {}
    func stop() {}
    /// Switches the server of an active session. Calls back with false when there is nothing to switch.
    func reconnect(_ done: @escaping (Bool) -> Void) { done(false) }
    /// Sends a request to the extension; replies nil without one.
    func send(_ request: TunnelRequest, reply: ((Data?) -> Void)? = nil) { reply?(nil) }
    /// Applies `onDemand`, `rules` and `lockdown` to an existing profile.
    func applyProtection() async {}

    // MARK: Protection

    /// Saves the choice and applies it to the profile at once if one exists; a new profile gets it on connect.
    func setOnDemand(_ enabled: Bool) async {
        onDemand = enabled
        Prefs.set(enabled, Self.onDemandKey)
        await applyProtection()
    }

    func setLockdown(_ enabled: Bool) async {
        lockdown = enabled
        Prefs.set(enabled, Self.lockdownKey)
        await applyProtection()
    }

    func setRules(_ next: OnDemandRules) async {
        rules = next
        next.save()
        await applyProtection()
    }

    func readProtection() {
        let demand = Prefs.bool(Self.onDemandKey, true), lock = Prefs.bool(Self.lockdownKey, false)
        if demand != onDemand { onDemand = demand }
        if lock != lockdown { lockdown = lock }
    }
}
