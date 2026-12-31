package app.waevue.demo.dev;

import app.waevue.demo.account.Avatar;
import app.waevue.demo.home.TrafficView;
import app.waevue.demo.servers.MobileProfile;
import app.waevue.demo.servers.Subscription;
import app.waevue.demo.servers.SubscriptionDevice;
import android.os.SystemClock;
import org.json.*;
import java.net.*;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import javax.net.ssl.*;

// Raw responses are held separately from the sanitized history, only during explicit capture.
public final class HttpLog {
    static final int CAPACITY=50;
    private static final ArrayDeque<Entry> history=new ArrayDeque<>();
    private static final DateTimeFormatter CLOCK=DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT);
    private static volatile long since;
    static volatile boolean enabled=true;
    static volatile long revision;

    public static final class Entry {
        public final String time, request, headers, preview, problem;
        final int status;
        final long ms;
        public Entry(String request,int status,long ms,String headers,String preview,String problem) {
            this.time=LocalTime.now().format(CLOCK);
            this.request=request;
            this.status=status;
            this.ms=ms;
            this.headers=headers;
            this.preview=preview;
            this.problem=problem;
        }
        public boolean failed() { return status<200 || status>=300 || !problem.isEmpty(); }
        String code() { return status>0 ? Integer.toString(status) : "Сеть"; }
        String summary() { return code()+" · "+ms+" мс"; }
    }

    private static final LinkedHashMap<Entry,String> originals=new LinkedHashMap<>();
    private static final android.os.Handler timer=new android.os.Handler(android.os.Looper.getMainLooper());
    private static final Runnable expire=() -> capture(false);
    private static long captureStart, deadline;

    public static synchronized boolean capturing(long start) {
        return enabled && start>=captureStart && SystemClock.elapsedRealtime()<deadline;
    }

    public static synchronized void capture(boolean on) {
        timer.removeCallbacks(expire);
        originals.clear();
        captureStart=SystemClock.elapsedRealtimeNanos();
        deadline=0;
        if (on && enabled) {
            deadline=SystemClock.elapsedRealtime()+300000;
            timer.postDelayed(expire,300000);
        }
        revision++;
    }

    public static synchronized String original(Entry item) {
        return capturing(Long.MAX_VALUE)?originals.get(item):null;
    }

    public static synchronized void clear() {
        capture(false);
        since=SystemClock.elapsedRealtimeNanos();
        history.clear();
        revision++;
    }

    public static synchronized void enable(boolean on) {
        since=SystemClock.elapsedRealtimeNanos();
        if (!on) capture(false);
        enabled=on;
        revision++;
    }

    public static synchronized List<Entry> snapshot() { return new ArrayList<>(history); }
    public static synchronized Entry latest() {return history.peekFirst();}

    private static String route(String path) {
        if (path.equals("subscription")) return "Подписка";
        if (path.equals("avatar")) return "/account/avatars/{id}";
        int query=path.indexOf('?');
        if (query>=0) path=path.substring(0,query);
        switch (path) {
            case "/auth/app/sign-up/request": case "/auth/app/sign-up/confirm": case "/auth/app/sign-in": case "/auth/app/two-factor/verify":
            case "/auth/app/session": case "/auth/app/sign-out": case "/app/me": case "/app/countries":
            case "/subscriptions/presets": case "/account/me": case "/account/me/avatar":
            case "/account/me/wallet/transactions": case "/app/updates":
            case "/auth/app/password-reset/request": case "/auth/app/password-reset/confirm": return path;
            default: return path.startsWith("/subscriptions/")?"/subscriptions/{id}":"API Waevue";
        }
    }

    private static String reason(int status,Exception error) {
        if (error instanceof SubscriptionDevice.Refused)
            return ((SubscriptionDevice.Refused)error).missing?"Сервер требует HWID":"Лимит устройств";
        if (error instanceof SocketTimeoutException) return "Истекло время ожидания";
        if (error instanceof UnknownHostException) return "Не удалось разрешить имя DNS";
        if (error instanceof SSLException) return "Ошибка TLS";
        if (error instanceof ConnectException) return "Не удалось подключиться";
        if (error instanceof JSONException) return "Некорректный JSON";
        if (status>=300 && status<400) return "Перенаправление не выполнено";
        if (status>=400) return "Ошибка HTTP "+status;
        if (error!=null) return status>0?"Ошибка чтения ответа":"Ошибка сети";
        return "";
    }

    private static String headers(HttpsURLConnection conn) {
        if (conn==null) return "";
        StringBuilder text=new StringBuilder();
        String type=conn.getContentType();
        if (type!=null) {
            type=type.split(";",2)[0].trim().toLowerCase(Locale.ROOT);
            if (!type.matches("application/(json|octet-stream|problem\\+json)|text/(plain|html)|image/(jpeg|png|webp)"))
                type="другой формат";
            text.append("Content-Type: ").append(type).append('\n');
        }
        for (String key:new String[]{"Content-Length","Retry-After"}) {
            String value=conn.getHeaderField(key);
            if (value!=null && value.matches("[0-9]{1,10}")) text.append(key).append(": ").append(value).append('\n');
        }
        for (String key:new String[]{"x-hwid-active","x-hwid-not-supported","x-hwid-max-devices-reached","x-hwid-limit"}) {
            String value=conn.getHeaderField(key);
            if ("true".equalsIgnoreCase(value) || "false".equalsIgnoreCase(value))
                text.append(key).append(": ").append(Boolean.parseBoolean(value)).append('\n');
        }
        return text.toString().trim();
    }

    public static void record(long start,String method,String path,HttpsURLConnection conn,int status,Object body,Exception error) {
        record(start,method,path,conn,status,body,error,body instanceof String?(String)body:null);
    }

    public static void record(long start,String method,String path,HttpsURLConnection conn,int status,Object body,Exception error,String raw) {
        if (!enabled || start<since) return;
        try {
            long duration=Math.max(0,(SystemClock.elapsedRealtimeNanos()-start)/1000000);
            String fields=status>0?headers(conn):"";
            String problem=reason(status,error);
            String preview="Тело ответа отсутствует или скрыто";
            if ("subscription".equals(path) && body instanceof String) {
                SubscriptionPreview info=new SubscriptionPreview((String)body);
                preview=info.preview;
                if (problem.isEmpty()) problem=info.issue;
            } else if ("avatar".equals(path) && body instanceof Integer) {
                preview="Изображение · "+TrafficView.format((Integer)body);
            } else if (body instanceof JSONObject) {
                JSONObject json=(JSONObject)body;
                if (Boolean.FALSE.equals(json.opt("success")) && problem.isEmpty()) problem="API вернул success=false";
                preview=new ApiPreview().project(json,0).toString(2);
            }
            if (preview.length()>6144) preview=preview.substring(0,6144)+"\n…";
            String verb=method.matches("GET|POST|DELETE|PUT|PATCH")?method:"HTTP";
            Entry entry=new Entry(verb+" "+route(path),status,duration,fields,preview,problem);
            String full=null;
            if (capturing(start) && status>0) {
                StringBuilder h=new StringBuilder();
                if (conn!=null) try {
                    for (Map.Entry<String,List<String>> field:conn.getHeaderFields().entrySet()) {
                        for (String value:field.getValue()) {
                            if (field.getKey()!=null) h.append(field.getKey()).append(": ");
                            h.append(value).append('\n');
                        }
                    }
                } catch (RuntimeException ignored) {}
                if (raw==null && conn!=null && (status>=300 || error instanceof SubscriptionDevice.Refused || path.equals("/auth/app/sign-out"))) {
                    try (java.io.InputStream input=status>=400?conn.getErrorStream():conn.getInputStream()) {
                        if (input!=null) raw=new String(Avatar.read(input,4194304),java.nio.charset.StandardCharsets.UTF_8);
                    } catch (Exception ignored) {}
                }
                full=h.toString()+"\n"+(raw!=null?raw:status==204?"":"[Тело недоступно]");
            }
            synchronized (HttpLog.class) {
                if (!enabled || start<since) return;
                if (history.size()>=CAPACITY) originals.remove(history.removeLast());
                if (full!=null && capturing(start)) {
                    int length=full.length();
                    for (String value:originals.values()) length+=value.length();
                    while (length>8*1024*1024 && !originals.isEmpty())
                        length-=originals.remove(originals.keySet().iterator().next()).length();
                    originals.put(entry,full);
                }
                history.addFirst(entry);
                revision++;
            }
        } catch (Exception ignored) {
            // Diagnostics must not change the result of an HTTP exchange.
        }
    }

    private static final class ApiPreview {
        private int remaining=100;
        private static final String MASK="•••";

        // Limit both names and values. Unknown JSON keys can themselves contain secrets.
        JSONObject project(JSONObject input,int depth) throws JSONException {
            JSONObject result=new JSONObject();
            Iterator<String> keys=input.keys();
            while (keys.hasNext() && remaining>0) {
                remaining--;
                String key=keys.next();
                Object value=input.opt(key);
                switch (key) {
                    case "data": case "user": case "session": case "subscription": case "countries":
                    case "items": case "links": case "methods": case "error": case "errors":
                        result.put(key,nested(value,depth+1));
                        break;
                    case "success": case "active": case "autoRenew": case "emailVerified": case "twoFactorEnabled":
                    case "updateAvailable": case "required":
                        result.put(key,value instanceof Boolean?value:MASK);
                        break;
                    case "expiresIn": case "resendAfter": case "hwidDeviceLimit":
                        result.put(key,value instanceof Integer && (Integer)value>=0 && (Integer)value<=86400?value:MASK);
                        break;
                    case "code": case "status":
                        result.put(key,known(value));
                        break;
                    case "name": case "email": case "username": case "image": case "subscriptionUrl":
                    case "token": case "id": case "challenge": case "message": case "presetKey": case "expireAt":
                    case "trafficLimitBytes": case "usedTrafficBytes": case "balanceAfter":
                        result.put(key,input.isNull(key)?JSONObject.NULL:MASK);
                        break;
                    default: result.put("…",MASK);
                }
            }
            if (keys.hasNext()) result.put("…",MASK);
            return result;
        }

        private Object nested(Object value,int depth) throws JSONException {
            if (value==JSONObject.NULL) return JSONObject.NULL;
            if (depth>5 || remaining<=0) return "…";
            if (value instanceof JSONObject) return project((JSONObject)value,depth);
            if (value instanceof JSONArray) {
                JSONArray list=(JSONArray)value, out=new JSONArray();
                int count=Math.min(list.length(),6);
                for (int i=0;i<count && remaining>0;i++) {
                    remaining--;
                    out.put(nested(list.opt(i),depth+1));
                }
                if (count<list.length()) out.put("Всего элементов · "+list.length());
                return out;
            }
            return known(value);
        }

        private String known(Object value) {
            if (!(value instanceof String)) return MASK;
            String text=(String)value;
            switch (text) {
                case "authenticated": case "two_factor_required": case "backup_code": case "totp":
                case "ACTIVE": case "DISABLED": case "EXPIRED": case "LIMITED":
                case "INVALID_CODE": case "CHALLENGE_EXPIRED": case "TOO_MANY_ATTEMPTS":
                case "USER_NOT_FOUND": case "SESSION_EXPIRED": case "INVALID_CREDENTIALS":
                case "INVALID_EMAIL_OR_PASSWORD": case "UNAUTHORIZED": case "FORBIDDEN":
                case "NOT_FOUND": case "RATE_LIMITED": case "VALIDATION_ERROR":
                case "TOO_MANY_REQUESTS": case "INVALID_EMAIL": case "INVALID_PASSWORD":
                case "PASSWORD_TOO_SHORT": case "PASSWORD_TOO_LONG": return text;
                default: return text.matches("[A-Z]{2}")?text:MASK;
            }
        }
    }

    private static final class SubscriptionPreview {
        String preview="Содержимое подписки скрыто",issue="";
        SubscriptionPreview(String body) {
            if (body.length()>64*1024) {
                preview="Подписка больше 64 КиБ · разбор для журнала пропущен";
                return;
            }
            try {
                JSONArray rows=Subscription.parse(body);
                int flags=0,stubs=0;
                Set<String> transports=new LinkedHashSet<>();
                for (int i=0;i<rows.length();i++) {
                    JSONObject profile=rows.getJSONObject(i).getJSONObject("config");
                    if (!Subscription.leadingFlag(profile).isEmpty()) flags++;
                    if (MobileProfile.placeholder(profile)) stubs++;
                    JSONArray outs=profile.optJSONArray("outbounds");
                    JSONObject first=outs==null?null:outs.optJSONObject(0);
                    if (first==null) continue;
                    String protocol=first.optString("protocol");
                    JSONObject stream=first.optJSONObject("streamSettings");
                    String security=stream==null?"":stream.optString("security");
                    String network=stream==null?"":stream.optString("network","tcp");
                    transports.add((protocol.matches("vless|vmess|trojan")?protocol:"?")+" / "+
                            (network.matches("tcp|raw|ws|grpc|xhttp")?network:"?")+" / "+
                            (security.matches("tls|reality|none")?security:"?"));
                }
                if (rows.length()==0) issue="Нет профилей Xray";
                else if (rows.length()==stubs) issue="Получена заглушка";
                preview="Профили Xray · "+rows.length()+"\nС флагом · "+flags+"\nЗаглушки · "+stubs+
                        "\n"+String.join("\n",transports);
            } catch (Exception ignored) {issue="Формат подписки не распознан";}
        }
    }
}
