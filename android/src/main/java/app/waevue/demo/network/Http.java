package app.waevue.demo.network;

import android.content.*;
import android.os.*;
import org.json.*;
import javax.net.ssl.HttpsURLConnection;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;

/** Plain HTTPS requests with the headers of the app. */
public final class Http {
    private Http() {}

    public static HttpsURLConnection request(String source) throws Exception {
        URL url = new URL(source);
        if (!"https".equals(url.getProtocol()) || url.getUserInfo()!=null || url.getHost().isEmpty())
            throw new IOException();
        HttpsURLConnection conn = (HttpsURLConnection)url.openConnection();
        conn.setConnectTimeout(8000);
        conn.setReadTimeout(12000);
        conn.setInstanceFollowRedirects(false);
        conn.setUseCaches(false);
        conn.setRequestProperty("User-Agent", Device.userAgent());
        conn.setRequestProperty("Accept","application/json");
        return conn;
    }

    public static String readBody(HttpsURLConnection conn, int limit) throws IOException {
        try (InputStream input=conn.getInputStream(); ByteArrayOutputStream data=new ByteArrayOutputStream()) {
                byte[] buf = new byte[16384];
                int n;
                while ((n=input.read(buf))!=-1) {
                    if (data.size()+n > limit) throw new IOException();
                    data.write(buf,0,n);
                }
                return data.toString("UTF-8");
        }
    }
}
