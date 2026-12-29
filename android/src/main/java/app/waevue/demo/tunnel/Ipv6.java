package app.waevue.demo.tunnel;

import app.waevue.demo.TunnelService;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.*;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.util.*;

/** IPv6 inside the tunnel: on, off, or decided from the network and the exit node. */
public final class Ipv6 {
    public static final String MODE = "ipv6Mode";
    public static final String[] MODES = {"Автоматически", "Включён", "Выключен"};
    // Servers whose exit did not reach IPv6, as "time|name". They are tried again after a day.
    private static final String BROKEN = "ipv6Broken";
    private static final long RETRY = 24 * 3600_000L;

    private Ipv6() {}

    public static int mode(SharedPreferences prefs) {
        return Math.max(0, Math.min(2, prefs.getInt(MODE, 0)));
    }

    /** Whether the tunnel should carry IPv6 for this server. */
    public static boolean enabled(Context c, SharedPreferences prefs, String server) {
        switch (mode(prefs)) {
            case 1: return true;
            case 2: return false;
            default: return network(c) && !broken(prefs, server);
        }
    }

    /** The physical network has a global IPv6 address and an IPv6 default route. */
    public static boolean network(Context c) {
        ConnectivityManager manager = c.getSystemService(ConnectivityManager.class);
        if (manager == null) return false;
        for (Network network : manager.getAllNetworks()) {
            NetworkCapabilities caps = manager.getNetworkCapabilities(network);
            if (caps == null || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    || caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue;
            LinkProperties link = manager.getLinkProperties(network);
            if (link != null && global(link)) return true;
        }
        return false;
    }

    private static boolean global(LinkProperties link) {
        boolean address = false, route = false;
        for (LinkAddress item : link.getLinkAddresses()) {
            InetAddress ip = item.getAddress();
            // Link-local, loopback and unique local (fc00::/7) addresses do not reach the internet.
            if (ip instanceof Inet6Address && !ip.isLinkLocalAddress() && !ip.isLoopbackAddress()
                    && !ip.isSiteLocalAddress() && (ip.getAddress()[0] & 0xfe) != 0xfc) address = true;
        }
        for (RouteInfo item : link.getRoutes())
            if (item.isDefaultRoute() && item.getDestination().getAddress() instanceof Inet6Address) route = true;
        return address && route;
    }

    public static boolean broken(SharedPreferences prefs, String server) {
        if (server == null) return false;
        long now = System.currentTimeMillis();
        for (String entry : prefs.getStringSet(BROKEN, Collections.emptySet())) {
            String[] parts = entry.split("\\|", 2);
            try {
                if (parts.length == 2 && parts[1].equals(server) && now - Long.parseLong(parts[0]) < RETRY) return true;
            } catch (NumberFormatException ignored) {}
        }
        return false;
    }

    public static void markBroken(SharedPreferences prefs, String server) {
        if (server == null) return;
        long now = System.currentTimeMillis();
        Set<String> kept = new HashSet<>();
        for (String entry : prefs.getStringSet(BROKEN, Collections.emptySet())) {
            String[] parts = entry.split("\\|", 2);
            try {
                if (parts.length == 2 && !parts[1].equals(server) && now - Long.parseLong(parts[0]) < RETRY) kept.add(entry);
            } catch (NumberFormatException ignored) {}
        }
        kept.add(now + "|" + server);
        prefs.edit().putStringSet(BROKEN, kept).apply();
    }

    public static void forget(SharedPreferences prefs) {
        prefs.edit().remove(BROKEN).apply();
    }

    /** Settings subtitle, with the automatic decision spelled out. */
    public static String summary(Context c, SharedPreferences prefs) {
        int mode = mode(prefs);
        if (mode != 0) return MODES[mode];
        if (!network(c)) return "Авто · выключен, в сети нет IPv6";
        Boolean live = TunnelService.ipv6Live();
        if (live != null) return live ? "Авто · включён" : "Авто · выключен, сервер не поддерживает";
        return "Авто · включён";
    }
}
