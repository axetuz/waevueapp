package app.waevue.demo.servers;

import app.waevue.demo.BuildConfig;
import app.waevue.demo.dev.HttpLog;
import app.waevue.demo.network.Device;
import app.waevue.demo.network.Http;
import app.waevue.demo.network.RefreshFailure;
import android.content.*;
import android.os.*;
import org.json.*;
import javax.net.ssl.HttpsURLConnection;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;

/** Downloads the subscription. */
public final class SubscriptionDownload {
    private SubscriptionDownload() {}

    static String download(String source, String identifier) throws Exception {
        HttpsURLConnection conn = Http.request(source);
        if (identifier!=null) {
            conn.setRequestProperty("x-hwid",identifier);
            conn.setRequestProperty("x-device-os","Android");
            conn.setRequestProperty("x-ver-os",Device.ascii(android.os.Build.VERSION.RELEASE));
            conn.setRequestProperty("x-device-model",Device.model());
        }
        long started=BuildConfig.DEBUG ? SystemClock.elapsedRealtimeNanos() : 0;
        int code=0;
        String response=null;
        Exception failure=null;
        try {
            code=conn.getResponseCode();
            SubscriptionDevice.check(conn);
            if (code!=200) throw new RefreshFailure.Status(code);
            response=Http.readBody(conn,4*1024*1024);
            // A web page instead of profiles: a firewall in front of the subscription wants a browser
            // check and lets through only the clients it knows. The server must allow Waevue.
            String type=conn.getContentType()==null?"":conn.getContentType().toLowerCase(Locale.ROOT);
            String start=response.substring(0,Math.min(64,response.length())).trim().toLowerCase(Locale.ROOT);
            if (type.contains("text/html") || start.startsWith("<!doctype html") || start.startsWith("<html"))
                throw new RefreshFailure.Challenge();
            return response;
        } catch (Exception problem) {
            failure=problem;
            throw problem;
        } finally {
            if (BuildConfig.DEBUG) HttpLog.record(started,"GET","subscription",conn,code,response,failure);
            conn.disconnect();
        }
    }
}
