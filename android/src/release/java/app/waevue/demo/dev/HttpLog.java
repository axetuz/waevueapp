package app.waevue.demo.dev;

import javax.net.ssl.HttpsURLConnection;

// The call sites are compiled out of release builds.
public final class HttpLog {
    public static void capture(boolean on) {}
    public static boolean capturing(long start) {return false;}
    public static void record(long start,String method,String path,HttpsURLConnection conn,
                       int status,Object body,Exception failure,String raw) {}
    public static void record(long start,String method,String path,HttpsURLConnection conn,
                       int status,Object body,Exception failure) {}
}
