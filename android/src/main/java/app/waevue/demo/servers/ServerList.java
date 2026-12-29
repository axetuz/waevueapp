package app.waevue.demo.servers;

import app.waevue.demo.account.SubscriptionUsage;
import app.waevue.demo.tunnel.Tunnel;
import android.content.*;
import android.os.*;
import org.json.*;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;

/** The servers as the user sees them: rows, the selection and the automatic row. */
public final class ServerList {
    private ServerList() {}

    public static final String AUTO="autoServer", AUTO_CHOSEN="autoChosen", AUTO_FLAG="⚡";

    /** The "Автоподключение" row is listed above the countries while the feature is on. */
    static boolean autoShown(SharedPreferences prefs) { return prefs.getBoolean(AUTO,true) && size()>0 && !preview; }
    public static boolean auto(SharedPreferences prefs) { return !cascade(prefs) && prefs.getBoolean(AUTO,true) && prefs.getBoolean(AUTO_CHOSEN,true); }
    public static final int CASCADE = -2;
    public static boolean cascade(SharedPreferences prefs) { return prefs.getBoolean("cascadeEnabled",false); }
    private static String cached;
    private static boolean saved;
    public static boolean hasChain(SharedPreferences prefs) {
        String json=prefs.getString("cascade","[]");
        if (!json.equals(cached)) {
            saved=app.waevue.demo.routing.Routes.chain(prefs).size()>=2;
            cached=json;
        }
        return saved && canConnect();
    }
    static int offset(SharedPreferences prefs) { return (hasChain(prefs)?1:0)+(autoShown(prefs)?1:0); }
    public static int count(SharedPreferences prefs) { return size()+offset(prefs); }
    /** Position in the list as the user sees it. Entry index, -1 for automatic, -2 for the chain. */
    public static int entryAt(SharedPreferences prefs,int position) { return position==0 && hasChain(prefs) ? CASCADE : position-offset(prefs); }
    public static int position(SharedPreferences prefs) {
        if (hasChain(prefs) && cascade(prefs)) return 0;
        return autoShown(prefs) && auto(prefs) ? offset(prefs)-1 : selected(prefs)+offset(prefs);
    }
    /** The tunnel runs the selected row: then the title and the flag show the server it actually uses
     *  (for the automatic row, the one it picked). Otherwise they show the selection. */
    public static boolean showsRunning(SharedPreferences prefs) {
        String current=Tunnel.current;
        if (Tunnel.state!=Tunnel.RUNNING || Tunnel.switching || current==null) return false;
        int i=entryAt(prefs,position(prefs));
        return i<0 || i<size() && current.equals(name(i));
    }
    public static String flagAt(SharedPreferences prefs,int position) {
        if (entryAt(prefs,position)==CASCADE) return "🔗";
        String code=Tunnel.currentCode;
        if (code!=null && code.length()==2 && position==position(prefs) && showsRunning(prefs))
            return Countries.flag(code.toUpperCase(Locale.ROOT));
        int i=entryAt(prefs,position);
        return i<0 ? AUTO_FLAG : i<size() ? entry(i).flag : "🌐";
    }
    public static String labelAt(SharedPreferences prefs,int position) {
        int i=entryAt(prefs,position);
        return i==CASCADE ? "Мультикаскад" : i<0 ? "Автоподключение" : name(i);
    }
    public static boolean preview;
    public static boolean canConnect() { return !preview && size()>0; }
    public static volatile List<Entry> entries = Collections.emptyList();
    public static Runnable listener;
    public static volatile boolean loading;
    public static String error;

    public static final class Entry {
        public final String name, flag, code, method;
        public Entry(JSONObject row) throws JSONException {
            name = row.getString("name");
            method = AutoSelect.method(row.optJSONObject("config"));
            code = row.getString("code");
            flag = Countries.flag(code);
        }
    }

    public static int size() { return entries.size(); }
    public static Entry entry(int i) { return entries.get(i); }
    public static String name(int i) {
        List<Entry> list = entries;
        return i>=0 && i<list.size() ? list.get(i).name : loading ? "Загрузка серверов…" : "Нет серверов";
    }

    public static int selected(SharedPreferences prefs) {
        String previous = prefs.getString("selectedServer", "");
        for (int i=0; i<size(); i++) if (entry(i).name.equals(previous)) return i;
        return 0;
    }

    public static List<Entry> labels(JSONArray rows) throws Exception {
        List<Entry> list = new ArrayList<>();
        for (int i=0; i<rows.length(); i++) list.add(new Entry(rows.getJSONObject(i)));
        return list;
    }

    public static void notifyUi() { if (listener != null) listener.run(); }

    public static void resetSelection(Context context) {
        entries = Collections.emptyList();
        preview = false;
        SubscriptionUsage.clear();
        Pings.times.clear();
        ServerRefresh.lastFetch = 0;
        context.getSharedPreferences("settings",Context.MODE_PRIVATE).edit().remove("selectedServer").remove("cascade").remove("cascadeEnabled").apply();
    }
}
