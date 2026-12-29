package app.waevue.demo.home;

import app.waevue.demo.MainActivity;
import app.waevue.demo.TunnelService;
import app.waevue.demo.account.Account;
import app.waevue.demo.servers.ServerList;
import app.waevue.demo.servers.ServerRefresh;
import app.waevue.demo.tunnel.Tunnel;
import android.content.*;
import android.net.VpnService;

/** Starts and stops the VPN and changes its server from the screens. */
public final class ConnectionControl {
    private static final int CONSENT = 32;
    private final MainActivity activity;

    public ConnectionControl(MainActivity activity) { this.activity = activity; }

    /** Android has asked the user about the VPN. */
    public void allowed(int request) {
        if (request == CONSENT && VpnService.prepare(activity) == null) startTunnel();
    }

    /** The big button. */
    void toggle() {
        if (Tunnel.state != Tunnel.OFF) {
            activity.startService(new Intent(activity, TunnelService.class).setAction(TunnelService.STOP));
        } else if (ServerRefresh.registrationRequired) {
            activity.account.device();
        } else if (!ServerList.canConnect()) {
            if (Account.name == null) activity.account.act();
            else ServerRefresh.refresh(activity,true);
        } else {
            Intent consent = VpnService.prepare(activity);
            if (consent != null) activity.startActivityForResult(consent, CONSENT);
            else startTunnel();
        }
    }

    private void startTunnel() {
        try {
            activity.startForegroundService(new Intent(activity, TunnelService.class));
        } catch (IllegalStateException | SecurityException unavailable) {
            activity.message("Android не разрешил запуск VPN");
        }
    }

    // The setting adds the "Автоподключение" row. Choosing a country keeps the row available.
    public void automatic(boolean enabled) {
        activity.preferences.edit().putBoolean(ServerList.AUTO,enabled).putBoolean(ServerList.AUTO_CHOSEN,enabled).apply();
        activity.relist();
    }

    /** position: a row of the visible list, the automatic row included. */
    public void choose(int position) {
        int state = Tunnel.state;
        if (state == Tunnel.STOPPING || (state == Tunnel.STARTING && !Tunnel.switching)) {
            activity.message("Дождитесь подключения");
            activity.keepSelection();
            return;
        }
        int id = ServerList.entryAt(activity.preferences, position);
        if (id >= ServerList.size()) return;
        boolean wasChain=ServerList.cascade(activity.preferences);
        boolean wasAuto = ServerList.auto(activity.preferences);
        String previous = activity.preferences.getString("selectedServer", "");
        SharedPreferences.Editor edit = activity.preferences.edit();
        edit.putBoolean("cascadeEnabled",id==ServerList.CASCADE);
        if (id < 0) edit.putBoolean(ServerList.AUTO_CHOSEN, id==-1);
        else edit.putBoolean(ServerList.AUTO_CHOSEN, false).putString("selectedServer", ServerList.name(id));
        edit.apply();
        activity.select(position);
        if (state == Tunnel.OFF || state == Tunnel.WAITING) return;
        boolean same = state == Tunnel.RUNNING && !Tunnel.switching
                && !wasChain && (id < 0 ? wasAuto : !wasAuto && ServerList.name(id).equals(previous) && ServerList.name(id).equals(Tunnel.current));
        if (!same && !TunnelService.reconnect()) activity.message("Сервер изменится при следующем подключении");
    }
}
