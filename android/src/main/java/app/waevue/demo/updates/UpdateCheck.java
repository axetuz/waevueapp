package app.waevue.demo.updates;

import app.waevue.demo.BuildConfig;
import app.waevue.demo.MainActivity;
import app.waevue.demo.R;
import app.waevue.demo.home.TrafficView;
import app.waevue.demo.network.WaevueApi;
import app.waevue.demo.ui.Notice;
import app.waevue.demo.ui.Submenu;
import android.content.*;
import android.net.Uri;
import android.os.*;
import android.widget.*;
import org.json.*;

/** Asks the API whether a newer version is published (GET /app/updates). The app only shows it and
 *  opens its link in the browser; it never installs code itself. */
public final class UpdateCheck {
    static final String AUTO="updateAuto";
    private static final long PERIOD=6*3600_000L;

    static final class Release {
        final String version, url, notes;
        /** Bytes, 0 when the server does not tell. */
        final long size;
        /** A mandatory release came out after the installed version. */
        final boolean required;
        Release(String version,String url,String notes,long size,boolean required) {
            this.version=version; this.url=url; this.notes=notes; this.size=size; this.required=required;
        }
    }

    public static Release available;
    public static String message;
    static boolean checking;
    /** The last answer of the server since the launch, by elapsedRealtime. */
    private static long checked;

    public static String summary() {
        if (available!=null) return "Доступна "+available.version;
        return "Версия "+BuildConfig.VERSION_NAME+(checked==0?"":" · актуальная");
    }

    /** From onResume: once after the launch and then at most every six hours. */
    public static void checkIfDue(MainActivity context) {
        if (!context.preferences.getBoolean(AUTO,true)) return;
        if (checked!=0 && SystemClock.elapsedRealtime()-checked<PERIOD) return;
        check(release -> {
            if (release==null || context.isFinishing() || context.isDestroyed()) return;
            if (context.pages.current() instanceof Page) return;
            if (release.required) open(context);
            else Notice.show(context,"Доступна новая версия Waevue "+release.version,() -> open(context));
        });
    }

    interface Done { void run(Release release); }

    static void check(Done done) {
        if (checking) return;
        checking=true;
        message=null;
        Handler main=new Handler(Looper.getMainLooper());
        new Thread(() -> {
            Release release=null;
            boolean failed=false;
            try { release=release(new WaevueApi().appUpdate(BuildConfig.VERSION_NAME)); } catch (Exception e) { failed=true; }
            Release result=release;
            boolean error=failed;
            main.post(() -> {
                checking=false;
                if (error) message="Не удалось проверить обновления. Повторите позже.";
                else {
                    checked=SystemClock.elapsedRealtime();
                    available=result;
                    message=result==null?"Установлена последняя версия "+BuildConfig.VERSION_NAME+".":null;
                }
                if (done!=null) done.run(error?null:result);
            });
        },"update-check").start();
    }

    /** The server compares the versions; "latest" also comes when it is already installed. */
    static Release release(JSONObject data) {
        JSONObject latest=data.optJSONObject("latest");
        if (!data.optBoolean("updateAvailable") || latest==null) return null;
        String url=text(latest,"url"), notes=text(latest,"notes");
        return new Release(text(latest,"version"),url.startsWith("https://")?url:"",
                notes.length()>10000?notes.substring(0,10000):notes,Math.max(0,latest.optLong("size",0)),data.optBoolean("required"));
    }

    private static String text(JSONObject json,String key) {
        return json.isNull(key)?"":json.optString(key,"").trim();
    }

    /** «Настройки → Обновление приложения». */
    public static void open(MainActivity context) {
        Submenu page=new Page(context);
        build(context,page);
        page.show();
    }

    private static final class Page extends Submenu {
        Page(MainActivity context) { super(context,"Обновление приложения"); }
    }

    private static void build(MainActivity context,Submenu page) {
        page.body.removeAllViews();
        LinearLayout group=page.group();
        page.row(group,R.drawable.download,"Waevue "+BuildConfig.VERSION_NAME,"Сборка "+BuildConfig.VERSION_CODE,null,null);
        page.toggle(group,R.drawable.ic_spark,"Проверять автоматически","При запуске и раз в 6 часов",
                context.preferences.getBoolean(AUTO,true),value -> context.preferences.edit().putBoolean(AUTO,value).apply());
        Release release=available;
        if (release!=null) {
            page.heading("Доступна версия "+release.version);
            if (release.required) page.note("Это обязательное обновление: установленная версия может перестать работать.").setTextColor(Submenu.RED);
            if (!release.notes.isEmpty()) page.note(release.notes);
            if (!release.url.isEmpty()) page.action(release.size>0?"Скачать APK · "+TrafficView.format(release.size):"Скачать APK",() -> {
                try {
                    context.startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(release.url)));
                } catch (ActivityNotFoundException e) {
                    Toast.makeText(context,"Нет приложения для открытия ссылки",Toast.LENGTH_SHORT).show();
                }
            });
            else page.note("Ссылка на APK не указана.");
            page.note("Если на телефоне версия с другой подписью, Android не установит обновление поверх неё.");
        }
        if (message!=null) page.note(message);
        page.action(checking?"Проверка…":"Проверить обновления",() -> {
            if (checking) return;
            check(result -> { if (page.showing()) build(context,page); });
            build(context,page);
        });
    }
}
