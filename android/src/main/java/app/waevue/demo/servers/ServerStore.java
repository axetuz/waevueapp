package app.waevue.demo.servers;

import app.waevue.demo.Engine;
import app.waevue.demo.account.Session;
import app.waevue.demo.network.ApiFailure;
import app.waevue.demo.network.RefreshFailure;
import app.waevue.demo.storage.GeoFiles;
import app.waevue.demo.storage.Profiles;
import android.content.*;
import android.os.*;
import org.json.*;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Checked profiles on the disk (encrypted). Credentials never leave this class except for a connection. */
public final class ServerStore {
    private ServerStore() {}

    static final int CACHE = -1;

    public static final int ACCOUNT_CACHE = -3;

    public static volatile JSONArray accountCountries;

    static JSONObject read(Context c) throws Exception {
        int slot = Profiles.exists(c,Session.SLOT) ? ACCOUNT_CACHE : CACHE;
        if (!Profiles.exists(c,slot)) return new JSONObject();
        byte[] raw = Profiles.read(c,slot);
        try { return new JSONObject(new String(raw,UTF_8)); }
        finally { Arrays.fill(raw,(byte)0); }
    }

    // The mobile API controls availability and ordering. Credentials come only from the subscription.
    public static JSONArray ordered(JSONArray rows, JSONArray countries) throws JSONException {
        JSONArray result = new JSONArray();
        Set<String> seen = new HashSet<>();
        for (int i=0; i<countries.length(); i++) {
            JSONObject country = countries.getJSONObject(i);
            String code = country.getString("code").trim().toUpperCase(Locale.ROOT);
            if (!code.matches("[A-Z]{2}") || !seen.add(code)) continue;
            for (int j=0; j<rows.length(); j++) {
                JSONObject row = rows.getJSONObject(j);
                if (code.equals(Subscription.leadingFlag(row.optJSONObject("config")))) result.put(row.put("code",code));
            }
        }
        return result;
    }

    public static List<ServerList.Entry> saveResponse(Context c, int cache, String source, String response) throws Exception {
        JSONArray valid = validate(c,response,cache==ACCOUNT_CACHE?accountCountries:null);
        if (cache==ACCOUNT_CACHE && valid.length()==0) {
            Profiles.remove(c,ACCOUNT_CACHE);
            throw new ApiFailure(422,"UNSUPPORTED");
        }
        if (valid.length()==0) throw new IOException("empty");
        List<ServerList.Entry> updated = ServerList.labels(valid);
        writeCache(c,cache,source,valid);
        return updated;
    }

    static void writeCache(Context c,int cache,String source,JSONArray valid) throws Exception {
        byte[] raw = new JSONObject().put("source",source).put("rows",valid).toString().getBytes(UTF_8);
        try {
            Profiles.write(c,cache,raw);
        } catch (IOException disk) { throw new RefreshFailure.Store(disk); }
        finally { Arrays.fill(raw,(byte)0); }
    }

    public static JSONArray validate(Context c, String text) throws Exception {
        return validate(c,text,null);
    }

    public static JSONArray validate(Context c,String text,JSONArray permitted) throws Exception {
        JSONArray candidates = Subscription.parse(text);
        if (permitted!=null) {
            boolean placeholder=candidates.length()>0;
            for (int i=0;i<candidates.length() && placeholder;i++)
                placeholder=MobileProfile.placeholder(candidates.getJSONObject(i).getJSONObject("config"));
            if (placeholder) throw new ApiFailure(424,"PLACEHOLDER");
            if (candidates.length()==0) throw new ApiFailure(422,"NO_PROFILES");
            candidates=ordered(candidates,permitted);
            if (candidates.length()==0) throw new ApiFailure(422,"NO_MATCH");

        }
        JSONArray result = new JSONArray();
        Set<String> names = new HashSet<>();
        String geo = GeoFiles.directory(c);
        for (int i=0; i<candidates.length(); i++) {
            JSONObject row = candidates.getJSONObject(i);
            try { MobileProfile.clean(row.getJSONObject("config")); }
            catch (JSONException malformed) { continue; }
            JSONObject check=new JSONObject(row.getJSONObject("config").toString());
            try { new ServerAddress().prepare(check,true); }
            catch (Exception malformed) { continue; }
            byte[] raw = check.toString().getBytes(UTF_8);
            try {
                if (!Engine.run(-1,geo,raw)) continue;
                String base = row.getString("name");
                String name = base;
                for (int n=2; !names.add(name); n++) name = base + " · " + n;
                result.put(row.put("name", name));
            } finally { Arrays.fill(raw,(byte)0); }
        }
        return result;
    }

    public static JSONArray rows(Context c) throws Exception {
        JSONArray cached = read(c).getJSONArray("rows");
        return Profiles.exists(c,Session.SLOT)?ordered(cached,accountCountries):cached;
    }
}
