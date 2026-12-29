package app.waevue.demo;

import app.waevue.demo.account.Account;
import app.waevue.demo.network.NetCheck;
import app.waevue.demo.network.NetworkWatcher;
import app.waevue.demo.servers.ServerList;
import app.waevue.demo.servers.ServerRefresh;
import app.waevue.demo.settings.XrayLog;
import app.waevue.demo.tunnel.Connector;
import app.waevue.demo.tunnel.ExitMonitor;
import app.waevue.demo.tunnel.Ipv6;
import app.waevue.demo.tunnel.NetworkRules;
import app.waevue.demo.tunnel.OnDemand;
import app.waevue.demo.tunnel.SessionNotification;
import app.waevue.demo.tunnel.TrafficHistory;
import app.waevue.demo.tunnel.TunInterface;
import app.waevue.demo.tunnel.Tunnel;
import android.app.Notification;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.net.*;
import android.os.*;
import java.util.concurrent.*;
import java.io.IOException;
import org.json.JSONArray;

public final class TunnelService extends VpnService {
    public static final String STOP = "app.waevue.demo.STOP";
    private static volatile TunnelService active;
    private static final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private SessionNotification notification;
    private SharedPreferences prefs;
    private long started;
    private int mtu;
    private volatile boolean again;
    private final TrafficHistory history=new TrafficHistory();
    private final Runnable checkpoint=new Runnable() {
        public void run() {
            if (closing || !startedCore) return;
            history.save(Tunnel.total());
            main.postDelayed(this,60000);
        }
    };
    private final Runnable updates=new Runnable() {
        public void run() {
            if (closing) return;
            if (Tunnel.settled()) ServerRefresh.refresh(TunnelService.this,false);
            NetCheck.maybeRun(TunnelService.this);
            main.postDelayed(this,60000);
        }
    };
    private NetworkRules network;
    private ExitMonitor exit;
    /** The rules brought the VPN back: a failure is then tried again instead of ending the session. */
    private boolean resumed;
    private ParcelFileDescriptor tun;
    // Whether the current TUN carries IPv6.
    private volatile boolean tunV6;
    private volatile boolean startedCore;
    private volatile boolean closing;

    // Xray checks the proxy endpoint or the local direct handler before this call.
    // Without a Waevue tunnel nothing needs protection: probes use the default network.
    private static boolean protectSocket(int fd) {
        TunnelService service = active;
        if (service == null) return true;
        return !service.closing && service.protect(fd);
    }

    public static void updateNotification() {
        TunnelService instance = active;
        if (instance != null && !instance.closing) instance.publish();
    }

    private final Runnable tick = this::publish;

    private void publish() {
        main.removeCallbacks(tick);
        boolean count = Tunnel.state == Tunnel.RUNNING && prefs.getBoolean(SessionNotification.ENABLED, false)
                && prefs.getBoolean(SessionNotification.TRAFFIC, false) && notification.allowed();
        long bytes = count ? Tunnel.total() : 0;
        foreground(notification.build(Tunnel.state, Tunnel.switching, Tunnel.current, started, bytes));
        if (count) main.postDelayed(tick, 10000);
    }

    // The types are named one by one: without them Android 14 takes all of the manifest and refuses
    // the location one to an app that has no permission for it.
    private void foreground(Notification shown) {
        int type = Build.VERSION.SDK_INT >= 34 ? ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED : 0;
        if (Build.VERSION.SDK_INT < 29) {
            startForeground(SessionNotification.ID, shown);
            return;
        }
        if (network.rules().needsName() && NetworkWatcher.allowed(this)) try {
            // Keeps the Wi-Fi name readable while the app is closed.
            startForeground(SessionNotification.ID, shown, type | ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);
            return;
        } catch (RuntimeException startedInBackground) { /* The system started the VPN: no name, no location. */ }
        startForeground(SessionNotification.ID, shown, type);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (STOP.equals(intent == null ? null : intent.getAction())) {
            shutdown();
            return START_NOT_STICKY;
        }
        if (active != null) return START_NOT_STICKY;
        prefs = getSharedPreferences("settings", MODE_PRIVATE);
        XrayLog.apply(prefs);
        Tunnel.slot = ServerList.selected(prefs);
        Tunnel.error = null;
        Tunnel.clear();
        Tunnel.switching = Tunnel.retrying = false;
        Tunnel.resetTraffic();
        // The system starts an always-on VPN with this action: the rules apply at once then.
        boolean manual = intent == null || !SERVICE_INTERFACE.equals(intent.getAction());
        network = new NetworkRules(this, main, OnDemand.read(prefs), manual);
        exit = new ExitMonitor(prefs, main, () -> !closing);
        notification = new SessionNotification(this);
        active = this;
        Tunnel.change(Tunnel.STARTING);
        publish();
        worker.execute(this::open);
        network.watch();
        return START_NOT_STICKY;
    }

