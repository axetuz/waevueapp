package app.waevue.demo;

import app.waevue.demo.account.Account;
import app.waevue.demo.account.Avatar;
import app.waevue.demo.account.Dashboard;
import app.waevue.demo.account.Session;
import app.waevue.demo.account.SignInChallenge;
import app.waevue.demo.account.SubscriptionPlan;
import app.waevue.demo.account.SubscriptionUsage;
import app.waevue.demo.dev.HttpLog;
import app.waevue.demo.dev.HttpScreen;
import app.waevue.demo.home.HomeScreen;
import app.waevue.demo.network.Device;
import app.waevue.demo.network.ApiFailure;
import app.waevue.demo.network.ApiTransport;
import app.waevue.demo.network.Http;
import app.waevue.demo.network.NetCheck;
import app.waevue.demo.network.WaevueApi;
import app.waevue.demo.routing.Routes;
import app.waevue.demo.routing.Rules;
import app.waevue.demo.servers.AutoSelect;
import app.waevue.demo.servers.MobileProfile;
import app.waevue.demo.servers.ServerList;
import app.waevue.demo.servers.ServerStore;
import app.waevue.demo.servers.Subscription;
import app.waevue.demo.servers.SubscriptionDevice;
import app.waevue.demo.settings.DnsSettings;
import app.waevue.demo.settings.SettingsScreen;
import app.waevue.demo.storage.GeoFiles;
import app.waevue.demo.storage.Profiles;
import app.waevue.demo.tunnel.Ipv6;
import app.waevue.demo.tunnel.Tunnel;
import app.waevue.demo.ui.Submenu;
import app.waevue.demo.ui.Ui;
import android.app.*;
import android.os.*;
import android.system.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import org.json.*;

// Test Xray against a packet socket pair, never routing the emulator's real traffic.
public final class EngineTest extends Instrumentation {
    private String tunnel;
    private boolean heavy;

    /** -e tunnel …: a real tunnel to backend/cmd/tunneltest instead of the other checks; with
     *  -e heavy true only the largest lists. */
    @Override public void onCreate(Bundle args) {
        tunnel=args==null?null:args.getString("tunnel");
        heavy=args!=null && "true".equals(args.getString("heavy"));
        start();
    }

    @Override public void onStart() {
        Bundle report = new Bundle();
        try {
            if (tunnel!=null) {
                report.putString("result",new TunnelCheck(this).run(tunnel,heavy));
                finish(Activity.RESULT_OK,report);
                return;
            }
            app.waevue.demo.updates.UpdateTest.run(getTargetContext());
            testAuth();
            testAccount();
            testDevice();
            testTwoFactor();
            testSignUp();
            String dir = GeoFiles.directory(getTargetContext());
            ByteArrayOutputStream data = new ByteArrayOutputStream();
            try (InputStream input = getContext().getAssets().open("example.json")) {
                byte[] buffer = new byte[4096];
                int n;
                while ((n = input.read(buffer)) != -1) data.write(buffer, 0, n);
            }
            byte[] raw = data.toByteArray();
            testHttpLog(new String(raw,StandardCharsets.UTF_8));
            testRouting(dir,raw);
            android.content.SharedPreferences rules=getTargetContext().getSharedPreferences("routing-check",0);
            try { report.putString("routing",app.waevue.demo.routing.RoutingCheck.run(dir,raw,rules)); }
            finally { getTargetContext().deleteSharedPreferences("routing-check"); }
            testCoreExtras(dir,raw);
            testSubscription(new String(raw, StandardCharsets.UTF_8));
            if (!Engine.run(-1, dir, raw)) throw new AssertionError("Profile rejected");
            byte[] bad = data.toString("UTF-8").replace("vless", "freedom").getBytes(StandardCharsets.UTF_8);
            if (Engine.run(-1, dir, bad)) throw new AssertionError("Unsafe profile");
            try {
                if (!Profiles.save(getTargetContext(), 99, raw)) throw new AssertionError("Profile storage");
                for (int i = 0; i < 3; i++) testPacket();
            } finally { Profiles.remove(getTargetContext(), 99); }
            testScreens();
            report.putString("result", "PASS: full responses, HTTP log, masking, pause, screens, DNS, navigation, connected, HWID, profile, avatar, auto, routing, fallback URL, flags, sign-in, sign-up, app TOTP/backup, ordered countries, cancel/retry, restore, logout, expired session, subscription, Android Keystore, GeoIP/GeoSite, socketpair ICMP x3");
            finish(Activity.RESULT_OK, report);
        } catch (Throwable failure) {
            report.putString("result", android.util.Log.getStackTraceString(failure));
            finish(Activity.RESULT_CANCELED, report);
        }
    }

