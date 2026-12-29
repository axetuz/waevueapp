package app.waevue.demo.servers;

import org.json.*;
import java.util.*;
import java.util.regex.*;

/** What the app takes from a profile of the subscription. */
public final class MobileProfile {
    private MobileProfile() {}

    public static boolean placeholder(JSONObject config) {
        try {
            JSONObject proxy=config.getJSONArray("outbounds").getJSONObject(0);
            JSONObject peer=proxy.getJSONObject("settings").getJSONArray("vnext").getJSONObject(0);
            String address=peer.getString("address");
            return "none".equals(proxy.getJSONObject("streamSettings").optString("security"))
                    && (address.startsWith("127.") || "0.0.0.0".equals(address) || "::1".equals(address)
                        || peer.optInt("port")==0);
        } catch (JSONException malformed) { return false; }
    }

    // A mobile subscription may include settings for desktop clients. Routing belongs to the app:
    // keep only the main proxy exit and drop the subscription's dns, rules, balancers and extra exits.
    public static void clean(JSONObject config) throws JSONException {
        for (String key : new String[]{"meta","burstObservatory","observatory","dns","stats","policy","routing"})
            config.remove(key);
        JSONArray outs=config.getJSONArray("outbounds");
        while (outs.length()>1) outs.remove(outs.length()-1);
        JSONObject out=outs.getJSONObject(0);
        String protocol=out.optString("protocol");
        JSONObject mux=out.optJSONObject("mux");
        if (mux!=null && Boolean.FALSE.equals(mux.opt("enabled"))) out.remove("mux");
        JSONObject stream=out.optJSONObject("streamSettings");
        if (stream==null) return;
        JSONObject mask=stream.optJSONObject("finalmask");
        if ("hysteria".equals(protocol) && mask!=null && mask.length()==1 && mask.has("quicParams"))
            stream.remove("finalmask");
        JSONObject tcp=stream.optJSONObject("tcpSettings");
        if (tcp!=null && (tcp.length()==0 || (tcp.length()==1 && tcp.optJSONObject("header")!=null &&
                "none".equals(tcp.getJSONObject("header").optString("type"))))) stream.remove("tcpSettings");
        JSONObject reality=stream.optJSONObject("realitySettings");
        if (reality!=null) reality.remove("show");
    }
}
