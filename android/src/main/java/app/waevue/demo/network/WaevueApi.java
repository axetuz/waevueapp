package app.waevue.demo.network;

import app.waevue.demo.BuildConfig;
import app.waevue.demo.account.Avatar;
import app.waevue.demo.account.Dashboard;
import app.waevue.demo.account.Session;
import app.waevue.demo.account.SignInChallenge;
import app.waevue.demo.account.SubscriptionPlan;
import app.waevue.demo.dev.HttpLog;
import java.io.*;

import javax.net.ssl.HttpsURLConnection;
import org.json.*;
import static java.nio.charset.StandardCharsets.UTF_8;

public final class WaevueApi {
    public static final String BASE = BuildConfig.API_URL.replaceFirst("/+$", "").replaceFirst("/api/v1$", "") + "/api/v1";

    private final ApiTransport transport;
    private SignInChallenge pending;
    public WaevueApi() { this(ApiRequest::request); }
    public WaevueApi(ApiTransport transport) { this.transport = transport; }

    private Object payload(String path, String token, JSONObject body) throws Exception {
        JSONObject envelope = transport.call(path,token,body);
        if (!envelope.optBoolean("success")) throw new ApiFailure(400,envelope.optString("code"));
        return envelope.get("data");
    }

    public Session signIn(String login, String password) throws Exception {
        cancelChallenge();
        JSONObject body = new JSONObject().put("login",login).put("password",password);
        JSONObject data = (JSONObject)payload("/auth/app/sign-in",null,body);
        if ("two_factor_required".equals(data.optString("status"))) {
            pending = new SignInChallenge(data);
            throw pending;
        }
        return completed(data);
    }

    public void cancelChallenge() { pending = null; }

    public Session verifyCode(String method, String code) throws Exception {
        SignInChallenge challenge = pending;
        if (challenge==null || android.os.SystemClock.elapsedRealtime()>=challenge.deadline) {
            cancelChallenge();
            throw new ApiFailure(401,"CHALLENGE_EXPIRED");
        }
        boolean app = "totp".equals(method) && challenge.totp;
        boolean backup = "backup_code".equals(method) && challenge.backup;
        if ((!app && !backup) || code.isEmpty() || (app && !code.matches("[0-9]{6}")))
            throw new ApiFailure(400,"INVALID_CODE");
        JSONObject body = new JSONObject().put("challenge",challenge.value).put("code",code);
        try {
            JSONObject data = (JSONObject)payload("/auth/app/two-factor/verify",null,body);
            cancelChallenge();
            return completed(data);
        } catch (ApiFailure e) {
            if (e.status==403 || e.status==429 || e.code.equals("CHALLENGE_EXPIRED")
                    || e.code.equals("USER_NOT_FOUND") || e.code.equals("TOO_MANY_ATTEMPTS")) cancelChallenge();
            throw e;
        }
    }

    private static Session completed(JSONObject data) throws Exception {
        if (!"authenticated".equals(data.optString("status")) || !(data.opt("token") instanceof String))
            throw new JSONException("session");
        return new Session(data.getString("token"),data.getJSONObject("user"));
    }

    public Session verify(Session saved) throws Exception {
        JSONObject data = (JSONObject)payload("/auth/app/session",saved.token,null);
        if (data.optJSONObject("session")==null || data.optJSONObject("user")==null) throw new ApiFailure(401);
        Session verified = new Session(saved.token,data.getJSONObject("user"));
        if (!verified.id.equals(saved.id)) throw new ApiFailure(401);
        return verified;
    }

    /** Mails a 6-digit code that confirms the address of a new account.
     *  Returns the seconds until another code can be requested. */
    public int requestSignUp(String email) throws Exception {
        JSONObject data=(JSONObject)payload("/auth/app/sign-up/request",null,new JSONObject().put("email",email));
        return Math.max(0,data.optInt("resendAfter",60));
    }

    /** Uses the code up, creates the account and signs it in. An empty referral code is not sent. */
    public Session confirmSignUp(String email,String code,String username,String password,String referredBy) throws Exception {
        JSONObject body=new JSONObject().put("email",email).put("code",code).put("username",username).put("password",password);
        if (!referredBy.isEmpty()) body.put("referredByCode",referredBy);
        return completed((JSONObject)payload("/auth/app/sign-up/confirm",null,body));
    }

    /** Mails a 6-digit code. The server answers the same whether or not the address has an account.
     *  Returns the seconds until another code can be requested. */
    public int requestPasswordReset(String email) throws Exception {
        JSONObject data=(JSONObject)payload("/auth/app/password-reset/request",null,new JSONObject().put("email",email));
        return Math.max(0,data.optInt("resendAfter",60));
    }

    /** Uses the code up, sets the password and signs the account out on every device. */
    public void confirmPasswordReset(String email,String code,String password) throws Exception {
        JSONObject reply=transport.call("/auth/app/password-reset/confirm",null,
                new JSONObject().put("email",email).put("code",code).put("newPassword",password));
        if (!reply.optBoolean("success")) throw new ApiFailure(400,reply.optString("code"));
    }