    private void testHttpLog(String config) throws Exception {
        HttpLog.clear();
        long stale=SystemClock.elapsedRealtimeNanos();
        HttpLog.clear();
        HttpLog.record(stale-1,"GET","/app/me",null,200,null,null);
        if (HttpLog.latest()!=null) throw new AssertionError("In-flight after clear");
        HttpLog.enable(false);
        HttpLog.record(SystemClock.elapsedRealtimeNanos(),"GET","/app/me",null,200,null,null);
        if (HttpLog.latest()!=null) throw new AssertionError("Paused log");
        HttpLog.enable(true);
        long now=SystemClock.elapsedRealtimeNanos();
        for (int i=0;i<60;i++) HttpLog.record(now,"GET","/app/me",null,200,null,null);
        if (HttpLog.snapshot().size()!=50) throw new AssertionError("HTTP log size");
        HttpLog.clear();
        now=SystemClock.elapsedRealtimeNanos();
        javax.net.ssl.HttpsURLConnection headers=new javax.net.ssl.HttpsURLConnection(new java.net.URL("https://example.invalid/SECRET")) {
            public void disconnect() {}
            public void connect() {throw new AssertionError("Unexpected network access");}
            public boolean usingProxy() {return false;}
            public String getCipherSuite() {return null;}
            public java.security.cert.Certificate[] getLocalCertificates() {return null;}
            public java.security.cert.Certificate[] getServerCertificates() {return null;}
            public java.util.Map<String,java.util.List<String>> getHeaderFields() {
                return java.util.Collections.singletonMap("X-Test",java.util.Collections.singletonList("SECRET"));
            }
            public String getContentType() {return "application/json; charset=SECRET";}
            public String getHeaderField(String key) {
                if ("Retry-After".equals(key)) return "60";
                if ("x-hwid-active".equals(key)) return "true";
                return "SECRET";
            }
        };
        JSONObject response=new JSONObject("{success:true,data:{status:'two_factor_required',token:'SECRET',challenge:'SECRET',"
                +"user:{username:'SECRET',email:'SECRET',id:'SECRET'},methods:['totp','backup_code'],"
                +"subscription:{subscriptionUrl:'SECRET'},SECRET:{code:'SECRET'}}}");
        HttpLog.record(now,"POST","/auth/app/sign-in?key=SECRET",headers,200,response,null);
        HttpLog.Entry item=HttpLog.latest();
        if (item.failed() || !item.preview.contains("two_factor_required") || !item.preview.contains("totp")
                || !item.headers.contains("Retry-After: 60") || !item.headers.contains("x-hwid-active: true"))
            throw new AssertionError("Response metadata");
        HttpLog.record(now,"GET","/subscriptions/SECRET",null,401,
                new JSONObject("{success:false,code:'INVALID_CODE',message:'SECRET'}"),new IOException("SECRET"));
        if (!HttpLog.latest().failed() || !HttpLog.latest().preview.contains("INVALID_CODE"))
            throw new AssertionError("HTTP error details");
        HttpLog.record(now,"GET","avatar",null,0,null,new java.net.SocketTimeoutException("SECRET"));
        if (!HttpLog.latest().failed() || HttpLog.latest().problem.isEmpty()) throw new AssertionError("Timeout");
        JSONObject stub=new JSONObject(config).put("remarks","SECRET");
        JSONObject out=stub.getJSONArray("outbounds").getJSONObject(0);
        out.getJSONObject("streamSettings").put("security","none");
        out.getJSONObject("settings").getJSONArray("vnext").getJSONObject(0).put("address","127.0.0.1");
        HttpLog.record(now,"GET","subscription",headers,200,stub.toString(),null);
        if (!HttpLog.latest().failed() || !HttpLog.latest().preview.contains("Заглушки · 1"))
            throw new AssertionError("HTTP 200 placeholder");
        if (HttpLog.original(HttpLog.latest())!=null) throw new AssertionError("Raw capture default");
        HttpLog.capture(true);
        long started=SystemClock.elapsedRealtimeNanos();
        String full=stub.toString()+"\n"+new String(new char[9000]).replace('\0',' ');
        HttpLog.record(started,"GET","subscription",headers,200,full,null);
        HttpLog.Entry original=HttpLog.latest();
        if (!HttpLog.original(original).equals("X-Test: SECRET\n\n"+full)) throw new AssertionError("Full response");
        HttpLog.capture(false);
        if (HttpLog.original(original)!=null) throw new AssertionError("Original retained after stop");
        for (HttpLog.Entry row:HttpLog.snapshot()) {
            String saved=row.request+row.problem+row.headers+row.preview;
            if (saved.contains("SECRET") || saved.contains("127.0.0.1") || saved.contains("11111111-2222"))
                throw new AssertionError("Unredacted HTTP log");
        }
    }