    public static void updateRules() {
        TunnelService service = active;
        if (service == null || service.closing) return;
        service.network.replace(OnDemand.read(service.prefs));
        service.publish();
        service.network.watch();
    }

    public boolean closing() { return closing; }

    /** The rules keep the VPN off here: stop the core and wait. */
    public void suspend() {
        Engine.log("правила: в этой сети VPN выключен");
        main.removeCallbacks(checkpoint);
        exit.stop();
        if (Tunnel.state == Tunnel.RUNNING && startedCore) history.save(Tunnel.total());
        await(false);
        worker.execute(() -> {
            if (startedCore) Engine.stop();
            startedCore = false;
            if (tun != null) try { tun.close(); } catch (IOException ignored) {}
            tun = null;
        });
    }

    private void await(boolean again) {
        Tunnel.retrying = again;
        Tunnel.error = null;
        Tunnel.clear();
        started = 0;
        Tunnel.change(Tunnel.WAITING);
        publish();
        if (again) network.retryLater();
    }

    /** A suitable network: connect again. */
    public void resume() {
        Engine.log("правила: подключение в этой сети");
        resumed = true;
        Tunnel.retrying = false;
        Tunnel.resetTraffic();
        Tunnel.change(Tunnel.STARTING);
        publish();
        worker.execute(this::open);
    }

    public static boolean cancelled() { return active==null || Tunnel.state!=Tunnel.STARTING; }

    private void open() {
        try {
            if (closing || prepare(this) != null || !ServerRefresh.readyForTunnel(this) || closing) throw new IOException();
            JSONArray servers=Connector.prepareServers(this,prefs,null);
            if (closing) return;
            mtu = Connector.mtu(prefs);
            // The server is chosen first: whether the TUN carries IPv6 depends on its exit.
            int index = Connector.choose(this, prefs, servers);
            if (index < 0 || TunnelService.cancelled()) throw new IOException();
            boolean v6 = Ipv6.enabled(this, prefs, servers.getJSONObject(index).optString("name"));
            tun = TunInterface.establish(this, prefs, mtu, v6);
            if (tun == null || closing) throw new IOException();
            tunV6 = v6;
            exit.coreChanged();
            startedCore = Connector.launch(this, prefs, tun.getFd(), mtu, servers, index);
            if (!startedCore) throw new IOException();
            main.post(() -> {
                if (closing) return;
                started = System.currentTimeMillis();
                history.start(this,Account.dashboard);
                if (Account.dashboard!=null) main.postDelayed(checkpoint,60000);
                main.removeCallbacks(updates);
                main.postDelayed(updates,60000);
                Tunnel.change(Tunnel.RUNNING);
                publish();
                exit.start(tunV6);
                network.apply();
            });
        } catch (Exception | LinkageError failure) {
            main.post(() -> {
                if (closing) return;
                if (tun == null && resumed && prepare(this) == null) {
                    // A network that has just appeared may not work yet.
                    await(true);
                } else if (tun == null) {
                    Tunnel.error = failure instanceof android.content.pm.PackageManager.NameNotFoundException
                            ? "Проверьте список приложений в маршрутизации." : "Не удалось создать VPN. Проверьте доступ и профиль.";
                    shutdown();
                } else {
                    // Hold the TUN instead of silently returning to the underlying network.
                    Engine.error("ядро не запущено, трафик заблокирован");
                    Tunnel.change(Tunnel.BLOCKED);
                    publish();
                    network.apply();
                }
            });
        }
    }

    /** null without a session, otherwise whether the tunnel carries IPv6. */
    public static Boolean ipv6Live() {
        TunnelService service = active;
        return service == null || service.tun == null ? null : service.tunV6;
    }

