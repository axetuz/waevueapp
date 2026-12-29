package app.waevue.demo.account;

import app.waevue.demo.network.WaevueApi;
import app.waevue.demo.servers.ServerList;
import app.waevue.demo.storage.Work;
import android.content.*;
import android.os.*;
import org.json.*;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;

/** Who is signed in, and the data of the profile page. */
public final class Account {
    private Account() {}

    public static final WaevueApi api = new WaevueApi();

    /** How the user is called in the app, null while signed out. */
    public static volatile String name;

    public static volatile Dashboard dashboard;

    private static final ExecutorService details=Executors.newSingleThreadExecutor();

    static void loadDashboard(Context context) {
        Context c=context.getApplicationContext();
        Work.worker.execute(() -> {
            try {
                Session session=Session.read(c,Session.SLOT);
                if (session!=null) update(session,api.appData(session));
            } catch (Exception ignored) {}
        });
    }

    public static void update(Session session,JSONObject data) throws Exception {
        Dashboard next=new Dashboard(data);
        Dashboard prev=dashboard;
        if (prev!=null && prev.history.equals(next.history) && next.picture.equals(prev.picture))
            next.avatar=prev.avatar;
        dashboard=next;
        Work.main.post(ServerList::notifyUi);
        details.execute(() -> {
            if (dashboard!=next) return;
            try {
                if (next.avatar==null && !next.picture.isEmpty()) {
                    byte[] photo=WaevueApi.picture(next.picture);
                    if (photo!=null) next.avatar=Avatar.crop(photo);
                    Work.main.post(ServerList::notifyUi);
                }
            } catch (Exception ignored) {}
            if (dashboard!=next) return;
            try { if ("-".equals(next.balance)) next.balance=api.balance(session); }
            catch (Exception ignored) {}
            if (dashboard!=next) return;
            try { if (!next.key.isEmpty()) next.plan=api.planName(session,next.key); }
            catch (Exception ignored) {}
            if (dashboard==next) Work.main.post(ServerList::notifyUi);
        });
    }

    static void renamed(String label) {
        if (name!=null) {
            name=label;
            ServerList.notifyUi();
        }
    }
}
