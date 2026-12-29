package app.waevue.demo.servers;

import app.waevue.demo.Engine;
import app.waevue.demo.storage.GeoFiles;
import app.waevue.demo.storage.Work;
import app.waevue.demo.tunnel.Tunnel;
import android.content.*;
import android.os.*;
import org.json.*;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;

/** The last measured ping of every server. */
public final class Pings {
    private Pings() {}

    // Last measured ping by server name, -1 when the server did not answer.
    public static final Map<String,Integer> times=new ConcurrentHashMap<>();

    static volatile boolean running;

    /** Measure every server in parallel. Works with and without a session: probes bypass the tunnel. */
    static void measureAll(Context context) {
        int state=Tunnel.state;
        if (running || ServerList.size()==0 || ServerList.preview || (state!=Tunnel.OFF && state!=Tunnel.WAITING
                && state!=Tunnel.RUNNING)) return;
        Context c=context.getApplicationContext();
        running=true;
        ServerList.notifyUi();
        new Thread(() -> {
            int mode=AutoSelect.pingMode(c.getSharedPreferences("settings",Context.MODE_PRIVATE));
            // Direct times are light; proxy probes start a core each, sequential mode one at a time.
            ExecutorService pool=Executors.newFixedThreadPool(mode==0?6:mode==1?3:1);
            try {
                JSONArray rows=ServerStore.rows(c);
                String geo=GeoFiles.directory(c);
                ServerAddress resolver=new ServerAddress();
                for (int i=0;i<rows.length();i++) {
                    JSONObject row=rows.getJSONObject(i);
                    String name=row.optString("name");
                    try { resolver.prepare(row.getJSONObject("config"),false); }
                    catch (Exception unresolved) {
                        times.put(name,-1);
                        continue;
                    }
                    pool.execute(() -> {
                        int ms=-1;
                        try { ms=AutoSelect.ping(row,geo,mode); }
                        catch (Exception | LinkageError ignored) {}
                        times.put(name,ms);
                        Work.main.post(ServerList::notifyUi);
                    });
                }
                pool.shutdown();
                pool.awaitTermination(90,TimeUnit.SECONDS);
            } catch (Exception | LinkageError ignored) {
            } finally {
                pool.shutdownNow();
                try { Engine.trim(); } catch (LinkageError ignored) {}
                Work.main.post(() -> {
                    running=false;
                    ServerList.notifyUi();
                });
            }
        },"ping").start();
    }
}
