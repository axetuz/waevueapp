package app.waevue.demo.tunnel;

import app.waevue.demo.TunnelService;
import app.waevue.demo.network.NetworkWatcher;
import android.os.Build;
import android.os.Handler;

/** «Правила On Demand» at work: watches the network and tells the service to pause or to connect. */
public final class NetworkRules {
    private static final int RETRY = 15000;
    private final TunnelService service;
    private final Handler main;
    private final Runnable retry = this::apply;
    private OnDemand rules;
    private NetworkWatcher watcher;
    private NetworkWatcher.Place place;
    // The network where the user pressed «Подключиться» although the rules say no: it works until a change.
    private NetworkWatcher.Place exempt;
    private boolean manual;

    public NetworkRules(TunnelService service, Handler main, OnDemand rules, boolean manual) {
        this.service = service;
        this.main = main;
        this.rules = rules;
        this.manual = manual;
    }

    public OnDemand rules() { return rules; }

    /** The user changed the rules during the session. Call watch() after it. */
    public void replace(OnDemand next) {
        rules = next;
        manual = false;
        exempt = null;
    }

    public void watch() {
        if (watcher != null) watcher.stop();
        watcher = null;
        place = null;
        if (!rules.everywhere()) watcher = new NetworkWatcher(service, this::moved);
        else if (Tunnel.state == Tunnel.WAITING) service.resume();
    }

    public void stop() {
        main.removeCallbacks(retry);
        if (watcher != null) watcher.stop();
        watcher = null;
    }

    public void retryLater() { main.postDelayed(retry, RETRY); }

    private void moved(NetworkWatcher.Place next) {
        if (service.closing()) return;
        if (next != null && !next.equals(place)) {
            // A short loss of the same network does not count as a change.
            if (!next.equals(exempt)) exempt = manual ? next : null;
            manual = false;
        } else if (next != null) return;
        place = next;
        apply();
    }

    // Called again whenever the state settles: a change of the network in the middle of a start waits.
    public void apply() {
        main.removeCallbacks(retry);
        if (service.closing() || Tunnel.switching || (place == null && !rules.everywhere())) return;
        boolean wanted = rules.everywhere() || place.equals(exempt) || rules.connects(place.wifi, place.name);
        if (wanted && Tunnel.state == Tunnel.WAITING) service.resume();
        else if (!wanted && (Tunnel.state == Tunnel.RUNNING || Tunnel.state == Tunnel.BLOCKED)) {
            // With the system lock the phone would stay without internet.
            if (Build.VERSION.SDK_INT >= 29 && service.isLockdownEnabled()) return;
            service.suspend();
        } else if (!wanted && Tunnel.retrying) {
            Tunnel.retrying = false;
            Tunnel.notifyUi();
        }
    }
}
