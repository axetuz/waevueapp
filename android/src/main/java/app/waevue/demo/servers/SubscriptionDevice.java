package app.waevue.demo.servers;

import app.waevue.demo.BuildConfig;
import android.content.Context;
import android.provider.Settings;
import java.io.*;
import java.net.URL;
import java.security.MessageDigest;
import java.util.*;
import javax.net.ssl.HttpsURLConnection;
import static java.nio.charset.StandardCharsets.UTF_8;

public final class SubscriptionDevice {
    public static final String KEY="subscriptionDevice";
    public final String host;
    private final String scope;

    public SubscriptionDevice(String source,String account) throws Exception {
        URL url=new URL(source);
        host=url.getHost().toLowerCase(Locale.ROOT);
        scope=digest(BuildConfig.API_URL+"\n"+account+"\n"+host+":"+url.getPort());
    }

    private static String digest(String value) throws Exception {
        byte[] bytes=MessageDigest.getInstance("SHA-256").digest(value.getBytes(UTF_8));
        StringBuilder result=new StringBuilder();
        for (byte b:bytes) result.append(String.format(Locale.ROOT,"%02x",b&255));
        return result.toString();
    }

    private static final String OFF="off:";

    /** The subscription needs the device id, so it is always sent without asking. Only a debug
     *  build can turn it off for one subscription, to test how the provider answers without it. */
    public boolean allowed(Context c) {
        return !(OFF+scope).equals(c.getSharedPreferences("settings",0).getString(KEY,""));
    }

    public void permit(Context c,boolean allow) {
        if (!allow && !BuildConfig.DEBUG) return;
        android.content.SharedPreferences.Editor edit=c.getSharedPreferences("settings",0).edit();
        (allow?edit.remove(KEY):edit.putString(KEY,OFF+scope)).apply();
    }

    public String header(Context c) throws Exception {
        if (!allowed(c)) return null;
        String id=Settings.Secure.getString(c.getContentResolver(),Settings.Secure.ANDROID_ID);
        if (id==null || id.isEmpty()) throw new IOException();
        return digest("waevue-v1\n"+scope+"\n"+id);
    }

    public static final class Refused extends IOException {
        public final boolean missing;
        Refused(boolean missing) {this.missing=missing;}
    }

    public static void check(HttpsURLConnection conn) throws Refused {
        check(Boolean.parseBoolean(conn.getHeaderField("x-hwid-not-supported")),
                Boolean.parseBoolean(conn.getHeaderField("x-hwid-max-devices-reached")),
                Boolean.parseBoolean(conn.getHeaderField("x-hwid-limit")));
    }

    public static void check(boolean missing,boolean full,boolean legacy) throws Refused {
        if (missing || full || legacy) throw new Refused(missing);
    }
}
