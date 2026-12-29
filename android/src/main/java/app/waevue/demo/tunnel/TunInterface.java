package app.waevue.demo.tunnel;

import app.waevue.demo.Engine;
import app.waevue.demo.routing.Routes;
import app.waevue.demo.settings.DnsSettings;
import android.content.SharedPreferences;
import android.net.VpnService;
import android.os.ParcelFileDescriptor;

/** The network interface of the VPN: addresses, routes, DNS and the chosen apps. */
public final class TunInterface {
    private TunInterface() {}

    // Without an IPv6 address or route Android blocks the whole family for the VPN,
    // so apps fail over to IPv4 at once instead of waiting for IPv6 timeouts.
    public static ParcelFileDescriptor establish(VpnService service, SharedPreferences prefs, int mtu, boolean v6) throws Exception {
        VpnService.Builder builder = service.new Builder().setSession("Waevue · Xray")
                .setMtu(mtu).setBlocking(false)
                .addAddress("10.77.0.1", 32).addRoute("0.0.0.0", 0);
        if (v6) builder.addAddress("fd77:77::1", 128).addRoute("::", 0);
        int servers = 0;
        for (String ip : DnsSettings.current(prefs)) {
            if (!v6 && ip.contains(":")) continue;
            builder.addDnsServer(ip);
            servers++;
        }
        if (servers == 0) for (String ip : DnsSettings.FALLBACK) builder.addDnsServer(ip);
        Routes.applyApps(builder, prefs);
        Engine.log(v6 ? "туннель с IPv6" : "туннель без IPv6");
        return builder.establish();
    }
}
