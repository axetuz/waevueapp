package app.waevue.demo.tunnel;

import app.waevue.demo.account.Dashboard;
import android.content.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.*;

public final class TrafficHistory {
    public static final int DAYS=18*7;
    private SharedPreferences store;
    private long previous;

    public static String file(String user) throws Exception {
        byte[] digest=MessageDigest.getInstance("SHA-256").digest(user.getBytes(StandardCharsets.UTF_8));
        StringBuilder id=new StringBuilder("usage-");
        for (int i=0;i<16;i++) id.append(String.format(Locale.ROOT,"%02x",digest[i]&255));
        return id.toString();
    }

    public void start(Context context,Dashboard dashboard) {
        store=dashboard==null?null:context.getSharedPreferences(dashboard.history,0);
        previous=0;
        if (store==null) return;
        long oldest=LocalDate.now().toEpochDay()-DAYS+1;
        SharedPreferences.Editor edit=store.edit();
        for (String date:store.getAll().keySet()) if (Long.parseLong(date)<oldest) edit.remove(date);
        edit.apply();
    }

    public void save(long total) {
        if (store==null || total<=previous) return;
        String date=Long.toString(LocalDate.now().toEpochDay());
        long sum=store.getLong(date,0)+total-previous;
        previous=total;
        store.edit().putLong(date,sum).apply();
    }

    public static long[] read(Context c,Dashboard who) {
        long[] days=new long[DAYS];
        if (who==null) return days;
        SharedPreferences history=c.getSharedPreferences(who.history,0);
        long now=LocalDate.now().toEpochDay();
        for (int i=0;i<days.length;i++) days[i]=history.getLong(Long.toString(now-days.length+1+i),0);
        return days;
    }
}