    /** Switch the server of an active session. Returns false when there is nothing to switch. */
    public static boolean reconnect() {
        TunnelService service = active;
        if (service == null || service.closing || service.tun == null
                || (Tunnel.state != Tunnel.RUNNING && Tunnel.state != Tunnel.BLOCKED && !Tunnel.switching)) return false;
        service.beginSwitch();
        return true;
    }

    private void beginSwitch() {
        if (Tunnel.switching) { again = true; return; }
        Tunnel.switching = true;
        again = false;
        Tunnel.error = null;
        exit.stop();
        if (startedCore) history.save(Tunnel.total());
        Tunnel.exitIp = Tunnel.exitCountry = null;
        Tunnel.ping = -1;
        Tunnel.change(Tunnel.STARTING);
        publish();
        // Without a core the tunnel has no DNS. Resolve the next server on the physical network.
        Network physical = startedCore ? null : NetworkWatcher.underlying(this);
        worker.execute(() -> switchCore(physical));
    }

    // The TUN stays up the whole time. Between the cores its packets are dropped and Go
    // refuses every outgoing socket, so nothing reaches the network outside the tunnel.
    private void switchCore(Network physical) {
        boolean kept = startedCore;
        try {
            do {
                again = false;
                JSONArray rows = Connector.prepareServers(this, prefs, physical);
                if (closing) return;
                int index = Connector.choose(this, prefs, rows);
                if (closing) return;
                if (index < 0) throw new IOException();
                if (again) continue;
                Engine.log("переключение: " + ServerList.name(index));
                if (startedCore) {
                    long down = Engine.traffic(0), up = Engine.traffic(1);
                    startedCore = false;
                    kept = false;
                    Engine.stop();
                    Tunnel.base.addAndGet(0, down);
                    Tunnel.base.addAndGet(1, up);
                }
                boolean v6 = Ipv6.enabled(this, prefs, rows.getJSONObject(index).optString("name"));
                if (v6 != tunV6) {
                    // The old core is stopped: the new interface takes the traffic and drops it until launch.
                    ParcelFileDescriptor next = TunInterface.establish(this, prefs, mtu, v6), old = tun;
                    if (next == null) throw new IOException();
                    tun = next;
                    tunV6 = v6;
                    try { old.close(); } catch (IOException ignored) {}
                }
                exit.coreChanged();
                startedCore = Connector.launch(this, prefs, tun.getFd(), mtu, rows, index);
                if (!startedCore) throw new IOException();
            } while (again && !closing);
        } catch (Exception | LinkageError failure) {
            Engine.error(kept ? "не удалось переключиться, остаётся прежний сервер"
                    : "ошибка переключения, трафик заблокирован");
        }
        boolean keptOld = kept;
        main.post(() -> {
            Tunnel.switching = false;
            if (closing) return;
            if (startedCore) {
                if (keptOld) Tunnel.error = "Не удалось переключить сервер";
                if (started == 0) {
                    // The session began without a working core.
                    started = System.currentTimeMillis();
                    history.start(this, Account.dashboard);
                    main.postDelayed(updates, 60000);
                }
                main.removeCallbacks(checkpoint);
                if (Account.dashboard != null) main.postDelayed(checkpoint, 60000);
                Tunnel.change(Tunnel.RUNNING);
                exit.start(tunV6);
            } else Tunnel.change(Tunnel.BLOCKED);
            publish();
            network.apply();
        });
    }

    private void shutdown() {
        if (closing) return;
        closing = true;
        main.removeCallbacks(checkpoint);
        if (exit != null) exit.stop();
        main.removeCallbacks(updates);
        if (network != null) network.stop();
        if (Tunnel.state==Tunnel.RUNNING && startedCore) history.save(Tunnel.total());
        main.removeCallbacks(tick);
        if (active != this) { stopSelf(); return; }
        Tunnel.change(Tunnel.STOPPING);
        worker.execute(() -> {
            try {
                if (startedCore) Engine.stop();
            } finally {
                if (tun != null) try { tun.close(); } catch (IOException ignored) {}
                main.post(() -> {
                    active = null;
                    Tunnel.switching = Tunnel.retrying = false;
                    Tunnel.clear();
                    stopForeground(STOP_FOREGROUND_REMOVE);
                    stopSelf();
                    Tunnel.change(Tunnel.OFF);
                });
            }
        });
    }

    @Override public void onRevoke() { main.post(this::shutdown); }

    @Override public void onDestroy() {
        if (active == this) shutdown();
        super.onDestroy();
    }
}
