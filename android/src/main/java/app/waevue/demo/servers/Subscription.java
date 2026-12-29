package app.waevue.demo.servers;

import android.net.Uri;
import android.util.Base64;
import org.json.*;
import java.util.*;
import java.util.regex.*;
import static java.nio.charset.StandardCharsets.UTF_8;

public final class Subscription {
    private static final Pattern FLAG = Pattern.compile("[\\x{1F1E6}-\\x{1F1FF}]{2}");
    private static final Set<String> CODES = new HashSet<>(Arrays.asList(Locale.getISOCountries()));

    public static JSONArray parse(String text) throws Exception {
        text = text.replace("\ufeff", "").trim();
        if (!text.startsWith("{") && !text.startsWith("[") && !text.contains("://")) {
            try { text = new String(Base64.decode(text, Base64.DEFAULT), UTF_8).trim(); }
            catch (IllegalArgumentException ex) {
                text = new String(Base64.decode(text, Base64.URL_SAFE), UTF_8).trim();
            }
        }
        JSONArray result = new JSONArray();
        if (text.startsWith("{") || text.startsWith("[")) {
            unpack(new JSONTokener(text).nextValue(), result, 0);
        } else {
            for (String line : text.split("\\r?\\n")) {
                if (result.length() >= 128) break;
                try { ShareLink.read(line.trim(), result); } catch (Exception ignored) {}
            }
        }
        return result;
    }

    private static void unpack(Object data, JSONArray result, int depth) throws Exception {
        if (depth > 4 || result.length() >= 128) return;
        if (data instanceof JSONArray) {
            JSONArray array = (JSONArray)data;
            for (int i = 0; i < array.length() && result.length() < 128; i++) {
                try { unpack(array.get(i), result, depth+1); } catch (Exception ignored) {}
            }
        } else if (data instanceof String) {
            String text = ((String)data).trim();
            if (text.startsWith("{") || text.startsWith("[")) {
                unpack(new JSONTokener(text).nextValue(), result, depth+1);
            } else ShareLink.read(text, result);
        } else if (data instanceof JSONObject) {
            JSONObject item = (JSONObject)data;
            for (String key : new String[]{"servers", "data", "response", "profiles", "configs", "subscription"}) {
                if (item.has(key) && !item.has("outbounds") && !item.has("config")) {
                    unpack(item.get(key), result, depth+1);
                    return;
                }
            }
            Object value = item.opt("config");
            if (value == null) value = item.opt("xray");
            if (value == null) value = item.opt("link");
            if (value instanceof String && ((String)value).contains("://") && !((String)value).trim().startsWith("{")) {
                add(item, ShareLink.fromUri(Uri.parse((String)value)), result);
                return;
            }
            JSONObject config = value instanceof String ? new JSONObject((String)value)
                    : value instanceof JSONObject ? (JSONObject)value : item;
            if (config.has("outbounds")) add(item, config, result);
        }
    }

    private static String field(JSONObject obj, String... names) {
        for (String key : names) {
            Object value = obj.opt(key);
            if (value instanceof String && !((String)value).trim().isEmpty()) return ((String)value).trim();
        }
        return "";
    }

    public static String leadingFlag(JSONObject config) {
        if (config==null) return "";
        Matcher m = FLAG.matcher(field(config,"remarks").replaceFirst("^[\\p{Z}\\p{Cf}\\s]+",""));
        if (!m.lookingAt()) return "";
        String f=m.group();
        return ""+(char)('A'+f.codePointAt(0)-0x1f1e6)+(char)('A'+f.codePointAt(2)-0x1f1e6);
    }


    private static final Pattern TECH = Pattern.compile(
            "(?i).*\\b(vless|vmess|trojan|reality|xhttp|grpc|ws|tcp|udp|tls|hysteria2?|hy2|xtls|vision|cdn|premium|free|test|gbps|mbps|ipv[46])\\b.*|.*\\d.*");

    // Only the city: drop the country in any language, its code, and technical details.
    public static String city(String label, String code) {
        String text = label;
        if (!code.isEmpty()) {
            Locale place = new Locale("", code);
            for (String name : new String[]{place.getDisplayCountry(Countries.RU), place.getDisplayCountry(Locale.ENGLISH), code}) {
                if (name.isEmpty()) continue;
                text = text.replaceAll("(?iu)(^|[\\s,|·•\\-\\u2013\\u2014/(\\[])" + Pattern.quote(name) + "(?=$|[\\s,|·•\\-\\u2013\\u2014/)\\]])", "$1");
            }
        }
        for (String part : text.split("[|·•,/()\\[\\]]|\\s[-\\u2013\\u2014]\\s")) {
            String candidate = part.replaceAll("^[\\s\\-\\u2013\\u2014:]+|[\\s\\-\\u2013\\u2014:]+$", "").replaceAll("\\s+", " ");
            if (candidate.length() >= 2 && candidate.length() <= 40 && !TECH.matcher(candidate).matches()
                    && candidate.matches("[\\p{L} .'’-]+")) return candidate;
        }
        return "";
    }
    static void add(JSONObject item, JSONObject config, JSONArray result) throws Exception {
        String label = field(item, "name", "remarks", "title");
        if (label.isEmpty()) label = field(config, "remarks");
        String code = field(item, "countryCode", "country_code", "country", "iso").toUpperCase(Locale.ROOT);
        String leading = leadingFlag(config);
        if (!leading.isEmpty()) code=leading;
        Matcher flag = FLAG.matcher(label);
        if (!CODES.contains(code) && flag.find()) {
            String f = flag.group();
            code = "" + (char)('A'+f.codePointAt(0)-0x1f1e6) + (char)('A'+f.codePointAt(2)-0x1f1e6);
        }
        label = FLAG.matcher(label).replaceAll("").replaceAll("[\\p{Cntrl}\\p{Cf}]", "").trim();
        if (!CODES.contains(code)) {
            String prefix = label.split("[^a-zA-Z]+",2)[0].toUpperCase(Locale.ROOT);
            if (CODES.contains(prefix)) code = prefix;
            else for (String iso : CODES) {
                Locale locale = new Locale("",iso);
                if (locale.getDisplayCountry(Countries.RU).equalsIgnoreCase(code) || locale.getDisplayCountry(Locale.ENGLISH).equalsIgnoreCase(code)
                        || label.toLowerCase(Countries.RU).startsWith(locale.getDisplayCountry(Countries.RU).toLowerCase(Countries.RU))
                        || label.toLowerCase(Locale.ROOT).startsWith(locale.getDisplayCountry(Locale.ENGLISH).toLowerCase(Locale.ROOT))) {
                    code = iso;
                    break;
                }
            }
        }
        if (!CODES.contains(code)) code = "";
        String city = field(item, "city");
        String country = Countries.name(code);
        label = city.isEmpty() ? city(label, code) : city(city, code);
        if (!country.isEmpty()) label = country + (label.isEmpty() ? "" : ", " + label);
        if (label.isEmpty()) label = "Сервер " + (result.length()+1);
        if (label.length() > 80) label = label.substring(0,80);
        if (config == item) {
            for (String k : new String[]{"id","country","country_code","countryCode","name","city","title","iso"}) config.remove(k);
        }
        result.put(new JSONObject().put("code",code).put("name",label).put("config",config));
    }
}
