package app.waevue.demo.tunnel;

import android.content.SharedPreferences;
import java.util.*;
import org.json.*;

/** The networks where the VPN works. By default all of them. Same rules and storage as on iOS. */
public final class OnDemand {
    public static final int ANY=0, EXCEPT=1, ONLY=2, NEVER=3;
    private static final String KEY="onDemandRules";
    public int wifi=ANY;
    /** Wi-Fi names for EXCEPT and ONLY, compared letter for letter. */
    public final List<String> networks=new ArrayList<>();
    public boolean cellular=true;

    public static OnDemand read(SharedPreferences prefs) {
        OnDemand rules=new OnDemand();
        try {
            JSONObject saved=new JSONObject(prefs.getString(KEY,"{}"));
            rules.wifi=Math.max(ANY,Math.min(NEVER,saved.optInt("wifi",ANY)));
            rules.cellular=saved.optBoolean("cellular",true);
            JSONArray names=saved.optJSONArray("networks");
            for (int i=0;names!=null && i<names.length();i++) rules.networks.add(names.getString(i));
        } catch (JSONException broken) { return new OnDemand(); }
        return rules;
    }

    public void save(SharedPreferences prefs) {
        try {
            prefs.edit().putString(KEY,new JSONObject().put("wifi",wifi).put("cellular",cellular)
                    .put("networks",new JSONArray(networks)).toString()).apply();
        } catch (JSONException impossible) { throw new IllegalStateException(impossible); }
    }

    public boolean listed() { return wifi==EXCEPT || wifi==ONLY; }
    /** The decision depends on the name of the Wi-Fi network. */
    public boolean needsName() { return listed() && !networks.isEmpty(); }
    public boolean everywhere() { return cellular && (wifi==ANY || (wifi==EXCEPT && networks.isEmpty())); }
    boolean nowhere() { return !cellular && (wifi==NEVER || (wifi==ONLY && networks.isEmpty())); }

    /** Everything that is not Wi-Fi follows the choice for the mobile network.
     *  name: null when Android does not tell it. The VPN stays on then: better protected than not. */
    public boolean connects(boolean onWifi,String name) {
        if (!onWifi) return cellular;
        if (wifi==ANY || wifi==NEVER) return wifi==ANY;
        if (networks.isEmpty()) return wifi==EXCEPT;
        return name==null || networks.contains(name)==(wifi==ONLY);
    }

    public String summary() {
        if (everywhere()) return "Во всех сетях";
        if (nowhere()) return "Ни в одной сети";
        boolean one=networks.size()==1;
        String names=one?"«"+networks.get(0)+"»":"выбранных: "+networks.size();
        String place=wifi==ANY || (wifi==EXCEPT && networks.isEmpty())?"Wi-Fi"
                :wifi==NEVER || networks.isEmpty()?""
                :wifi==EXCEPT?"Wi-Fi, кроме "+names:one?"Wi-Fi "+names:"Wi-Fi из "+names;
        return !cellular?place:place.isEmpty()?"Мобильная сеть":"Мобильная сеть · "+place;
    }
}
