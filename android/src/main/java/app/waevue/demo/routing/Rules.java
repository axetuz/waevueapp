package app.waevue.demo.routing;

import app.waevue.demo.Engine;
import android.net.Uri;
import org.json.*;
import java.net.IDN;
import java.util.*;

/** The text of routing rules: how the user writes them, how they are stored and how the core reads them.
 *  Domains: example.org or domain: (with subdomains), full:, keyword:, regexp:, geosite:list[@attribute].
 *  Addresses: an IP, a network, geoip:ru and geoip:!ru for everything else. */
public final class Rules {
    private Rules() {}

    public static final int MAX = 512;
    private static final String REGEXP = "regexp:";

    /** Stored rules stand on lines of their own. Older versions also split them by commas and spaces,
     *  which a regular expression may contain. */
    public static List<String> split(String text) {
        List<String> rules = new ArrayList<>();
        for (String line : text.split("[\\r\\n]+")) {
            line = line.trim();
            if (line.regionMatches(true, 0, REGEXP, 0, REGEXP.length())) rules.add(line);
            else for (String token : line.split("[,\\s]+")) if (!token.isEmpty()) rules.add(token);
        }
        return rules;
    }

    /** One rule from what the user typed or pasted: a link becomes its site. */
    public static String clean(String text) {
        String rule = text.trim();
        if (rule.regionMatches(true, 0, REGEXP, 0, REGEXP.length())) return REGEXP + rule.substring(REGEXP.length()).trim();
        rule = rule.toLowerCase(Locale.ROOT);
        if (rule.startsWith("https://") || rule.startsWith("http://")) {
            Uri link = Uri.parse(rule);
            if (link.getHost() == null || link.getUserInfo() != null) throw new IllegalArgumentException("Проверьте ссылку");
            rule = link.getHost().replace("[", "").replace("]", "");
        }
        if (rule.startsWith("*.")) rule = rule.substring(2);
        if (!rule.matches("[0-9.]+") && rule.endsWith(".")) rule = rule.substring(0, rule.length() - 1);
        if (rule.isEmpty()) throw new IllegalArgumentException("Укажите сайт, адрес или категорию");
        return rule;
    }

    /** The rule as the core reads it: names in other alphabets are encoded. */
    static String encoded(String rule) {
        if (rule.startsWith(REGEXP)) return rule;
        String value = rule.toLowerCase(Locale.ROOT), prefix = "";
        for (String kind : new String[]{"domain:", "full:"}) if (value.startsWith(kind)) {
            prefix = kind;
            value = value.substring(kind.length());
        }
        if (value.matches("[\\x00-\\x7f]*")) return prefix + value;
        try { return prefix + IDN.toASCII(value, IDN.USE_STD3_ASCII_RULES).toLowerCase(Locale.ROOT); }
        catch (IllegalArgumentException broken) { return ""; }
    }

    /** Checks the rules of one group and sorts them for the core. */
    public static JSONObject parse(String text) throws JSONException {
        JSONArray domains = new JSONArray(), ips = new JSONArray();
        for (String rule : split(text)) {
            if (domains.length() + ips.length() >= MAX) throw new IllegalArgumentException("Максимум " + MAX + " правил");
            String ready = encoded(rule);
            switch (Engine.ruleKind(ready)) {
                case 1: domains.put(ready); break;
                case 2: ips.put(ready); break;
                default: throw new IllegalArgumentException("Проверьте «" + rule.substring(0, Math.min(40, rule.length())) + "»");
            }
        }
        return new JSONObject().put("domains", domains).put("ips", ips);
    }

    /** What a rule covers, in words. "" while it is not finished. index may be null. */
    static String explain(String rule, GeoIndex index) {
        int colon = rule.indexOf(':');
        String kind = colon < 0 ? "" : rule.substring(0, colon), value = rule.substring(colon + 1);
        switch (Engine.ruleKind(encoded(rule))) {
            case 0: return "";
            case 2:
                if (!kind.equals("geoip")) return rule.contains("/") ? "Сеть" : "Один адрес";
                boolean except = value.startsWith("!");
                return (except ? "Все адреса, кроме: " : "Адреса: ") + GeoIndex.title(true, except ? value.substring(1) : value);
            default:
                switch (kind) {
                    case "geosite": return geosite(value, index);
                    case "full": return "Только этот домен, без поддоменов";
                    case "keyword": return "Все домены, в имени которых есть «" + value + "»";
                    case "regexp": return "Домены по регулярному выражению";
                    default: return "Домен и все поддомены";
                }
        }
    }

    private static String geosite(String value, GeoIndex index) {
        String[] parts = value.split("@");
        GeoIndex.Category found = index == null ? null : index.find(false, parts[0]);
        String title = GeoIndex.title(false, parts[0]);
        StringBuilder text = new StringBuilder(title.isEmpty() ? "Список сайтов" : title);
        if (parts.length > 1) for (int i = 1; i < parts.length; i++) text.append(" · ").append(GeoIndex.attribute(parts[i]));
        else if (found != null) text.append(" · ").append(GeoIndex.size(found));
        return text.toString();
    }
}
