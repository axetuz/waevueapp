package app.waevue.demo.servers;

import app.waevue.demo.Engine;
import app.waevue.demo.TunnelService;
import android.os.SystemClock;
import org.json.*;
import java.util.*;
import static java.nio.charset.StandardCharsets.UTF_8;

public final class AutoSelect {
    public static final String PING = "pingMode";
    public static final String[] PINGS = {"Напрямую · TCP / UDP", "Через прокси", "Через прокси поочерёдно"};
    public static final String[] PING_NOTES = {
            "Время TCP-соединения с сервером, для Hysteria2 - ответ на пакет QUIC по UDP. Быстро, но не проверяет, пропускает ли сервер трафик.",
            "TLS-рукопожатие с 1.1.1.1 через временное ядро Xray, по три сервера одновременно. Учитывает весь путь до выхода.",
            "То же через прокси, но серверы подключаются по одному. Медленнее, зато замеры не мешают друг другу."};

    public static int pingMode(android.content.SharedPreferences prefs) {
        return Math.max(0, Math.min(2, prefs.getInt(PING, 1)));
    }

    // The server address after ServerAddress.prepare, which replaces names with IP addresses.
    public static int direct(JSONObject row) throws JSONException {
        JSONObject out = row.getJSONObject("config").getJSONArray("outbounds").getJSONObject(0);
        JSONObject peer = out.getJSONObject("settings");
        if (peer.has("vnext")) peer = peer.getJSONArray("vnext").getJSONObject(0);
        else if (peer.has("servers")) peer = peer.getJSONArray("servers").getJSONObject(0);
        String address = peer.optString("address");
        int port = peer.optInt("port");
        if (!address.contains(":") && !address.matches("[0-9.]+")) return -1;
        JSONObject stream = out.optJSONObject("streamSettings");
        boolean udp = "hysteria".equals(out.optString("protocol"))
                || stream != null && "kcp".equals(stream.optString("network"));
        return Engine.directPing(address, port, udp);
    }

    static int ping(JSONObject row, String geo, int mode) throws JSONException {
        return mode == 0 ? direct(row) : probe(row, geo);
    }

    public static String method(JSONObject config) {
        if (config==null) return "";
        JSONArray out=config.optJSONArray("outbounds");
        JSONObject proxy=out==null ? null : out.optJSONObject(0);
        if (proxy==null) return "";
        JSONObject stream=proxy.optJSONObject("streamSettings");
        if (stream==null) return "";
        return (proxy.optString("protocol")+" · "+stream.optString("network","tcp")
                +" · "+stream.optString("security")).toUpperCase(Locale.ROOT);
    }

    public interface Probe { long latency(int index) throws Exception; }

    // Servers with a measured ping come first, fastest on top. The rest keep the previous order:
    // one of each protocol, transport and security combination before the repeats.
    public static List<Integer> candidates(JSONArray rows,int preferred,Map<String,Integer> pings) throws JSONException {
        List<Integer> known=new ArrayList<>(), first=new ArrayList<>(), rest=new ArrayList<>();
        Set<String> methods=new HashSet<>();
        for (int i=0;i<rows.length();i++) {
            int id=(preferred+i)%rows.length();
            JSONObject row=rows.getJSONObject(id);
            Integer ms=pings.get(row.optString("name"));
            if (ms!=null && ms>0) { known.add(id); continue; }
            if (ms!=null) { rest.add(id); continue; } // failed last time: try it last
            String key=method(row.getJSONObject("config"));
            (methods.add(key)?first:rest).add(id);
        }
        known.sort(Comparator.comparingInt(id -> pings.get(rows.optJSONObject(id).optString("name"))));
        known.addAll(first);
        known.addAll(rest);
        return known.subList(0,Math.min(6,known.size()));
    }

    public static List<Integer> candidates(JSONArray rows,int preferred) throws JSONException {
        return candidates(rows,preferred,Collections.emptyMap());
    }

    public static int choose(List<Integer> order,Probe probe) throws Exception {
        long best=Long.MAX_VALUE;
        int choice=-1, good=0;
        for (int id:order) {
            long time=probe.latency(id);
            if (time<0) continue;
            if (time<best) { best=time; choice=id; }
            if (++good==3) break;
        }
        return choice;
    }

    public static int choose(JSONArray rows,int preferred,Probe probe) throws Exception {
        return choose(candidates(rows,preferred),probe);
    }

    static int probe(JSONObject row,String geo) throws JSONException {
        MobileProfile.clean(row.getJSONObject("config"));
        byte[] raw=row.getJSONObject("config").toString().getBytes(UTF_8);
        try { return Engine.probe(geo,raw); }
        finally { Arrays.fill(raw,(byte)0); }
    }

    public static int measure(JSONArray rows,int preferred,String geo,int mode) throws Exception {
        long deadline=SystemClock.elapsedRealtime()+9000;
        int[] times=new int[rows.length()];
        int choice=choose(candidates(rows,preferred,Pings.times),index -> {
            JSONObject row=rows.getJSONObject(index);
            if (row.optBoolean("unavailable") || TunnelService.cancelled() || SystemClock.elapsedRealtime()>=deadline) return -1;
            int ms=ping(row,geo,mode);
            // A direct reply only shows the server is up: make sure it also passes traffic.
            if (mode==0 && ms>0 && probe(row,geo)<=0) ms=-1;
            times[index]=ms;
            Pings.times.put(row.optString("name"),ms);
            return ms;
        });
        if (choice>=0) Engine.log("автовыбор: "+rows.getJSONObject(choice).optString("name")+" · "+times[choice]+" мс");
        else Engine.error("автовыбор: ни один сервер не ответил");
        return choice;
    }
}
