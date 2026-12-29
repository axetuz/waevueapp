package app.waevue.demo.network;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.location.LocationManager;
import android.net.*;
import android.net.wifi.*;
import android.os.*;
import java.util.*;
import java.util.function.Consumer;

/** Reports the physical network the phone uses: Wi-Fi with its name, another one, or null for none. */
public final class NetworkWatcher {
    /** Where the phone is. The name is null outside Wi-Fi and when Android does not tell it. */
    public static final class Place {
        public final boolean wifi;
        public final String name;
        Place(boolean wifi,String name) { this.wifi=wifi; this.name=name; }
        @Override public boolean equals(Object other) {
            return other instanceof Place && ((Place)other).wifi==wifi && Objects.equals(((Place)other).name,name);
        }
        @Override public int hashCode() { return Objects.hash(wifi,name); }
    }

    private final class Callback extends ConnectivityManager.NetworkCallback {
        Callback() {}
        Callback(int flags) { super(flags); }
        @Override public void onCapabilitiesChanged(Network network,NetworkCapabilities caps) {
            networks.put(network,caps);
            settle();
        }
        @Override public void onLost(Network network) {
            networks.remove(network);
            settle();
        }
    }

    // Wi-Fi takes a moment to be checked by Android, and both networks overlap during a change.
    private static final int PAUSE=1500;
    private final Context context;
    private final Consumer<Place> listener;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final Map<Network,NetworkCapabilities> networks=new HashMap<>();
    private final Runnable report=this::report;
    private final ConnectivityManager manager;
    private final Callback callback;

    public NetworkWatcher(Context context,Consumer<Place> listener) {
        this.context=context;
        this.listener=listener;
        manager=context.getSystemService(ConnectivityManager.class);
        callback=Build.VERSION.SDK_INT>=31
                ?new Callback(ConnectivityManager.NetworkCallback.FLAG_INCLUDE_LOCATION_INFO):new Callback();
        // The default request leaves VPNs out.
        manager.registerNetworkCallback(new NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(),callback,main);
    }

    public void stop() {
        manager.unregisterNetworkCallback(callback);
        main.removeCallbacks(report);
    }

    private void settle() {
        main.removeCallbacks(report);
        main.postDelayed(report,PAUSE);
    }

    private void report() {
        NetworkCapabilities best=null;
        for (NetworkCapabilities caps:networks.values()) if (best==null || rank(caps)>rank(best)) best=caps;
        listener.accept(best==null?null:place(context,best));
    }

    /** What Android prefers itself: a network with working internet, and Wi-Fi among those. */
    private static int rank(NetworkCapabilities caps) {
        return (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)?2:0)
                +(caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)?1:0);
    }

    private static Place place(Context context,NetworkCapabilities caps) {
        boolean wifi=caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
        return new Place(wifi,wifi?name(context,caps):null);
    }

    @SuppressWarnings("deprecation")
    private static String name(Context context,NetworkCapabilities caps) {
        if (!allowed(context)) return null;
        WifiInfo info=null;
        if (Build.VERSION.SDK_INT>=31) {
            if (caps!=null && caps.getTransportInfo() instanceof WifiInfo) info=(WifiInfo)caps.getTransportInfo();
        } else {
            WifiManager wifi=context.getApplicationContext().getSystemService(WifiManager.class);
            if (wifi!=null) info=wifi.getConnectionInfo();
        }
        return info==null?null:clean(info.getSSID());
    }

    /** Android puts a name in quotes; without them it is a placeholder or bytes that are not text. */
    static String clean(String ssid) {
        if (ssid==null || ssid.length()<3 || !ssid.startsWith("\"") || !ssid.endsWith("\"")) return null;
        return ssid.substring(1,ssid.length()-1);
    }

    /** Android tells the name of the Wi-Fi network only to apps that may know the precise location. */
    public static boolean allowed(Context context) {
        return context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)==PackageManager.PERMISSION_GRANTED;
    }

    public static boolean locationOn(Context context) {
        return Build.VERSION.SDK_INT<28 || context.getSystemService(LocationManager.class).isLocationEnabled();
    }

    /** The internet connection under the VPN. */
    public static Network underlying(Context context) {
        ConnectivityManager manager = context.getSystemService(ConnectivityManager.class);
        for (Network network : manager.getAllNetworks()) {
            NetworkCapabilities caps = manager.getNetworkCapabilities(network);
            if (caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    && !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return network;
        }
        return null;
    }
}
