package app.waevue.demo.routing;

import android.content.SharedPreferences;
import org.json.JSONException;
import java.util.*;

/** The user's own rules in the settings: three groups, one for each action. */
final class RuleStore {
    static final String[] ACTIONS = {"Блокировать", "Через VPN", "Напрямую без VPN"};
    private static final int LIMIT = 16000;
    private final SharedPreferences prefs;

    RuleStore(SharedPreferences prefs) { this.prefs = prefs; }

    List<String> entries(int group) {
        return Rules.split(prefs.getString("routes." + Routes.KEYS[group], ""));
    }

    /** Puts the rules into a group. A rule stands in one group only; old is the edited one, or null. */
    void save(List<String> rules, int group, String old, int from) throws JSONException {
        SharedPreferences.Editor edit = prefs.edit();
        for (int i = 0; i < ACTIONS.length; i++) {
            List<String> list = entries(i);
            int place = i == from && old != null ? list.indexOf(old) : -1;
            if (place >= 0) list.remove(place);
            for (String rule : rules) list.removeIf(item -> item.equalsIgnoreCase(rule));
            // An edited rule keeps its place in the list.
            if (i == group) list.addAll(place < 0 ? list.size() : Math.min(place, list.size()), rules);
            String text = String.join("\n", list);
            if (text.length() > LIMIT) throw new IllegalArgumentException("Список заполнен");
            Rules.parse(text);
            edit.putString("routes." + Routes.KEYS[i], text);
        }
        edit.apply();
    }

    void remove(int group, String rule) {
        List<String> list = entries(group);
        list.remove(rule);
        prefs.edit().putString("routes." + Routes.KEYS[group], String.join("\n", list)).apply();
    }
}
