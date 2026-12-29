package app.waevue.demo.tunnel;

import app.waevue.demo.Engine;
import app.waevue.demo.TunnelService;
import android.content.SharedPreferences;
import android.os.Handler;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;

/** Asks the exit about itself while the VPN runs: ping, address, country and whether IPv6 works. */
public final class ExitMonitor {
    private static final ExecutorService prober = Executors.newSingleThreadExecutor();
    private final SharedPreferences prefs;
    private final Handler main;
    private final BooleanSupplier open;
    private final Runnable again = () -> refresh(false);
    private boolean v6;
    private volatile boolean v6Checked;

    public ExitMonitor(SharedPreferences prefs, Handler main, BooleanSupplier open) {
        this.prefs = prefs;
        this.main = main;
        this.open = open;
    }

    /** A core has just started. v6: the tunnel carries IPv6. */
    public void start(boolean v6) {
        this.v6 = v6;
        refresh(true);
    }

    public void stop() { main.removeCallbacks(again); }

    /** Another core: its IPv6 is not checked yet. */
    public void coreChanged() { v6Checked = false; }

    private boolean running() { return open.getAsBoolean() && Tunnel.state == Tunnel.RUNNING; }

    private void refresh(boolean full) {
        stop();
        if (!running()) return;
        boolean details = full || Tunnel.exitIp == null;
        prober.execute(() -> {
            String text = null;
            try { text = Engine.text(Engine.info(details)); }
            catch (LinkageError ignored) {}
            String reply = text;
            main.post(() -> show(reply));
        });
    }

    private void show(String reply) {
        if (!running() || Tunnel.switching) return;
        String[] parts = reply == null ? new String[0] : reply.split("\n", -1);
        try { Tunnel.ping = parts.length > 0 ? Integer.parseInt(parts[0]) : -1; }
        catch (NumberFormatException ignored) { Tunnel.ping = -1; }
        if (parts.length > 2 && !parts[1].isEmpty()) {
            Tunnel.exitIp = parts[1];
            Tunnel.exitCountry = parts[2];
        }
        Tunnel.notifyUi();
        main.postDelayed(again, Tunnel.ping < 0 ? 10000 : 30000);
        if (Tunnel.ping > 0) checkIpv6();
    }

    // In automatic mode, verify once per core that IPv6 works through the exit. If IPv4 works
    // and IPv6 does not, remember the server and rebuild the tunnel without IPv6.
    private void checkIpv6() {
        if (v6Checked || !v6 || Ipv6.mode(prefs) != 0) return;
        v6Checked = true;
        String server = Tunnel.current;
        prober.execute(() -> {
            int result;
            try { result = Engine.ipv6(); }
            catch (LinkageError ignored) { return; }
            if (result == 1) Engine.log("IPv6 через сервер работает");
            if (result != 0) return;
            main.post(() -> {
                if (!running() || Tunnel.switching || server == null || !server.equals(Tunnel.current)) return;
                Engine.error("IPv6 через сервер не работает, туннель пересобирается без IPv6");
                Ipv6.markBroken(prefs, server);
                TunnelService.reconnect();
            });
        });
    }
}
