package app.waevue.demo.servers;

import app.waevue.demo.account.Account;
import app.waevue.demo.account.Session;
import app.waevue.demo.account.SignIn;
import app.waevue.demo.account.SubscriptionPlan;
import app.waevue.demo.account.SubscriptionUsage;
import app.waevue.demo.home.TrafficView;
import app.waevue.demo.network.ApiFailure;
import app.waevue.demo.network.RefreshFailure;
import app.waevue.demo.storage.Profiles;
import app.waevue.demo.storage.Work;
import app.waevue.demo.tunnel.Tunnel;
import android.content.*;
import android.os.*;
import org.json.*;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;

/** Keeps the server list up to date: by hand, on schedule and before the tunnel starts. */
public final class ServerRefresh {
    private ServerRefresh() {}

    public static volatile SubscriptionDevice device;

    public static boolean registrationRequired;

    public static final String UPDATE="autoUpdate";

    public static final String[] UPDATES={"Только вручную","Каждые 15 минут","Каждый час","Каждые 6 часов"};

    private static final long[] PERIODS={0,900000,3600000,21600000};

    static long period(SharedPreferences prefs) {
        int i=prefs.getInt(UPDATE,1);
        return PERIODS[i>=0 && i<PERIODS.length ? i : 1];
    }

    public static volatile long lastFetch;

    public static void refreshAccount(Context c, Session signedIn) {
        try {
            Session session = signedIn;
            if (session == null) {
                Account.name = "Сессия не подтверждена";
                Session saved = Session.read(c,Session.SLOT);
                session = Account.api.verify(saved);
                Account.name = session.label;
            }
            JSONObject data=Account.api.appData(session);
            Account.update(session,data);
            SubscriptionPlan profile = Account.api.subscription(session,data);
            lastFetch = 0;
            ServerStore.accountCountries = profile.countries;
            device = new SubscriptionDevice(profile.url,session.id);
            JSONObject old = ServerStore.read(c);
            boolean same = profile.url.equals(old.optString("source"));
            if (!same) Profiles.remove(c,ServerStore.ACCOUNT_CACHE);
            List<ServerList.Entry> cached = same ? ServerList.labels(ServerStore.ordered(old.getJSONArray("rows"),profile.countries)) : Collections.emptyList();
            Work.main.post(() -> {
                SubscriptionUsage.update(profile);
                SubscriptionUsage.text = profile.used<0 ? null : "Трафик: " + TrafficView.format(profile.used)
                        + (profile.limit>0 ? " из " + TrafficView.format(profile.limit)
                        : profile.limit==0 ? " · Безлимит" : "");
                ServerList.entries = cached;
                ServerList.notifyUi();
            });
            if (profile.countries.length()==0) throw new ApiFailure(409,"NO_COUNTRIES");
            // The account's bearer token is not sent there: the subscription may live on another host.
            List<ServerList.Entry> updated = ServerStore.saveResponse(c,ServerStore.ACCOUNT_CACHE,profile.url,SubscriptionDownload.download(profile.url,device.header(c)));
            Work.main.post(() -> {
                ServerList.entries = updated;
                lastFetch = SystemClock.elapsedRealtime();
                ServerList.loading = false;
                ServerList.notifyUi();
            });
        } catch (SubscriptionDevice.Refused e) {
            lastFetch=0;
            Profiles.remove(c,ServerStore.ACCOUNT_CACHE);
            Work.main.post(() -> {
                ServerList.entries=Collections.emptyList();
                registrationRequired=e.missing && !device.allowed(c);
                ServerList.error=registrationRequired?"Подписке нужен идентификатор устройства"
                        : e.missing?"Идентификатор устройства не принят":"Достигнут лимит устройств";
                ServerList.loading=false;
                ServerList.notifyUi();
            });
        } catch (ApiFailure e) {
            if (e.status==401) {
                SignIn.endSession(c,"Сессия истекла. Войдите снова.");
                return;
            }
            lastFetch=0;
            boolean denied = e.status==424 || e.status==422 || e.status==409 || e.status==404 || e.status==410 || e.status==403;
            if (denied) Profiles.remove(c,ServerStore.ACCOUNT_CACHE);
            Work.main.post(() -> {
                if (denied) {
                    ServerList.entries = Collections.emptyList();
                    if (e.status!=409) {
                        SubscriptionUsage.text = null;
                        SubscriptionUsage.usedBytes = SubscriptionUsage.limitBytes = -1;
                    }
                }
                ServerList.error = RefreshFailure.message(e);
                ServerList.loading = false;
                ServerList.notifyUi();
            });
        } catch (Exception | LinkageError e) {
            boolean revoked=e instanceof RefreshFailure.Status && ((RefreshFailure.Status)e).revoked();
            String message=RefreshFailure.message(c,e);
            if (revoked) {
                Profiles.remove(c,ServerStore.ACCOUNT_CACHE);
                lastFetch=0;
            }
            Work.main.post(() -> {
                if (revoked) ServerList.entries=Collections.emptyList();
                ServerList.loading = false;
                ServerList.error = message;
                ServerList.notifyUi();
            });
        }
    }

