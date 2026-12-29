package app.waevue.demo.servers;

import android.net.Uri;
import org.json.*;
import java.util.*;
import java.util.regex.*;

/** One vless://, trojan://, … link of a subscription as an Xray profile. */
public final class ShareLink {
    private ShareLink() {}

    static void read(String line, JSONArray result) throws Exception {
        Uri uri = Uri.parse(line);
        Subscription.add(new JSONObject(), fromUri(uri), result);
    }

    private static String param(Uri uri, String key, String fallback) {
        String value = uri.getQueryParameter(key);
        return value == null || value.isEmpty() ? fallback : value;
    }

    static JSONObject fromUri(Uri uri) throws Exception {
        boolean vless = "vless".equals(uri.getScheme());
        if (!vless && !"trojan".equals(uri.getScheme())) throw new JSONException("protocol");
        if (uri.getHost()==null || uri.getUserInfo()==null || !"0".equals(param(uri,"allowInsecure","0"))
                || !"0".equals(param(uri,"insecure","0"))) throw new JSONException("endpoint");
        String host = uri.getHost().replace("[","").replace("]","");
        String security = param(uri,"security", vless ? "" : "tls");
        String network = param(uri,"type","tcp");
        JSONObject stream = new JSONObject().put("security",security).put("network", network);
        JSONObject tls = new JSONObject().put("serverName",param(uri,"sni",host))
                .put("fingerprint",uri.getQueryParameter("fp"));
        if ("reality".equals(security)) {
            tls.put("publicKey",uri.getQueryParameter("pbk")).put("shortId",param(uri,"sid",""))
                    .put("spiderX",uri.getQueryParameter("spx"));
            stream.put("realitySettings",tls);
        } else if ("tls".equals(security)) {
            String alpn = uri.getQueryParameter("alpn");
            if (alpn != null) tls.put("alpn",new JSONArray(Arrays.asList(alpn.split(","))));
            stream.put("tlsSettings",tls);
        } else throw new JSONException("security");
        if ("ws".equals(network)) stream.put("wsSettings",new JSONObject()
                .put("host",uri.getQueryParameter("host")).put("path",param(uri,"path","/")));
        if ("grpc".equals(network)) stream.put("grpcSettings",new JSONObject()
                .put("serviceName",param(uri,"serviceName","")).put("authority",uri.getQueryParameter("authority")));
        JSONObject peer = new JSONObject().put("address",host).put("port",uri.getPort());
        if (vless) peer.put("users",new JSONArray().put(new JSONObject().put("id",uri.getUserInfo())
                .put("encryption",param(uri,"encryption","none")).put("flow",uri.getQueryParameter("flow"))));
        else peer.put("password",uri.getUserInfo());
        JSONObject outbound = new JSONObject().put("protocol",uri.getScheme()).put("streamSettings",stream)
                .put("settings",new JSONObject().put(vless?"vnext":"servers",new JSONArray().put(peer)));
        return new JSONObject().put("remarks",uri.getFragment()).put("outbounds",new JSONArray().put(outbound));
    }
}
