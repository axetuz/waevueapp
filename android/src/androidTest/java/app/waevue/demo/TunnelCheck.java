package app.waevue.demo;

import app.waevue.demo.account.*;
import app.waevue.demo.routing.*;
import app.waevue.demo.servers.*;
import app.waevue.demo.settings.XrayLog;
import app.waevue.demo.storage.*;
import app.waevue.demo.tunnel.Tunnel;
import android.app.Instrumentation;
import android.content.*;
import android.os.*;
import android.util.Base64;
import org.json.*;
import java.io.*;
import java.net.*;
import java.util.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** The whole way on a device: the service, a real tunnel to backend/cmd/tunneltest, the rules, a change of
 *  the server and the end of the session. Runs only with "-e tunnel" and without a signed-in account. */
final class TunnelCheck {
    private static final String[] NAMES={"Проверка A","Проверка B"}, CODES={"DE","NL"};
    private final Instrumentation test;
    private final Context app;
    private final SharedPreferences prefs;
    private final StringBuilder report=new StringBuilder();

    TunnelCheck(Instrumentation test) {
        this.test=test;
        app=test.getTargetContext();
        prefs=app.getSharedPreferences("settings",0);
    }

    private static void check(boolean ok,String what) { if (!ok) throw new AssertionError(what); }