    // Only the worker sees the subscription URL and full profiles.
    // While connected the download goes through the tunnel. The running core keeps its profile,
    // the new list applies to the next connection or server switch.
    public static void refresh(Context context, boolean force) {
        if (ServerList.loading || SignIn.challenge!=null || !Tunnel.settled()) return;
        Context c = context.getApplicationContext();
        if (!force && lastFetch != 0) {
            long period = period(c.getSharedPreferences("settings",Context.MODE_PRIVATE));
            if (period == 0 || SystemClock.elapsedRealtime()-lastFetch < period) return;
        }
        ServerList.loading = true;
        registrationRequired = false;
        ServerList.error = null;
        ServerList.notifyUi();
        Work.worker.execute(() -> {
            try {
                if (Profiles.exists(c,Session.SLOT)) {
                    refreshAccount(c,null);
                    return;
                }
                // Without an account only the public country list is shown. Servers of the
                // former guest subscription are removed from the device.
                if (Profiles.exists(c,ServerStore.CACHE)) Profiles.remove(c,ServerStore.CACHE);
                List<ServerList.Entry> available = ServerList.labels(Account.api.countries());
                Work.main.post(() -> {
                    ServerList.entries = available;
                    ServerList.preview = true;
                    lastFetch = SystemClock.elapsedRealtime();
                    ServerList.loading = false;
                    ServerList.notifyUi();
                });
            } catch (Exception | LinkageError failure) {
                Work.main.post(() -> {
                    ServerList.loading = false;
                    ServerList.error = "Не удалось обновить серверы";
                    ServerList.notifyUi();
                });
            }
        });
    }

    // Always-on VPN can start the service before an activity has restored the session.
    public static boolean readyForTunnel(Context c) throws Exception {
        if (ServerList.loading) return false;
        if (!Profiles.exists(c,Session.SLOT)) return false;
        if (!Profiles.exists(c,ServerStore.ACCOUNT_CACHE) || Account.name == null || lastFetch==0 || SystemClock.elapsedRealtime()-lastFetch >= 900000) {
            Session session = Account.api.verify(Session.read(c,Session.SLOT));
            JSONObject data=Account.api.appData(session);
            Account.update(session,data);
            SubscriptionPlan profile=Account.api.subscription(session,data);
            ServerStore.accountCountries = profile.countries;
            if (ServerStore.accountCountries.length()==0) return false;
            if (!profile.url.equals(ServerStore.read(c).optString("source"))) {
                Profiles.remove(c,ServerStore.ACCOUNT_CACHE);
                JSONArray valid=ServerStore.validate(c,SubscriptionDownload.download(profile.url,new SubscriptionDevice(profile.url,session.id).header(c)),profile.countries);
                if (valid.length()==0) return false;
                ServerStore.writeCache(c,ServerStore.ACCOUNT_CACHE,profile.url,valid);
            }
            Account.name = session.label;
        }
        return ServerStore.accountCountries!=null && ServerStore.accountCountries.length()>0;
    }
}