    /** Whether a newer version of the app is published. */
    public JSONObject appUpdate(String version) throws Exception {
        return (JSONObject)payload("/app/updates?platform=android&version="+android.net.Uri.encode(version),null,null);
    }

    public SubscriptionPlan me(Session session) throws Exception { return subscription(session,appData(session)); }

    public JSONObject appData(Session session) throws Exception {
        JSONObject data = (JSONObject)payload("/app/me",session.token,null);
        if (!session.id.equals(data.getJSONObject("user").getString("id"))) throw new ApiFailure(401);
        return data;
    }

    public String planName(Session session,String key) throws Exception {
        JSONArray presets=(JSONArray)payload("/subscriptions/presets",session.token,null);
        for (int i=0;i<presets.length();i++) {
            JSONObject preset=presets.getJSONObject(i);
            if (key.equals(preset.optString("key"))) return preset.getString("name");
        }
        return key;
    }

    public String balance(Session session) throws Exception {
        JSONObject wallet=(JSONObject)payload("/account/me/wallet/transactions?limit=1",session.token,null);
        JSONObject last=wallet.getJSONArray("items").optJSONObject(0);
        return last==null ? "-" : Dashboard.money(last.opt("balanceAfter"));
    }

    public SubscriptionPlan subscription(Session session,JSONObject data) throws Exception {
        JSONObject sub = data.optJSONObject("subscription");
        if (sub!=null && sub.optBoolean("active") && "ACTIVE".equals(sub.optString("status"))
                && (sub.isNull("subscriptionUrl") || sub.optString("subscriptionUrl").trim().isEmpty())) {
            JSONObject own = (JSONObject)payload("/subscriptions/"+android.net.Uri.encode(session.id),session.token,null);
            if (!session.id.equals(own.optString("authUserId")) || !"ACTIVE".equals(own.optString("status")))
                throw new ApiFailure(403);
            sub.put("subscriptionUrl",own.getString("subscriptionUrl"));
        }
        return new SubscriptionPlan(data);
    }

    public JSONObject account(Session session) throws Exception {
        JSONObject user = (JSONObject)payload("/account/me",session.token,null);
        if (!session.id.equals(user.getString("id"))) throw new ApiFailure(401);
        return user;
    }

    public void update(Session session, JSONObject changes) throws Exception {
        JSONObject result=transport.mutate("PATCH","/account/me",session.token,
                changes.toString().getBytes(UTF_8),"application/json");
        if (!result.optBoolean("success")) throw new ApiFailure(400,result.optString("code"));
    }

    public void avatar(Session session, byte[] jpeg) throws Exception {
        if (jpeg!=null && jpeg.length>256*1024) throw new IOException();
        JSONObject result=transport.mutate(jpeg==null?"DELETE":"PUT","/account/me/avatar",
                session.token,jpeg,"image/jpeg");
        if (!result.optBoolean("success")) throw new ApiFailure(400,result.optString("code"));
    }

    public static byte[] picture(String image) throws Exception {
        String origin=BASE.substring(0,BASE.length()-"/api/v1".length());
        if (image.startsWith(origin+"/")) image=image.substring(origin.length());
        if (!image.matches("/api/v1/account/avatars/[a-zA-Z0-9_-]+(\\?v=[a-zA-Z0-9._-]+)?")) return null;
        HttpsURLConnection conn=Http.request(origin+image);
        conn.setRequestProperty("Accept","image/*");
        long started=BuildConfig.DEBUG ? android.os.SystemClock.elapsedRealtimeNanos() : 0;
        int status=0;
        byte[] imageBytes=null;
        Exception failure=null;
        try {
            status=conn.getResponseCode();
            if (status!=200) throw new IOException();
            try (InputStream input=conn.getInputStream()) {
                imageBytes=Avatar.read(input,256*1024);
                return imageBytes;
            }
        } catch (Exception problem) {
            failure=problem;
            throw problem;
        } finally {
            if (BuildConfig.DEBUG) HttpLog.record(started,"GET","avatar",conn,status,
                    imageBytes==null?null:imageBytes.length,failure,
                    imageBytes!=null && HttpLog.capturing(started)?
                            android.util.Base64.encodeToString(imageBytes,android.util.Base64.NO_WRAP):null);
            conn.disconnect();
        }
    }

    // Voluntary availability checks: the list of targets, then an anonymous report.
    JSONObject netcheckTasks() throws Exception {
        return (JSONObject)payload("/app/netcheck/tasks",null,null);
    }

    void netcheckResults(JSONObject report) throws Exception {
        JSONObject envelope = transport.call("/app/netcheck/results",null,report);
        if (!envelope.optBoolean("success")) throw new ApiFailure(400,envelope.optString("code"));
    }

    public JSONArray countries() throws Exception {
        return (JSONArray)payload("/app/countries",null,null);
    }

    public void signOut(Session session) throws Exception {
        transport.call("/auth/app/sign-out",session.token,new JSONObject());
    }
}
