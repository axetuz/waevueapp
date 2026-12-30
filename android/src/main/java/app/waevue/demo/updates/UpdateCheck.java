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
import android.net.ConnectivityManager;
import android.provider.Settings;
import android.os.*;
import android.widget.*;
import org.json.*;

/** Update state is shared across activity recreation and changed on the main thread. */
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
    private static final Handler main=new Handler(Looper.getMainLooper());
    private static MainActivity foreground;
    private static boolean downloading, pendingInstall, notifyReady;
    private static Release ready;
    private static long bytes, nextCheck;
    private static TextView progress;
    private static boolean checked;

    public static String summary() {
        if (ready!=null) return "Готова к установке "+ready.version;
        if (available!=null) return "Доступна "+available.version;
        return "Версия "+BuildConfig.VERSION_NAME+(checked?" · актуальная":"");
    }

    /** From onResume: once after the launch and then at most every six hours. */
    public static void checkIfDue(MainActivity context) {
        if (foreground!=context) {
            foreground=context;
            refresh();
        }
        if (pendingInstall) {
            pendingInstall=false;
            if (context.getPackageManager().canRequestPackageInstalls()) install(context);
            else {
                message="Установка не разрешена. Нажмите «Установить», чтобы попробовать снова.";
                refresh();
            }
            return;
        }
        if (notifyReady) announce();
        if (!context.preferences.getBoolean(AUTO,true)) return;
        if (SystemClock.elapsedRealtime()<nextCheck) return;
        check(true);
    }

    public static void pause(MainActivity context) {
        if (foreground==context) {
            foreground=null;
            progress=null;
        }
    }

    private static void refresh() {
        if (foreground!=null && foreground.pages.current() instanceof Page)
            build(foreground,(Page)foreground.pages.current());
    }

    static void check(boolean automatic) {
        if (checking || downloading) return;
        checking=true;
        message=null;
        refresh();
        new Thread(() -> {
            Release release=null;
            boolean failed=false;
            try { release=release(new WaevueApi().appUpdate(BuildConfig.VERSION_NAME)); } catch (Exception e) { failed=true; }
            Release result=release;
            boolean error=failed;
            main.post(() -> {
                checking=false;
                nextCheck=SystemClock.elapsedRealtime()+(error?900_000L:PERIOD);
                checked=!error;
                if (error) message="Не удалось проверить обновления. Повторите позже.";
                else {
                    available=result;
                    if (ready!=null && (result==null || !ready.version.equals(result.version)
                            || ready.size!=result.size)) ready=null;
                    message=result==null?"Установлена последняя версия "+BuildConfig.VERSION_NAME+".":null;
                }
                refresh();
                MainActivity context=foreground;
                if (error) return;
                if (context==null) {
                    if (result!=null && automatic) nextCheck=0;
                    return;
                }
                if (result==null) {
                    UpdateProvider.apk(context).delete();
                    return;
                }
                if (!automatic || !context.preferences.getBoolean(AUTO,true)) return;
                if (ready==null && !result.url.isEmpty() && !context.getSystemService(ConnectivityManager.class).isActiveNetworkMetered())
                    prepare(context,false);
                else announce();
            });
        },"update-check").start();
    }

    private static void announce() {
        MainActivity context=foreground;
        if (context==null) {
            notifyReady=true;
            return;
        }
        notifyReady=false;
        if (context.pages.current() instanceof Page || available==null) return;
        if (available.required) open(context);
        else Notice.show(context,"Waevue "+available.version+(ready==null?" доступна":" готова к установке"),() -> open(context));
    }

    private static void prepare(MainActivity context,boolean manual) {
        if (checking || downloading || available==null) return;
        Context app=context.getApplicationContext();
        Release release=available;
        downloading=true;
        bytes=0;
        message=null;
        refresh();
        new Thread(() -> {
            String failure=null;
            try {
                UpdateDownload.prepare(app,release,total -> {
                    if (total/524288==(total-1)/524288) return;
                    main.post(() -> {
                        bytes=total;
                        if (progress!=null) progress.setText(status());
                    });
                });
            } catch (SecurityException e) {
                failure="Пакет не прошёл проверку версии или подписи. Установка отменена.";
            } catch (Exception e) {
                failure="Не удалось загрузить обновление. Проверьте соединение и свободное место.";
            }
            String error=failure;
            main.post(() -> {
                downloading=false;
                progress=null;
                message=error;
                if (error==null) ready=release;
                refresh();
                if (manual && error==null && foreground!=null && foreground.pages.current() instanceof Page)
                    install(foreground);
                else announce();
            });
        },"update-download").start();
    }

    private static String status() {
        return "Загрузка… "+TrafficView.format(bytes)+(available.size>0?" из "+TrafficView.format(available.size):"");
    }

    private static void install(MainActivity context) {
        if (ready==null || checking) return;
        if (!UpdateProvider.apk(context).isFile()) {
            ready=null;
            prepare(context,true);
            return;
        }
        try {
            message=null;
            if (!context.getPackageManager().canRequestPackageInstalls()) {
                context.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:"+context.getPackageName())));
                pendingInstall=true;
                return;
            }
            context.startActivity(new Intent(Intent.ACTION_VIEW)
                    .setDataAndType(UpdateProvider.URI,UpdateProvider.MIME)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
        } catch (ActivityNotFoundException | SecurityException e) {
            message="Не удалось открыть системный установщик. Проверьте разрешение на установку приложений.";
            refresh();
        }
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
        page.toggle(group,R.drawable.ic_spark,"Автообновление","Проверка раз в 6 часов. Автозагрузка только в безлимитных сетях",
                context.preferences.getBoolean(AUTO,true),value -> context.preferences.edit().putBoolean(AUTO,value).apply());
        Release release=available;
        if (release!=null) {
            page.heading("Доступна версия "+release.version);
            if (release.required) page.note("Это обязательное обновление: установленная версия может перестать работать.").setTextColor(Submenu.RED);
            if (!release.notes.isEmpty()) page.note(release.notes);
            if (downloading) progress=page.note(status());
            else if (release.url.isEmpty()) page.note("Ссылка на обновление недоступна.");
            else if (!checking) {
                if (ready!=null) page.action("Установить",() -> install(context));
                else page.action("Обновить"+(release.size>0?" · "+TrafficView.format(release.size):""),() -> prepare(context,true));
                page.note("Подтвердите обновление в Android. При первом запуске установщика разрешите установку из Waevue. VPN может отключиться.");
            }
        }
        if (message!=null) page.note(message);
        if (!downloading) page.action(checking?"Проверка…":"Проверить обновления",() -> check(false));
    }
}
