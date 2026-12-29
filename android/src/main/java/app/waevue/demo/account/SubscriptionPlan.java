package app.waevue.demo.account;

import app.waevue.demo.network.ApiFailure;
import app.waevue.demo.network.WaevueApi;
import java.io.*;
import org.json.*;

/** The active subscription of the account. */
public final class SubscriptionPlan {
    public final JSONArray countries;
    public final String url;
    public final long limit, used;

    public SubscriptionPlan(JSONObject data) throws Exception {
        JSONObject vpn = data.optJSONObject("subscription");
        if (vpn==null) throw new ApiFailure(404,"NO_SUBSCRIPTION");
        if (!vpn.optBoolean("active") || !"ACTIVE".equals(vpn.optString("status")))
            throw new ApiFailure(410,"INACTIVE");
        String link = vpn.optString("subscriptionUrl","").trim();
        if (link.startsWith("/") && !link.startsWith("//")) link = new java.net.URL(new java.net.URL(WaevueApi.BASE),link).toString();
        if (!link.startsWith("https://")) throw new ApiFailure(404,"NO_LINK");
        java.net.URL address = new java.net.URL(link);
        if (address.getHost().isEmpty() || address.getUserInfo()!=null) throw new ApiFailure(404,"NO_LINK");
        url = link;
        countries = data.getJSONArray("countries");
        limit = vpn.optLong("trafficLimitBytes",-1);
        used = vpn.optLong("usedTrafficBytes",-1);
    }
}