    private void testScreens() throws Exception {
        if (DnsSettings.custom("9.9.9.9","2606:4700:4700::1111").length!=2
                || !"example.org".equals(Rules.clean("https://Example.org/path?a=b")))
            throw new AssertionError("DNS or URL");
        for (String invalid:new String[]{"","bad","8.8.8.8:53","127.0.0.1","::","224.0.0.1"}) {
            try { DnsSettings.custom(invalid,""); throw new AssertionError("DNS accepted"); }
            catch (IllegalArgumentException expected) {}
        }
        Dashboard mock=new Dashboard(new JSONObject("{user:{id:'fixture',username:'demo',balance:1324},subscription:{presetKey:'Стандартная'}}"));
        if (!"@demo".equals(mock.nickname) || !"1324 ₽".equals(mock.balance)
                || !"21 день".equals(Dashboard.remaining("2026-01-22T00:00:00Z",java.time.Instant.parse("2026-01-01T00:00:00Z"))))
            throw new AssertionError("Profile data");
        ServerList.loading=true; // No session restoration or network requests during UI tests.
        MainActivity activity=(MainActivity)startActivitySync(new android.content.Intent(getTargetContext(),MainActivity.class)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK|android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK));
        try {
            runOnMainSync(() -> {ServerList.loading=false;activity.show(2);activity.renderSettings();});
            capture(activity,"guest");
            runOnMainSync(() -> {
                activity.account.act();
                if (activity.pages.current()==null) throw new AssertionError("Login page");
                Account.name="demo";
                Account.dashboard=mock;
                ServerList.listener.run();
                if (activity.pages.current()!=null) throw new AssertionError("Login not closed");
            });
            capture(activity,"member");
            runOnMainSync(() -> new HttpScreen(activity).show());
            waitForIdleSync();
            runOnMainSync(() -> {
                if (!(activity.pages.current() instanceof HttpScreen) || !activity.pages.current().secure)
                    throw new AssertionError("HTTP screen");
                HttpLog.capture(true);
                String sample=new String(new char[9000]).replace('\0','x')+"END";
                HttpLog.record(SystemClock.elapsedRealtimeNanos(),"GET","/app/me",null,200,null,null,sample);
                ((HttpScreen)activity.pages.current()).original(HttpLog.latest());
                Submenu raw=activity.pages.current();
                android.view.ViewGroup nav=(android.view.ViewGroup)raw.body.getChildAt(2);
                nav.getChildAt(1).performClick();
                android.widget.TextView last=(android.widget.TextView)raw.body.getChildAt(3);
                if (!raw.secure || !last.getText().toString().endsWith("END")) throw new AssertionError("Raw pagination");
                activity.pages.pop();
                if (last.length()!=0) throw new AssertionError("Body retained by view");
                activity.pages.pop();
                HttpLog.clear();
            });
            HomeScreen[] home=new HomeScreen[1];
            runOnMainSync(() -> {
                activity.openSettings();
                new DnsSettings(activity).show();
                activity.pages.pop();
                if (!(activity.pages.current() instanceof SettingsScreen)) throw new AssertionError("Back stack");
                activity.pages.pop();
                home[0]=new HomeScreen(activity);
                activity.setContentView(home[0].create());
                home[0].updateConnection(Tunnel.STARTING,false);
                SubscriptionUsage.usedBytes=60L<<30;
                SubscriptionUsage.limitBytes=200L<<30;
                home[0].traffic.update(12345678,1234567);
            });
            waitForIdleSync();
            runOnMainSync(() -> home[0].updateConnection(Tunnel.RUNNING,true));
            capture(activity,"connected");
        } finally {
            runOnMainSync(() -> {Account.name=null;Account.dashboard=null;SubscriptionUsage.usedBytes=SubscriptionUsage.limitBytes=-1;activity.finish();});
        }
    }

    private void capture(MainActivity activity,String name) throws Exception {
        SystemClock.sleep(580);
        waitForIdleSync();
        android.graphics.Bitmap image=android.graphics.Bitmap.createBitmap(360,800,android.graphics.Bitmap.Config.ARGB_8888);
        runOnMainSync(() -> {
            android.view.View root=activity.findViewById(android.R.id.content);
            android.graphics.Canvas canvas=new android.graphics.Canvas(image);
            canvas.drawColor(Ui.DARK);
            canvas.scale(360f/root.getWidth(),800f/root.getHeight());
            root.draw(canvas);
        });
        if (name.equals("connected")) {
            int green=0;
            for (int x=0;x<360;x++) for (int y=0;y<800;y++) if (image.getPixel(x,y)==0xffadf2bf) green++;
            if (green<2000) throw new AssertionError("Connection indicator");
        }
        try (FileOutputStream stream=new FileOutputStream(new File(getTargetContext().getCacheDir(),name+".png"))) {
            image.compress(android.graphics.Bitmap.CompressFormat.PNG,100,stream);
        }
        image.recycle();
    }

    private static JSONObject ok(Object data) throws Exception {
        return new JSONObject().put("success",true).put("data",data);
    }

    private void testDevice() throws Exception {
        SubscriptionDevice device=new SubscriptionDevice("https://example.invalid/s","test");
        String id=device.header(getTargetContext());
        if (id==null || !id.matches("[0-9a-f]{64}") || !id.equals(device.header(getTargetContext()))
                || id.equals(new SubscriptionDevice("https://example.invalid/s","other").header(getTargetContext())))
            throw new AssertionError("Device identifier");
        device.permit(getTargetContext(),false);
        try { if (device.header(getTargetContext())!=null) throw new AssertionError("Identifier while off"); }
        finally { device.permit(getTargetContext(),true); }
        SubscriptionDevice.check(false,false,false);
        for (boolean missing:new boolean[]{true,false}) {
            try {
                SubscriptionDevice.check(missing,false,true);
                throw new AssertionError("Placeholder accepted");
            } catch (SubscriptionDevice.Refused expected) {
                if (missing!=expected.missing) throw new AssertionError("HWID status");
            }
        }
    }

    private void testRouting(String dir,byte[] raw) throws Exception {
        JSONObject routes=Rules.parse("Example.org,пример.рф\n192.0.2.0/24\n2001:db8::1");
        if (routes.getJSONArray("ips").length()!=2 || !routes.getJSONArray("domains").getString(1).endsWith("xn--p1ai"))
            throw new AssertionError("Rule parsing");
        for (String invalid:new String[]{"https://example.org","192.0.2.2/33","::/129","ext:file","999.1.1.1","geosite:"}) {
            try { Rules.parse(invalid); throw new AssertionError("Invalid rule "+invalid); }
            catch (IllegalArgumentException expected) {}
        }
        for (int i=0;i<Routes.PRESETS.length;i++) {
            byte[] local=new JSONObject().put("preset",i).put("direct",routes).toString().getBytes(StandardCharsets.UTF_8);
            if (!Engine.launch(-1,dir,raw,1400,true,local)) throw new AssertionError("Rejected preset "+i);
        }
        JSONArray rows=new JSONArray();
        for (String method:new String[]{"vless","vless","trojan","vmess"}) {
            JSONObject conf=new JSONObject(new String(raw,StandardCharsets.UTF_8));
            conf.getJSONArray("outbounds").getJSONObject(0).put("protocol",method);
            rows.put(new JSONObject().put("config",conf));
        }
        StringBuilder order=new StringBuilder();
        int result=AutoSelect.choose(rows,0,index -> {order.append(index); return new long[]{80,15,-1,30}[index];});
        if (!"0231".equals(order.toString()) || result!=1 || AutoSelect.choose(rows,2,index -> -1)!=-1)
            throw new AssertionError("Automatic selection");
    }

    // Log ring, probe and session info through JNI, plus the subscription's own direct rules.
    private void testCoreExtras(String dir,byte[] raw) throws Exception {
        Engine.clearLogs();
        Engine.logLevel(2,false);
        Engine.note(2,"проверка журнала");
        String logs=Engine.text(Engine.logs(0));
        if (logs==null || !logs.contains("проверка журнала")) throw new AssertionError("Xray log: "+logs);
        Engine.logLevel(0,false);
        if (Engine.info(true)!=null) throw new AssertionError("Info without a session");
        if (Engine.ipv6()!=-1) throw new AssertionError("IPv6 check without a session");
        if (Engine.directPing("127.0.0.1",443,false)!=-1 || Engine.directPing("10.0.0.1",443,true)!=-1)
            throw new AssertionError("Direct ping of a local address");
        String local=Engine.text(Engine.check("192.168.1.1",443,true,""));
        if (!"-1\ninvalid".equals(local)) throw new AssertionError("Check of a local address: "+local);
        if (NetCheck.valid(new JSONObject("{\"id\":\"a\",\"kind\":\"tls\",\"host\":\"Example.COM\",\"port\":443}"))==null
                || NetCheck.valid(new JSONObject("{\"id\":\"a\",\"kind\":\"http\",\"host\":\"example.com\",\"port\":443}"))!=null
                || NetCheck.valid(new JSONObject("{\"id\":\"a\",\"kind\":\"tcp\",\"host\":\"example.com\",\"port\":25}"))!=null
                || NetCheck.valid(new JSONObject("{\"id\":\"a b\",\"kind\":\"tcp\",\"host\":\"example.com\",\"port\":80}"))!=null
                || NetCheck.valid(new JSONObject("{\"id\":\"a\",\"kind\":\"tcp\",\"host\":\"printer.local\",\"port\":80}"))!=null
                || !"example.com".equals(NetCheck.valid(new JSONObject("{\"id\":\"a\",\"host\":\"Example.COM\"}")).optString("sni")))
            throw new AssertionError("Network check targets");
        android.content.SharedPreferences check=getTargetContext().getSharedPreferences("netcheck-test",0);
        check.edit().clear().putBoolean(NetCheck.ENABLED,true).commit();
        if (NetCheck.enabled(check)) throw new AssertionError("Network check without the agreement");
        NetCheck.accept(check);
        if (!NetCheck.enabled(check)) throw new AssertionError("Network check agreement");
        NetCheck.disable(check);
        if (NetCheck.enabled(check) || AutoSelect.pingMode(check)!=1) throw new AssertionError("Defaults");
        check.edit().clear().commit();
        JSONObject hy=new JSONObject("{\"config\":{\"outbounds\":[{\"protocol\":\"hysteria\",\"settings\":{\"version\":2,\"address\":\"192.168.0.2\",\"port\":443}}]}}");
        if (AutoSelect.direct(hy)!=-1) throw new AssertionError("Direct ping of a local server");
        android.content.SharedPreferences v6=getTargetContext().getSharedPreferences("ipv6-test",0);
        v6.edit().clear().commit();
        Ipv6.network(getTargetContext());
        v6.edit().putInt(Ipv6.MODE,1).commit();
        if (Ipv6.broken(v6,"A") || !Ipv6.enabled(getTargetContext(),v6,"A"))
            throw new AssertionError("IPv6 forced on");
        Ipv6.markBroken(v6,"A");
        v6.edit().putInt(Ipv6.MODE,0).commit();
        if (!Ipv6.broken(v6,"A") || Ipv6.broken(v6,"B") || Ipv6.enabled(getTargetContext(),v6,"A"))
            throw new AssertionError("IPv6 exit memory");
        v6.edit().putInt(Ipv6.MODE,2).commit();
        if (Ipv6.enabled(getTargetContext(),v6,"B")) throw new AssertionError("IPv6 forced off");
        v6.edit().clear().commit();
        long started=SystemClock.elapsedRealtime();
        if (Engine.probe(dir,raw)>0 || SystemClock.elapsedRealtime()-started>6000) throw new AssertionError("Probe of a test address");
        JSONObject conf=new JSONObject(new String(raw,StandardCharsets.UTF_8)).put("remarks","🇩🇪 Germany Berlin | VLESS Reality 1Gbps");
        conf.getJSONArray("outbounds").put(new JSONObject().put("protocol","freedom").put("tag","direct"));
        conf.getJSONObject("routing").getJSONArray("rules")
                .put(new JSONObject().put("type","field").put("outboundTag","direct").put("ip",new JSONArray().put("geoip:ru")));
        JSONObject row=ServerStore.validate(getTargetContext(),conf.toString()).getJSONObject(0);
        JSONObject imported=row.getJSONObject("config");
        // Routing belongs to the app: the subscription keeps only its main exit.
        if (imported.has("routing") || imported.getJSONArray("outbounds").length()!=1 || row.has("direct"))
            throw new AssertionError("Subscription routing kept: "+imported);
        if (!"Германия, Berlin".equals(row.getString("name"))) throw new AssertionError("Server name: "+row.getString("name"));
        if (!"Москва".equals(Subscription.city("Russia - Москва (XHTTP)","RU")) || !"".equals(Subscription.city("RU 01 Premium","RU")))
            throw new AssertionError("City names");
        android.content.SharedPreferences prefs=getTargetContext().getSharedPreferences("engine-test",0);
        prefs.edit().clear().putInt("routePreset",2).apply();
        byte[] config=imported.toString().getBytes(StandardCharsets.UTF_8);
        if (!Engine.launch(-1,dir,config,1400,false,Routes.encode(prefs))) throw new AssertionError("App routing rejected");
        prefs.edit().clear().apply();
    }

    private void testAccount() throws Exception {
        JSONObject user=new JSONObject().put("id","usr_01").put("username","alice");
        Session session=new Session("test",user);
        boolean[] other={false};
        StringBuilder methods=new StringBuilder();
        WaevueApi api=new WaevueApi(new ApiTransport(){
            public JSONObject call(String path,String token,JSONObject body) throws Exception {
                if (!"test".equals(token) || body!=null) throw new AssertionError();
                if (path.equals("/account/me")) return ok(user);
                if (path.equals("/subscriptions/presets"))
                    return ok(new JSONArray().put(new JSONObject().put("key","basic").put("name","Basic")));
                if (path.equals("/app/me")) return ok(new JSONObject().put("user",user).put("countries",new JSONArray())
                        .put("subscription",new JSONObject().put("status","ACTIVE").put("active",true)));
                if (path.equals("/subscriptions/usr_01")) return ok(new JSONObject().put("status","ACTIVE")
                        .put("authUserId",other[0]?"wrong":"usr_01").put("subscriptionUrl","https://example.invalid/link"));
                throw new AssertionError(path);
            }
            public JSONObject mutate(String method,String path,String token,byte[] body,String type) throws Exception {
                if (!"test".equals(token)) throw new AssertionError();
                if (method.equals("PATCH")) {
                    if (!path.equals("/account/me") || !new JSONObject(new String(body,StandardCharsets.UTF_8))
                            .getString("username").equals("bob")) throw new AssertionError();
                } else if (!path.equals("/account/me/avatar") || method.equals("DELETE")!=(body==null)
                        || body!=null && (!type.equals("image/jpeg") || body.length>256*1024)) throw new AssertionError();
                methods.append(method);
                return new JSONObject().put("success",true);
            }
        });
        if (!"Basic".equals(api.planName(session,"basic"))) throw new AssertionError("Authenticated presets");
        if (!"alice".equals(api.account(session).getString("username")) ||
                !api.me(session).url.endsWith("/link")) throw new AssertionError();
        other[0]=true;
        try { api.me(session); throw new AssertionError("Wrong subscription owner"); }
        catch (ApiFailure expected) { if (expected.status!=403) throw expected; }
        javax.net.ssl.HttpsURLConnection connection=Http.request("https://example.invalid");
        try { connection.setRequestMethod("PATCH"); } finally { connection.disconnect(); }
        api.update(session,new JSONObject().put("username","bob"));
        android.graphics.Bitmap image=android.graphics.Bitmap.createBitmap(900,600,android.graphics.Bitmap.Config.ARGB_8888);
        android.graphics.Bitmap cropped=Avatar.crop(Avatar.jpeg(image));
        if (cropped.getWidth()!=512 || cropped.getHeight()!=512) throw new AssertionError("Avatar crop");
        api.avatar(session,Avatar.jpeg(cropped));
        api.avatar(session,null);
        if (!"PATCHPUTDELETE".equals(methods.toString())) throw new AssertionError("Account verbs");
    }

    private void testTwoFactor() throws Exception {
        for (String method : new String[]{"totp","backup_code"}) {
            String expected = method.equals("backup_code") ? "demo-abc" : "012345";
            WaevueApi api = new WaevueApi((path,token,body) -> {
                if (token!=null) throw new AssertionError("Unexpected bearer");
                if (path.equals("/auth/app/sign-in")) return ok(new JSONObject()
                        .put("status","two_factor_required").put("methods",new org.json.JSONArray().put(method))
                        .put("challenge","once").put("expiresIn",600).put("token","premature")
                        .put("user",new JSONObject().put("id","invalid")));
                if (!path.equals("/auth/app/two-factor/verify") || body.length()!=2
                        || !"once".equals(body.getString("challenge"))) throw new AssertionError("Wrong method");
                if ("999999".equals(body.getString("code"))) throw new ApiFailure(429,"TOO_MANY_ATTEMPTS");
                if (!expected.equals(body.getString("code"))) throw new ApiFailure(401,"INVALID_CODE");
                return ok(new JSONObject().put("status","authenticated")
                        .put("user",new JSONObject().put("id","confirmed")).put("token","test"));
            });
            for (int attempt=0;attempt<3;attempt++) {
                try {
                    api.signIn("alice@example.org","test");
                    throw new AssertionError("Accepted password alone");
                } catch (SignInChallenge challenge) {
                    if (challenge.backup!=method.equals("backup_code") || challenge.totp!=method.equals("totp")
                            || challenge.deadline-android.os.SystemClock.elapsedRealtime()<590000)
                        throw new AssertionError("Challenge methods or deadline");
                }
                if (attempt==0) api.cancelChallenge();
                if (attempt==1) {
                    try {
                        api.verifyCode(method,"999999");
                        throw new AssertionError("Lockout ignored");
                    } catch (ApiFailure locked) { if (locked.status!=429) throw locked; }
                }
                if (attempt<2) assertExpired(api,method,expected);
            }
            try {
                api.verifyCode(method,"123456");
                throw new AssertionError("Wrong code accepted");
            } catch (ApiFailure failure) {
                if (!"INVALID_CODE".equals(failure.code)) throw failure;
            }
            if (!"confirmed".equals(api.verifyCode(method,expected).id)) throw new AssertionError("No session");
            assertExpired(api,method,expected);
        }
    }

    private void testSignUp() throws Exception {
        WaevueApi api=new WaevueApi((path,token,body) -> {
            if (token!=null || !"new@example.org".equals(body.getString("email"))) throw new AssertionError("Sign-up request");
            if (path.equals("/auth/app/sign-up/request") && body.length()==1)
                return ok(new JSONObject().put("expiresIn",600).put("resendAfter",45));
            if (!path.equals("/auth/app/sign-up/confirm") || !"alice".equals(body.getString("username"))
                    || !"example pass".equals(body.getString("password"))) throw new AssertionError("Sign-up fields");
            if (!"012345".equals(body.getString("code"))) throw new ApiFailure(400,"INVALID_CODE");
            if (body.length()!=(body.has("referredByCode")?5:4)
                    || body.has("referredByCode") && !"FRIEND".equals(body.getString("referredByCode")))
                throw new AssertionError("Referral code");
            return ok(new JSONObject().put("status","authenticated").put("token","test").put("expiresAt","2027-01-01T00:00:00Z")
                    .put("user",new JSONObject().put("id","usr_02").put("username","alice")));
        });
        if (api.requestSignUp("new@example.org")!=45) throw new AssertionError("Resend delay");
        for (String referral:new String[]{"","FRIEND"})
            if (!"alice".equals(api.confirmSignUp("new@example.org","012345","alice","example pass",referral).label))
                throw new AssertionError("No session after sign-up");
        try {
            api.confirmSignUp("new@example.org","999999","alice","example pass","");
            throw new AssertionError("Wrong sign-up code accepted");
        } catch (ApiFailure failure) { if (!"INVALID_CODE".equals(failure.code)) throw failure; }
    }

    private void assertExpired(WaevueApi api, String method, String code) throws Exception {
        try {
            api.verifyCode(method,code);
            throw new AssertionError("Challenge reused");
        } catch (ApiFailure failure) {
            if (!"CHALLENGE_EXPIRED".equals(failure.code)) throw failure;
        }
    }

    private void testAuth() throws Exception {
        JSONObject user = new JSONObject().put("id","usr_01").put("username","alice");
        org.json.JSONArray countries = new org.json.JSONArray("[{code:'FI',name:'Finland'},{code:'DE',name:'Germany'}]");
        for (String id : new String[]{"alice","alice@example.org"}) {
            boolean[] signedOut = {false};
            WaevueApi api = new WaevueApi((path,token,body) -> {
                if (path.equals("/app/countries") && token==null && body==null) return ok(countries);
                if (path.equals("/auth/app/sign-in")) {
                    if (token!=null || body.length()!=2 || !id.equals(body.getString("login"))
                            || !"example pass".equals(body.getString("password"))) throw new AssertionError("Login request");
                    return ok(new JSONObject().put("status","authenticated").put("token","test-session").put("user",user));
                }
                if (!"test-session".equals(token)) throw new AssertionError("Missing session");
                if (path.equals("/auth/app/session") && body==null) {
                    if (signedOut[0]) throw new ApiFailure(401,"SESSION_EXPIRED");
                    return ok(new JSONObject().put("session",new JSONObject().put("id","s1")).put("user",user));
                }
                if (path.equals("/app/me") && body==null) return ok(new JSONObject().put("user",user)
                        .put("countries",countries).put("subscription",new JSONObject().put("status","ACTIVE")
                        .put("active",true).put("usedTrafficBytes",123).put("subscriptionUrl","https://example.invalid/s")));
                if (path.equals("/auth/app/sign-out") && body!=null) {
                    signedOut[0] = true;
                    return new JSONObject().put("success",true);
                }
                throw new AssertionError("Unexpected API request");
            });
            try {
                if (api.countries().length()!=2) throw new AssertionError("Guest countries");
                Session session = api.signIn(id,"example pass");
                session.store(getTargetContext(),97);
                session = api.verify(Session.read(getTargetContext(),97));
                SubscriptionPlan profile = api.me(session);
                if (!"alice".equals(session.label) || !"https://example.invalid/s".equals(profile.url) || profile.used!=123)
                    throw new AssertionError("Unexpected subscription");
                org.json.JSONArray rows = new org.json.JSONArray("[{code:'DE',config:{remarks:'🇪🇪 Tallinn'}},{code:'DE',config:{remarks:'🇩🇪 Berlin'}},"
                        +"{code:'EE',config:{remarks:'🇫🇮 Helsinki'}},{code:'DE',config:{remarks:'Berlin 🇩🇪'}},{code:'DE'}]");
                org.json.JSONArray sorted = ServerStore.ordered(rows,profile.countries);
                if (sorted.length()!=2 || !sorted.getJSONObject(0).getString("code").equals("FI")
                        || ServerStore.ordered(rows,new org.json.JSONArray()).length()!=0)
                    throw new AssertionError("Country order or permissions");
                api.signOut(session);
                try {
                    api.verify(session);
                    throw new AssertionError("Expired session accepted");
                } catch (ApiFailure expired) {
                    if (expired.status!=401) throw expired;
                }
            } finally { Profiles.remove(getTargetContext(),97); }
        }
    }

    private void testSubscription(String json) throws Exception {
        javax.net.ssl.HttpsURLConnection request = Http.request("https://example.invalid/");
        try {
            if (!"application/json".equals(request.getRequestProperty("Accept"))
                    || !Device.userAgent().equals(request.getRequestProperty("User-Agent"))
                    || request.getInstanceFollowRedirects()) throw new AssertionError("Request headers");
        } finally { request.disconnect(); }
        org.json.JSONObject profile = new org.json.JSONObject(json).put("remarks","🇫🇷 Paris");
        for (String payload : new String[]{profile.toString(), "[" + profile + "]",
                new org.json.JSONObject().put("subscription",new org.json.JSONArray()
                        .put(profile.toString())).toString()}) {
            org.json.JSONArray profiles = ServerStore.validate(getTargetContext(),payload);
            if (profiles.length()!=1 || !"FR".equals(profiles.getJSONObject(0).getString("code")))
                throw new AssertionError("JSON subscription");
        }
        JSONObject stub=new JSONObject(json);
        JSONObject out=stub.getJSONArray("outbounds").getJSONObject(0);
        out.getJSONObject("streamSettings").put("security","none");
        out.getJSONObject("settings").getJSONArray("vnext").getJSONObject(0).put("address","127.0.0.1");
        if (!MobileProfile.placeholder(stub) || MobileProfile.placeholder(new JSONObject(json)))
            throw new AssertionError("Subscription placeholder");
        JSONObject named=new JSONObject(json).put("remarks","\u200b\u00a0🇩🇪 Berlin").put("meta",new JSONObject());
        named.getJSONArray("outbounds").getJSONObject(0).getJSONObject("settings").getJSONArray("vnext")
                .getJSONObject(0).put("address","vpn.example.org");
        JSONArray filtered=ServerStore.ordered(ServerStore.validate(getTargetContext(),named.toString()),
                new JSONArray("[{code:' de '}]"));
        if (filtered.length()!=1 || !filtered.toString().contains("vpn.example.org") || filtered.toString().contains("192.0.2.1"))
            throw new AssertionError("Domain profile or normalized flag");
        JSONObject mobile=new JSONObject(json).put("remarks","🇩🇪 Berlin").put("dns",new JSONObject());
        mobile.getJSONArray("outbounds").put(new JSONObject().put("protocol","freedom").put("tag","bypass"));
        mobile.getJSONArray("outbounds").getJSONObject(0).getJSONObject("streamSettings").put("tcpSettings",new JSONObject());
        mobile.getJSONObject("routing").getJSONArray("rules").put(new JSONObject().put("outboundTag","bypass"));
        JSONObject normalized=ServerStore.validate(getTargetContext(),mobile.toString()).getJSONObject(0).getJSONObject("config");
        if (normalized.has("dns") || normalized.getJSONArray("outbounds").length()!=1 || normalized.has("routing")) throw new AssertionError("Mobile import");
        String api = "{\"data\":{\"servers\":[{\"countryCode\":\"DE\",\"city\":\"Берлин\",\"config\":"
                + json + "},{\"country\":\"FI\",\"config\":" + json + "}]}}";
        org.json.JSONArray list = ServerStore.validate(getTargetContext(), api);
        if (list.length()!=2 || !list.getJSONObject(0).getString("name").equals("Германия, Берлин")
                || !list.getJSONObject(1).getString("code").equals("FI")) throw new AssertionError("API data");
        String one = "vless://11111111-2222-4333-8444-555555555555@192.0.2.1:443?security=tls&sni=vpn.example.org#🇯🇵%20Tokyo";
        String two = "trojan://test@192.0.2.2:443?security=tls&sni=vpn.example.org#🇪🇪";
        String text = one + "\n" + two + "\n" + one.replace("security=tls","security=none");
        list = ServerStore.validate(getTargetContext(),android.util.Base64.encodeToString(
                text.getBytes(StandardCharsets.UTF_8),android.util.Base64.NO_WRAP));
        if (list.length()!=2 || !"JP".equals(list.getJSONObject(0).getString("code"))
                || !"EE".equals(list.getJSONObject(1).getString("code"))) throw new AssertionError("URI data");
        try {
            ServerStore.saveResponse(getTargetContext(),98,"",api);
            byte[] good = Profiles.read(getTargetContext(),98);
            try {
                ServerStore.saveResponse(getTargetContext(),98,"","[]");
                throw new AssertionError("Empty catalog accepted");
            } catch (IOException expected) {
                if (!java.util.Arrays.equals(good,Profiles.read(getTargetContext(),98)))
                    throw new AssertionError("Cache lost");
            }
        } finally { Profiles.remove(getTargetContext(),98); }
    }

    private void testPacket() throws Exception {
        ParcelFileDescriptor[] pair = ParcelFileDescriptor.createSocketPair();
        try (ParcelFileDescriptor tun = pair[0]; ParcelFileDescriptor peer = pair[1]) {
            if (!Profiles.start(getTargetContext(), 99, tun.getFd())) throw new AssertionError("Native start failed");
            try {
                byte[] ping = {69,0,0,28,0,0,0,0,64,1,0,0,10,77,0,1,1,1,1,1,8,0,(byte)247,(byte)255,0,0,0,0};
                int sum = 0;
                for (int j = 0; j < 20; j += 2) sum += ((ping[j] & 255) << 8) | (ping[j+1] & 255);
                ping[10] = (byte)(~sum >> 8);
                ping[11] = (byte)~sum;
                Os.write(peer.getFileDescriptor(), ping, 0, ping.length);
                StructPollfd poll = new StructPollfd();
                poll.fd = peer.getFileDescriptor();
                poll.events = (short)OsConstants.POLLIN;
                if (Os.poll(new StructPollfd[]{poll}, 2500) != 1) throw new AssertionError("No echo reply");
                byte[] reply = new byte[64];
                int n = Os.read(poll.fd, reply, 0, reply.length);
                if (n != 28 || reply[20] != 0 || reply[16] != 10) throw new AssertionError("Invalid reply");
            } finally { Engine.stop(); }
        }
    }
}
