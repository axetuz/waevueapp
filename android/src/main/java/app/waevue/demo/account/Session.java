package app.waevue.demo.account;

import app.waevue.demo.network.ApiFailure;
import app.waevue.demo.network.WaevueApi;
import app.waevue.demo.storage.Profiles;
import android.content.Context;
import java.io.*;
import java.util.Arrays;
import org.json.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** A signed-in account: the token stays in the encrypted storage and in the requests of the API. */
public final class Session {
    /** The slot of the encrypted storage. */
    public static final int SLOT = -2;
    public final String id, label;
    public final String token;

    public Session(String token, JSONObject user) throws Exception {
        if (token == null || token.isEmpty() || token.length()>8192 || !token.matches("[!-~]+")
                || user == null || !(user.opt("id") instanceof String)) throw new JSONException("session");
        this.token = token;
        id = user.getString("id");
        if (id.isEmpty() || id.equals(".") || id.equals("..")) throw new JSONException("user");
        String name = "";
        for (String key : new String[]{"username","email","name"}) {
            if (user.opt(key) instanceof String) name = user.getString(key).trim();
            if (!name.isEmpty()) break;
        }
        label = name.isEmpty() ? "Аккаунт Waevue" : name;
    }

    public void store(Context c, int slot) throws Exception {
        byte[] raw = new JSONObject().put("api", WaevueApi.BASE + "/auth/app").put("token", token)
                .put("id",id).put("name",label).toString().getBytes(UTF_8);
        try { Profiles.write(c,slot,raw); }
        finally { Arrays.fill(raw,(byte)0); }
    }

    public static Session read(Context c, int slot) throws Exception {
        if (!Profiles.exists(c,slot)) return null;
        byte[] raw = Profiles.read(c,slot);
        try {
            JSONObject saved = new JSONObject(new String(raw,UTF_8));
            if (!(WaevueApi.BASE + "/auth/app").equals(saved.getString("api"))) throw new ApiFailure(401);
            return new Session(saved.getString("token"),saved);
        } finally { Arrays.fill(raw,(byte)0); }
    }
}
