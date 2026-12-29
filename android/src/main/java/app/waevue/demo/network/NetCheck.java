package app.waevue.demo.network;

import app.waevue.demo.BuildConfig;
import app.waevue.demo.Engine;
import app.waevue.demo.tunnel.Tunnel;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.*;
import android.telephony.TelephonyManager;
import org.json.*;
import java.net.IDN;
import java.net.InetAddress;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Voluntary availability checks on the user's own connection, outside the tunnel.
 * Each target gets a DNS lookup and a TCP connect or a TLS handshake that is closed at once:
 * no request is sent and nothing is downloaded. Off by default; on only after the agreement.
 */
public final class NetCheck {
    public static final String ENABLED = "netCheck";
    // Version of the agreement the user accepted. Raise it when the published document changes.
    static final String TERMS = "netCheckTerms";
    static final int TERMS_VERSION = 1;
    private static final String LAST = "netCheckLast";
    private static final long INTERVAL = 6 * 3600_000L, MIN = 3600_000L, MAX = 7 * 24 * 3600_000L;
    static final int LIMIT = 30;
    static final Set<Integer> PORTS = new HashSet<>(Arrays.asList(80, 443, 853, 8080, 8443));
    private static final AtomicBoolean running = new AtomicBoolean();

    public static final String AGREEMENT =
            "Если вы согласны, Waevue иногда, не чаще раза в 6 часов, получает с сервера Waevue короткий список адресов "
            + "и проверяет их напрямую через ваше подключение к интернету, в обход VPN.\n\n"
            + "Что происходит при проверке:\n"
            + "• IP-адрес сайта определяется через DNS вашей сети;\n"
            + "• открывается TCP-соединение или выполняется TLS-рукопожатие, как при curl или TCP-пинге;\n"
            + "• соединение сразу закрывается. Запросы не отправляются, файлы не скачиваются и не запускаются, "
            + "поэтому получить вирус таким способом нельзя.\n\n"
            + "Ограничения: не больше " + LIMIT + " адресов за раз, только публичные адреса и порты 80, 443, 853, 8080 и 8443. "
            + "Устройства вашей локальной сети не проверяются. Одна проверка расходует несколько килобайт. "
            + "Проверки идут, только пока VPN выключен или подключён, и не во время смены сервера.\n\n"
            + "Что отправляется: для каждого адреса - доступен ли он, время ответа, тип ошибки и полученный IP-адрес, "
            + "а также тип сети (Wi-Fi или мобильная) и код мобильного оператора. Отчёт анонимный: "
            + "без аккаунта, контактов и списка приложений. Сервер видит IP-адрес, с которого пришёл отчёт.\n\n"
            + "Зачем: чтобы видеть, где и какие сервисы ограничены, и для аналитики свободы интернета.\n\n"
            + "Участие добровольное, его можно выключить в любой момент в настройках. "
            + "Полный текст соглашения будет опубликован отдельно.";

    private NetCheck() {}

    public static boolean enabled(SharedPreferences prefs) {
        return prefs.getBoolean(ENABLED, false) && prefs.getInt(TERMS, 0) >= TERMS_VERSION;
    }

    public static void accept(SharedPreferences prefs) {
        prefs.edit().putBoolean(ENABLED, true).putInt(TERMS, TERMS_VERSION).apply();
    }

    public static void disable(SharedPreferences prefs) {
        prefs.edit().putBoolean(ENABLED, false).remove(LAST).apply();
    }

    /** Called periodically while the app or the VPN is active. Runs at most once per interval. */
    public static void maybeRun(Context context) {
        Context c = context.getApplicationContext();
        SharedPreferences prefs = c.getSharedPreferences("settings", Context.MODE_PRIVATE);
        if (!enabled(prefs) || !quiet()) return;
        long now = System.currentTimeMillis(), last = prefs.getLong(LAST, 0);
        if (last > now) last = 0;
        if (now - last < prefs.getLong(LAST + "Interval", INTERVAL) || !running.compareAndSet(false, true)) return;
        // Mark the attempt first: a failing server is not asked again before the interval.
        prefs.edit().putLong(LAST, now).apply();
        new Thread(() -> {
            try { run(c, prefs); }
            catch (Exception | LinkageError failure) { Engine.log("проверка сети не выполнена"); }
            finally { running.set(false); }
        }, "netcheck").start();
    }

    // Never during a server switch: the kill-switch then blocks all traffic outside the tunnel.
    private static boolean quiet() {
        return Tunnel.settled();
    }

