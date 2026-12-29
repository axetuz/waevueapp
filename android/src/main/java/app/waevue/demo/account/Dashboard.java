package app.waevue.demo.account;

import app.waevue.demo.tunnel.TrafficHistory;
import android.graphics.Bitmap;
import java.math.BigDecimal;
import java.time.*;
import org.json.*;

public final class Dashboard {
    public final String nickname, key, days, picture, history;
    public volatile String plan, balance;
    volatile Bitmap avatar;

    public Dashboard(JSONObject data) throws Exception {
        JSONObject user=data.getJSONObject("user");
        String nick=first(user,"displayUsername","username");
        nickname=nick.isEmpty()?first(user,"name"):"@"+nick.replaceFirst("^@+","");
        picture=first(user,"image");
        history=TrafficHistory.file(user.getString("id"));
        JSONObject vpn=data.optJSONObject("subscription");
        key=vpn==null?"":first(vpn,"presetKey");
        plan=vpn==null?"Нет тарифа":key.isEmpty()?"Подписка":key;
        days=vpn==null?"-":remaining(first(vpn,"expireAt"),Instant.now());
        balance=money(user.opt("balance"));
    }

    static String first(JSONObject obj,String... names) {
        for (String name:names) if (obj.opt(name) instanceof String && !obj.optString(name).trim().isEmpty())
            return obj.optString(name).trim();
        return "";
    }

    public static String money(Object value) {
        if (value==null || value==JSONObject.NULL) return "-";
        try {
            BigDecimal amount=new BigDecimal(value.toString());
            if (amount.abs().compareTo(new BigDecimal("1000000000"))>0 || amount.scale()>6) return "-";
            return amount.stripTrailingZeros().toPlainString().replace('.',',')+" ₽";
        } catch (NumberFormatException ignored) {return "-";}
    }

    public static String remaining(String expiry,Instant now) {
        try {
            long seconds=Duration.between(now,Instant.parse(expiry)).getSeconds();
            if (seconds<=0) return "Истекла";
            long n=(seconds+86399)/86400;
            return n+(n%100>=11 && n%100<=14?" дней":n%10==1?" день":n%10>=2 && n%10<=4?" дня":" дней");
        } catch (DateTimeException ignored) {return "-";}
    }
}
