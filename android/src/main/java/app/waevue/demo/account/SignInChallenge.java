package app.waevue.demo.account;

import java.io.*;
import org.json.*;

/** The password was right, now the server wants a second factor. */
public final class SignInChallenge extends Exception {
    public final String value;
    public final boolean totp, backup;
    public final long deadline;

    public SignInChallenge(JSONObject data) throws JSONException {
        if (!(data.opt("challenge") instanceof String)) throw new JSONException("challenge");
        value = data.getString("challenge");
        int seconds = data.getInt("expiresIn");
        if (value.isEmpty() || seconds<=0) throw new JSONException("challenge");
        deadline = android.os.SystemClock.elapsedRealtime() + seconds*1000L;
        JSONArray methods = data.getJSONArray("methods");
        boolean app = false, recovery = false;
        for (int i=0;i<methods.length();i++) {
            app |= "totp".equals(methods.optString(i));
            recovery |= "backup_code".equals(methods.optString(i));
        }
        if (!app && !recovery) throw new JSONException("methods");
        totp = app;
        backup = recovery;
    }
}