    /** heavy: only the largest lists, which take the most time. */
    String run(String encoded,boolean heavy) throws Exception {
        if (Profiles.exists(app,Session.SLOT)) return "SKIPPED: sign out first, the test puts its own servers in place of yours";
        Map<String,?> saved=prefs.getAll();
        shell("appops set app.waevue.demo ACTIVATE_VPN allow");
        MainActivity[] activity=new MainActivity[1];
        try {
            prepare(new JSONArray(new String(Base64.decode(encoded,Base64.URL_SAFE),UTF_8)));
            activity[0]=(MainActivity)test.startActivitySync(new Intent(app,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            if (heavy) heavy();
            else {
                plain();
                rules();
                presets();
                switching();
                missing();
            }
        } catch (Throwable failure) {
            throw new AssertionError("After: "+report,failure);
        } finally {
            if (Tunnel.state!=Tunnel.OFF) try { stop(); } catch (Throwable ignored) {}
            if (activity[0]!=null) test.runOnMainSync(activity[0]::finish);
            Profiles.remove(app,Session.SLOT);
            Profiles.remove(app,ServerStore.ACCOUNT_CACHE);
            restore(saved);
            Account.name=null;
        }
        return report.toString();
    }

    private void prepare(JSONArray profiles) throws Exception {
        prefs.edit().clear().putBoolean("autoServer",false).putString("selectedServer",NAMES[0])
                .putInt(XrayLog.LEVEL,2).putBoolean(XrayLog.ACCESS,true).commit();
        JSONArray rows=new JSONArray(), countries=new JSONArray();
        for (int i=0;i<2;i++) {
            byte[] profile=profiles.getJSONObject(i).toString().getBytes(UTF_8);
            check(Engine.run(-1,GeoFiles.directory(app),profile),"Test profile refused");
            rows.put(new JSONObject().put("name",NAMES[i]).put("code",CODES[i]).put("config",profiles.getJSONObject(i).put("remarks",Countries.flag(CODES[i])+" "+NAMES[i])));
            countries.put(new JSONObject().put("code",CODES[i]));
        }
        new Session("test",new JSONObject().put("id","tunnel-check")).store(app,Session.SLOT);
        Profiles.write(app,ServerStore.ACCOUNT_CACHE,new JSONObject().put("source","test").put("rows",rows).toString().getBytes(UTF_8));
        ServerStore.accountCountries=countries;
        ServerRefresh.lastFetch=SystemClock.elapsedRealtime();
        Account.name="test";
        ServerList.entries=ServerList.labels(rows);
        ServerList.preview=false;
    }

    /** Everything goes through the server. */
    private void plain() throws Exception {
        set(0);
        long ms=start();
        way("www.google.com","proxy");
        way("ya.ru","proxy");
        check(Tunnel.traffic(0)>1000 && Tunnel.traffic(1)>500,"Traffic is not counted");
        for (int i=0;i<60 && Tunnel.exitIp==null;i++) SystemClock.sleep(200);
        check(Tunnel.ping>0 && Tunnel.exitIp!=null,"No answer about the exit");
        stop();
        note("connect "+ms+" ms");
    }

    private void rules() throws Exception {
        set(0,"block","geosite:youtube","direct","geosite:category-ru\nregexp:^www\\.wiki[a-z]{5}\\.org$","vpn","full:www.google.com\nkeyword:exampl");
        start();
        way("www.youtube.com",null);
        way("ya.ru","waevue-local-direct");
        way("www.wikipedia.org","waevue-local-direct");
        way("www.google.com","proxy");
        way("example.org","proxy");
        stop();
        // By address: the countries of public DNS servers.
        set(0,"direct","geoip:us","block","geoip:!us");
        start();
        socket("8.8.8.8","waevue-local-direct");
        socket("77.88.8.8",null);
        stop();
        note("rules");
    }

    private void presets() throws Exception {
        set(2);
        prefs.edit().putBoolean("ads",true).commit();
        start();
        way("ya.ru","waevue-local-direct");
        way("www.google.com","proxy");
        way("ad.doubleclick.net",null);
        socket("77.88.8.8","waevue-local-direct");
        stop();
        prefs.edit().putBoolean("ads",false).commit();
        note("presets");
    }

    /** The tunnel stays, the core changes. */
    private void switching() throws Exception {
        set(0);
        start();
        check(NAMES[0].equals(Tunnel.current),"First server");
        prefs.edit().putString("selectedServer",NAMES[1]).commit();
        long begin=SystemClock.elapsedRealtime();
        test.runOnMainSync(() -> check(TunnelService.reconnect(),"Nothing to switch"));
        await(() -> !Tunnel.switching && Tunnel.state==Tunnel.RUNNING,20000,"Switch");
        long ms=SystemClock.elapsedRealtime()-begin;
        check(NAMES[1].equals(Tunnel.current) && "NL".equals(Tunnel.currentCode),"Second server");
        way("www.google.com","proxy");
        stop();
        prefs.edit().putString("selectedServer",NAMES[0]).commit();
        note("switch "+ms+" ms");
    }

    /** A list that is not in the geo files: no internet past the tunnel, and the log says why. */
    private void missing() throws Exception {
        set(0,"direct","geosite:nosuchlist");
        launch();
        await(() -> Tunnel.state==Tunnel.BLOCKED,20000,"Unknown list");
        check(log().contains("в геобазах нет категории из правила geosite:nosuchlist"),"Reason in the log");
        stop();
        note("unknown list");
    }

    private void heavy() throws Exception {
        String[] lines=Engine.text(Engine.geoIndex(GeoFiles.directory(app))).split("\n");
        List<String[]> sites=new ArrayList<>(), countries=new ArrayList<>();
        for (String line:lines) { String[] part=line.split("\t"); (part[0].equals("ip")?countries:sites).add(part); }
        // The largest first: the worst case for the memory.
        for (List<String[]> list:Arrays.asList(sites,countries)) list.sort(Comparator.comparingInt(part -> -Integer.parseInt(part[2])));
        for (int count:new int[]{10,50,170}) {
            StringBuilder[] group={new StringBuilder(),new StringBuilder(),new StringBuilder()};
            int entries=0;
            for (int i=0;i<count;i++) for (String[] part:Arrays.asList(sites.get(i),countries.get(i))) {
                if (part[0].equals("ip") && part[1].equals("us")) continue;
                group[i%3].append("geo").append(part[0]).append(':').append(part[1]).append('\n');
                entries+=Integer.parseInt(part[2]);
            }
            // Its own answer stands before the lists in the first group.
            group[0].append("keyword:doubleclick\n");
            set(2,"block",group[0].toString(),"vpn",group[1].toString(),"direct",group[2].toString());
            long before=memory();
            long ms=start(), live=memory();
            way("ad.doubleclick.net",null);
            long begin=SystemClock.elapsedRealtime();
            test.runOnMainSync(() -> check(TunnelService.reconnect(),"Nothing to switch"));
            await(() -> !Tunnel.switching && Tunnel.state==Tunnel.RUNNING,60000,"Heavy switch");
            long change=SystemClock.elapsedRealtime()-begin;
            stop();
            note(count*2+" lists, "+entries+" entries: connect "+ms+" ms, switch "+change+" ms, memory "+before+" → "+live+" MB, after "+memory()+" MB");
        }
        set(0);
        long ms=start();
        way("www.google.com","proxy");
        stop();
        note("after heavy: connect "+ms+" ms");
    }

    // --- tools

    private void set(int preset,String... groups) {
        SharedPreferences.Editor edit=prefs.edit().putInt("routePreset",preset);
        for (String key:new String[]{"block","vpn","direct"}) edit.remove("routes."+key);
        for (int i=0;i<groups.length;i+=2) edit.putString("routes."+groups[i],groups[i+1]);
        edit.commit();
    }

    private void launch() { app.startForegroundService(new Intent(app,TunnelService.class)); }

    private long start() throws Exception {
        long begin=SystemClock.elapsedRealtime();
        launch();
        await(() -> Tunnel.state==Tunnel.RUNNING,60000,"Connection");
        return SystemClock.elapsedRealtime()-begin;
    }

    private void stop() throws Exception {
        app.startService(new Intent(app,TunnelService.class).setAction(TunnelService.STOP));
        await(() -> Tunnel.state==Tunnel.OFF,20000,"Disconnection");
    }

    private interface Condition { boolean met(); }

    private void await(Condition done,long limit,String what) throws Exception {
        long end=SystemClock.elapsedRealtime()+limit;
        while (!done.met()) {
            check(SystemClock.elapsedRealtime()<end,what+": state "+Tunnel.state+", "+Tunnel.error+"\n"+log());
            SystemClock.sleep(20);
        }
    }

    private String log() {
        String text=Engine.text(Engine.logs(0));
        return text==null?"":text;
    }

    /** Opens the site and finds in the log which way it went. tag null: blocked. */
    private void way(String host,String tag) throws Exception {
        boolean open=false;
        // The log has addresses only: the name is seen by the rules inside the TLS hello.
        List<String> addresses=new ArrayList<>();
        for (InetAddress ip:InetAddress.getAllByName(host)) addresses.add(ip.getHostAddress()+":443");
        Engine.clearLogs();
        for (int attempt=0;!open && attempt<2;attempt++) {
            HttpURLConnection connection=(HttpURLConnection)new URL("https://"+host+"/").openConnection();
            connection.setConnectTimeout(10000);
            connection.setReadTimeout(10000);
            connection.setInstanceFollowRedirects(false);
            // A kept connection would belong to a core that is no longer there.
            connection.setRequestProperty("Connection","close");
            // Android resets the sockets that are open at the moment when the VPN takes the network.
            try { open=connection.getResponseCode()>0; }
            catch (IOException closed) { if (tag!=null && attempt>0) throw new AssertionError(host+": "+closed+"\n"+log()); }
            finally { connection.disconnect(); }
        }
        check(open==(tag!=null),host+(open?" is not blocked":" is blocked"));
        found(host,addresses,tag);
    }

    /** The same by address. */
    private void socket(String ip,String tag) throws Exception {
        Engine.clearLogs();
        try (Socket socket=new Socket()) {
            socket.connect(new InetSocketAddress(ip,853),10000);
            // The tunnel answers for the server: only data shows whether it is there.
            socket.setSoTimeout(1500);
            try { socket.getInputStream().read(); } catch (IOException silent) { /* It waits for a TLS hello. */ }
        } catch (IOException refused) { if (tag!=null) throw refused; }
        found(ip,Collections.singletonList(ip+":853"),tag);
    }

    private void found(String target,List<String> addresses,String tag) {
        String way=(tag==null?"waevue-local-block":tag)+"]";
        for (int i=0;i<20;i++) {
            for (String line:log().split("\n")) for (String address:addresses)
                if (line.contains("accepted") && line.contains(address) && line.contains(way)) return;
            SystemClock.sleep(50);
        }
        throw new AssertionError(target+" "+addresses+" should take "+way+"\n"+log());
    }

    private static long memory() {
        Debug.MemoryInfo info=new Debug.MemoryInfo();
        Debug.getMemoryInfo(info);
        return info.getTotalPss()/1024;
    }

    private void note(String text) { report.append(report.length()==0?"":"; ").append(text); }

    private void shell(String command) throws IOException {
        try (InputStream out=new ParcelFileDescriptor.AutoCloseInputStream(test.getUiAutomation().executeShellCommand(command))) {
            while (out.read()>=0) { /* Until it ends. */ }
        }
    }

    @SuppressWarnings("unchecked")
    private void restore(Map<String,?> saved) {
        SharedPreferences.Editor edit=prefs.edit().clear();
        for (Map.Entry<String,?> item:saved.entrySet()) {
            Object value=item.getValue();
            if (value instanceof Boolean) edit.putBoolean(item.getKey(),(Boolean)value);
            else if (value instanceof Integer) edit.putInt(item.getKey(),(Integer)value);
            else if (value instanceof Long) edit.putLong(item.getKey(),(Long)value);
            else if (value instanceof Float) edit.putFloat(item.getKey(),(Float)value);
            else if (value instanceof Set) edit.putStringSet(item.getKey(),(Set<String>)value);
            else edit.putString(item.getKey(),(String)value);
        }
        edit.commit();
    }
}
