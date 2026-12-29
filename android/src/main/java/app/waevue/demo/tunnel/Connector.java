package app.waevue.demo.tunnel;

import app.waevue.demo.Engine;
import app.waevue.demo.TunnelService;
import app.waevue.demo.routing.Routes;
import app.waevue.demo.servers.AutoSelect;
import app.waevue.demo.servers.MobileProfile;
import app.waevue.demo.servers.Pings;
import app.waevue.demo.servers.ServerAddress;
import app.waevue.demo.servers.ServerList;
import app.waevue.demo.servers.ServerStore;
import app.waevue.demo.storage.GeoFiles;
import android.content.*;
import android.os.*;
import org.json.*;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** From the saved servers to a running core: resolve, choose, launch. */
public final class Connector {
    private Connector() {}

    public static int mtu(SharedPreferences prefs) {
        int value = prefs.getInt("mtu",1400);
        return value>=1280 && value<=1500 ? value : 1400;
    }

    // network: where to resolve server names, null for the default network.
    public static JSONArray prepareServers(Context c, SharedPreferences prefs, android.net.Network network) throws Exception {
        JSONArray rows=ServerStore.rows(c);
        if (rows.length()==0) throw new IOException();
        ServerList.entries = ServerList.labels(rows);
        int index = ServerList.selected(prefs);
        ServerAddress resolver=new ServerAddress(network);
        if (prefs.getBoolean("cascadeEnabled",false)) {
            List<String> names=Routes.chain(prefs);
            if (names.size()<2 || names.size()>32 || new HashSet<>(names).size()!=names.size()) throw new IOException();
            JSONArray hops=new JSONArray();
            JSONObject exit=null;
            for (String name:names) {
                if (TunnelService.cancelled()) throw new IOException();
                exit=null;
                for (int i=0;i<rows.length();i++) {
                    JSONObject row=rows.getJSONObject(i);
                    if (name.equals(row.getString("name"))) {
                        if (exit!=null) throw new IOException();
                        exit=row;
                    }
                }
                if (exit==null) throw new IOException();
                JSONObject config=exit.getJSONObject("config");
                MobileProfile.clean(config);
                resolver.prepare(config,false);
                hops.put(config.getJSONArray("outbounds").getJSONObject(0));
            }
            exit.put("cascadeConfig",new JSONObject().put("chain",true).put("outbounds",hops));
        } else if (ServerList.auto(prefs)) {
            for (int id:AutoSelect.candidates(rows,index,Pings.times)) {
                if (TunnelService.cancelled()) throw new IOException();
                JSONObject row=rows.getJSONObject(id);
                try { resolver.prepare(row.getJSONObject("config"),false); }
                catch (Exception unavailable) { row.put("unavailable",true); }
            }
        } else resolver.prepare(rows.getJSONObject(index).getJSONObject("config"),false);
        return rows;
    }

    /** The row to connect to: the selected one, or the fastest reply in automatic mode. */
    public static int choose(Context c,SharedPreferences prefs,JSONArray rows) throws Exception {
        int index=ServerList.selected(prefs);
        for (int i=0;i<rows.length();i++) if (rows.getJSONObject(i).has("cascadeConfig")) return i;
        if (!ServerList.auto(prefs)) return index;
        index=AutoSelect.measure(rows,index,GeoFiles.directory(c),AutoSelect.pingMode(prefs));
        return TunnelService.cancelled() ? -1 : index;
    }

    public static boolean launch(Context c,SharedPreferences prefs,int fd,int mtu,JSONArray rows,int index) throws Exception {
        JSONObject row=rows.getJSONObject(index);
        // Profiles cached by older versions may still carry subscription routing.
        MobileProfile.clean(row.getJSONObject("config"));
        JSONObject chain=row.optJSONObject("cascadeConfig");
        byte[] raw = (chain==null?row.getJSONObject("config"):chain).toString().getBytes(UTF_8);
        try {
            boolean started=Engine.launch(fd,GeoFiles.directory(c),raw,mtu,prefs.getBoolean("ads",false),Routes.encode(prefs));
            if (started) {
                Tunnel.slot = index;
                Tunnel.current = row.optString("name");
                Tunnel.currentCode = row.optString("code");
                if (chain==null && ServerList.auto(prefs)) prefs.edit().putString("selectedServer",row.optString("name")).apply();
                Engine.log("подключено: "+row.optString("name")+" · "+AutoSelect.method(row.getJSONObject("config")));
                // What the probes and the reading of the lists have left behind.
                Engine.trim();
            } else Engine.error("Xray не запустил профиль "+row.optString("name"));
            return started;
        }
        finally { Arrays.fill(raw,(byte)0); }
    }
}