    private static void run(Context c, SharedPreferences prefs) throws Exception {
        Network network = physical(c);
        if (network == null) return;
        JSONObject tasks = new WaevueApi().netcheckTasks();
        long interval = tasks.optLong("interval", 0) * 1000;
        if (interval > 0) prefs.edit().putLong(LAST + "Interval", Math.max(MIN, Math.min(MAX, interval))).apply();
        JSONArray targets = tasks.optJSONArray("targets");
        if (targets == null || targets.length() == 0) return;
        JSONArray results = new JSONArray();
        for (int i = 0; i < targets.length() && results.length() < LIMIT; i++) {
            if (!enabled(prefs) || !quiet()) return; // turned off or a switch began: drop the report
            JSONObject target = valid(targets.optJSONObject(i));
            if (target == null) continue;
            results.put(check(network, target));
            Thread.sleep(300);
        }
        if (results.length() == 0 || !enabled(prefs)) return;
        JSONObject report = new JSONObject().put("terms", TERMS_VERSION).put("app", BuildConfig.VERSION_NAME)
                .put("network", kind(c, network)).put("results", results);
        String operator = operator(c, network);
        if (!operator.isEmpty()) report.put("operator", operator);
        new WaevueApi().netcheckResults(report);
        Engine.log("проверка сети: отправлено результатов " + results.length());
    }

    /** Only what the agreement allows: TCP or TLS, a public name or address, a web port. */
    public static JSONObject valid(JSONObject raw) {
        if (raw == null) return null;
        try {
            String id = raw.optString("id"), kind = raw.optString("kind", "tls"), host = raw.optString("host").trim();
            int port = raw.optInt("port", 443);
            if (!id.matches("[A-Za-z0-9._:-]{1,64}") || !("tcp".equals(kind) || "tls".equals(kind)) || !PORTS.contains(port))
                return null;
            boolean literal = host.contains(":") || host.matches("[0-9.]+");
            if (!literal) {
                host = IDN.toASCII(host, IDN.USE_STD3_ASCII_RULES).toLowerCase(Locale.ROOT);
                if (host.length() > 253 || !host.contains(".") || host.endsWith(".") || host.endsWith(".local")) return null;
            } else if (android.system.Os.inet_pton(host.contains(":") ? android.system.OsConstants.AF_INET6
                    : android.system.OsConstants.AF_INET, host) == null) return null;
            String sni = raw.optString("sni", literal ? "" : host);
            if (!sni.isEmpty() && !sni.matches("[a-z0-9.-]{1,253}")) return null;
            return new JSONObject().put("id", id).put("kind", kind).put("host", host).put("port", port).put("sni", sni);
        } catch (Exception invalid) {
            return null;
        }
    }

    private static JSONObject check(Network network, JSONObject target) throws JSONException {
        JSONObject result = new JSONObject().put("id", target.getString("id"));
        String host = target.getString("host");
        InetAddress[] addresses;
        try { addresses = network.getAllByName(host); }
        catch (Exception unresolved) { return result.put("ok", false).put("error", "dns"); }
        if (addresses.length == 0) return result.put("ok", false).put("error", "dns");
        InetAddress ip = addresses[0];
        for (InetAddress a : addresses) if (a instanceof java.net.Inet4Address) { ip = a; break; }
        String address = ip.getHostAddress();
        result.put("ip", address);
        // A public name that resolves to a local address is a typical DNS block: report it, do not connect.
        if (ip.isLoopbackAddress() || ip.isSiteLocalAddress() || ip.isLinkLocalAddress() || ip.isAnyLocalAddress()
                || ip.isMulticastAddress()) return result.put("ok", false).put("error", "dns-local");
        String[] reply = String.valueOf(Engine.text(Engine.check(address, target.getInt("port"),
                "tls".equals(target.getString("kind")), target.getString("sni")))).split("\n", -1);
        int ms = -1;
        try { ms = Integer.parseInt(reply[0]); } catch (NumberFormatException ignored) {}
        String error = reply.length > 1 ? reply[1] : "invalid";
        if ("invalid".equals(error) && ms < 0) error = "dns-local"; // also private ranges Java does not flag
        result.put("ok", ms > 0).put("ms", ms);
        if (ms <= 0) result.put("error", error);
        return result;
    }

    private static Network physical(Context c) {
        ConnectivityManager manager = c.getSystemService(ConnectivityManager.class);
        if (manager == null) return null;
        for (Network network : manager.getAllNetworks()) {
            NetworkCapabilities caps = manager.getNetworkCapabilities(network);
            if (caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                    && !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return network;
        }
        return null;
    }

    private static String kind(Context c, Network network) {
        NetworkCapabilities caps = c.getSystemService(ConnectivityManager.class).getNetworkCapabilities(network);
        if (caps == null) return "other";
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return "wifi";
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) return "cellular";
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) return "ethernet";
        return "other";
    }

    // MCC-MNC of the mobile network (country and operator), only when the check ran over it.
    private static String operator(Context c, Network network) {
        if (!"cellular".equals(kind(c, network))) return "";
        TelephonyManager phone = c.getSystemService(TelephonyManager.class);
        String code = phone == null ? "" : phone.getNetworkOperator();
        return code != null && code.matches("[0-9]{5,6}") ? code : "";
    }
}
