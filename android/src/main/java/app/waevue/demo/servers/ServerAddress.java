package app.waevue.demo.servers;

import java.net.*;
import java.util.*;
import org.json.*;

public final class ServerAddress {
    private final Map<String,String> resolved=new HashMap<>();
    private final android.net.Network network;

    public ServerAddress() { this(null); }
    // network: resolve on this network instead of the default one, which may be our own tunnel.
    public ServerAddress(android.net.Network network) { this.network=network; }

    private String lookup(String host) throws UnknownHostException {
        if (!resolved.containsKey(host)) {
            resolved.put(host,null);
            for (InetAddress ip:network!=null?network.getAllByName(host):InetAddress.getAllByName(host)) {
                if (ip.isLoopbackAddress() || ip.isLinkLocalAddress() || ip.isSiteLocalAddress()
                        || ip.isMulticastAddress() || ip.isAnyLocalAddress()) continue;
                resolved.put(host,ip.getHostAddress());
                if (ip instanceof Inet4Address) break;
            }
        }
        String address=resolved.get(host);
        if (address==null) throw new UnknownHostException();
        return address;
    }

    // Only the validation copy uses TEST-NET. The cached document keeps its original server name.
    public void prepare(JSONObject config,boolean validation) throws Exception {
        JSONArray outs=config.getJSONArray("outbounds");
        for (int i=0;i<outs.length();i++) {
            JSONObject out=outs.getJSONObject(i);
            if ("blackhole".equals(out.optString("protocol"))) continue;
            JSONObject peer=out.getJSONObject("settings");
            if (peer.has("vnext")) peer=peer.getJSONArray("vnext").getJSONObject(0);
            else if (peer.has("servers")) peer=peer.getJSONArray("servers").getJSONObject(0);
            String host=peer.getString("address");
            if (host.contains(":") || host.matches("[0-9.]+")) continue;
            host=IDN.toASCII(host,IDN.USE_STD3_ASCII_RULES);
            if (!host.contains(".") || host.length()>253) throw new UnknownHostException();
            JSONObject stream=out.getJSONObject("streamSettings");
            JSONObject tls=stream.getJSONObject(stream.getString("security")+"Settings");
            if (tls.optString("serverName").isEmpty()) tls.put("serverName",host);
            peer.put("address",validation?"192.0.2.1":lookup(host));
        }
    }
}
