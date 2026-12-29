package app.waevue.demo.routing;

import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.VpnService;
import org.json.*;
import java.util.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** The routing settings as the tunnel gets them. */
public final class Routes {
    private Routes() {}

    static final String[] KEYS = {"block","vpn","direct"};
    public static final String[] PRESETS = {"Весь трафик через VPN", "Локальная сеть напрямую",
            "Россия напрямую · GeoIP, GeoSite и .ru, .рф, .su", "Блокировать локальную сеть"};
    public static final String[] MODES = {"Все приложения", "Только выбранные через VPN", "Выбранные без VPN"};

    public static void applyApps(VpnService.Builder builder, SharedPreferences prefs) throws Exception {
        int mode = prefs.getInt("appMode",0);
        if (mode==0) return;
        Set<String> selected = prefs.getStringSet("appList",Collections.emptySet());
        if (selected.isEmpty() || (mode!=1 && mode!=2)) throw new PackageManager.NameNotFoundException();
        for (String id : selected) {
            if (mode==1) builder.addAllowedApplication(id);
            else builder.addDisallowedApplication(id);
        }
    }

    public static int mask(SharedPreferences prefs) {
        return prefs.getInt("routeMask",1 << prefs.getInt("routePreset",0));
    }

    public static String summary(SharedPreferences prefs) {
        List<String> names=new ArrayList<>();
        for (int i=0;i<PRESETS.length;i++) if ((mask(prefs)&(1<<i))!=0) names.add(PRESETS[i]);
        return String.join(", ",names);
    }

    public static List<String> chain(SharedPreferences prefs) {
        List<String> names=new ArrayList<>();
        try {
            JSONArray saved=new JSONArray(prefs.getString("cascade","[]"));
            for (int i=0;i<saved.length();i++) names.add(saved.getString(i));
        } catch (JSONException e) { throw new IllegalStateException(e); }
        return names;
    }

    public static byte[] encode(SharedPreferences prefs) throws JSONException {
        JSONObject routes = new JSONObject().put("mask",mask(prefs));
        for (String key : KEYS) routes.put(key,Rules.parse(prefs.getString("routes."+key,"")));
        return routes.toString().getBytes(UTF_8);
    }
}
