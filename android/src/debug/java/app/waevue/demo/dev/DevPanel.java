package app.waevue.demo.dev;

import app.waevue.demo.BuildConfig;
import app.waevue.demo.MainActivity;
import app.waevue.demo.R;
import app.waevue.demo.home.TrafficView;
import app.waevue.demo.network.Device;
import app.waevue.demo.servers.ServerList;
import app.waevue.demo.servers.ServerRefresh;
import app.waevue.demo.servers.SubscriptionDevice;
import app.waevue.demo.settings.DnsSettings;
import app.waevue.demo.settings.XrayLog;
import app.waevue.demo.tunnel.Connector;
import app.waevue.demo.tunnel.Tunnel;
import app.waevue.demo.ui.Submenu;
import android.os.*;
import android.view.*;
import android.widget.*;

/** «Профиль → Настройки → Диагностика», as DevView on iOS. */
public final class DevPanel {
    private static final String MONITOR="devMonitor";

    /** Brings the monitor back after a restart of the app, as on iOS. */
    public static void restore(MainActivity context) {
        if (context.preferences.getBoolean(MONITOR,false)) show(context,true);
    }

    private static void show(MainActivity context,boolean on) {
        context.preferences.edit().putBoolean(MONITOR,on).apply();
        if (on==(context.debugWidget!=null)) return;
        if (!on) {
            ((ViewGroup)context.debugWidget.getParent()).removeView(context.debugWidget);
            context.debugWidget=null;
            return;
        }
        Submenu page=new Submenu(context,"");
        context.debugWidget=new DevMonitor(context,page,() -> show(context,false));
        FrameLayout.LayoutParams lp=new FrameLayout.LayoutParams(Submenu.WRAP,Submenu.WRAP,Gravity.TOP|Gravity.START);
        lp.leftMargin=page.dp(14);
        lp.topMargin=page.dp(86);
        context.addContentView(context.debugWidget,lp);
    }

    public static void open(MainActivity context) {
        Submenu page=new Submenu(context,"Для разработчиков");
        TextView console=page.note("");
        console.setTextColor(Submenu.MINT);
        console.setTextSize(12);
        console.setTypeface(android.graphics.Typeface.MONOSPACE);
        console.setTextIsSelectable(true);
        console.setPadding(page.dp(16),page.dp(16),page.dp(16),page.dp(16));
        console.setBackground(page.rounded(0xff171b1b,18));
        page.gap(12);
        LinearLayout group=page.group();
        Switch monitor=page.toggle(group,R.drawable.ic_chart,"Монитор статистики","Перемещаемое мини-окно поверх экранов",
                context.debugWidget!=null,on -> show(context,on));
        LinearLayout http=page.row(group,R.drawable.ic_globe,"HTTP-ответы",requests(),
                page.icon(R.drawable.ic_arrow,Submenu.MUTED),() -> new HttpScreen(context).show());
        TextView latest=(TextView)((LinearLayout)http.getChildAt(1)).getChildAt(1);
        LinearLayout log=page.row(group,R.drawable.ic_tune,"Журнал Xray",XrayLog.summary(context.preferences),
                page.icon(R.drawable.ic_arrow,Submenu.MUTED),context::openLog);
        TextView level=(TextView)((LinearLayout)log.getChildAt(1)).getChildAt(1);
        page.row(group,R.drawable.servers,"Обновить серверы",null,null,() -> ServerRefresh.refresh(context,true));
        if (ServerRefresh.device!=null) page.row(group,R.drawable.ic_shield,
                ServerRefresh.device.allowed(context)?"Отключить HWID":"Включить HWID",ServerRefresh.device.host,null,() -> {
            page.close();
            context.account.device();
        });
        page.note("Здесь видно состояние ядра и запросы самого приложения. Журнал хранится только в памяти.");

        Handler main=new Handler(Looper.getMainLooper());
        Runnable refresh=new Runnable() {
            public void run() {
                if (!page.showing()) return;
                if (console.length()==0 || context.pages.current()==page && context.hasWindowFocus() && !console.hasSelection()) {
                    String text=console(context);
                    if (!text.contentEquals(console.getText())) console.setText(text);
                    latest.setText(requests());
                    level.setText(XrayLog.summary(context.preferences));
                    // The monitor can also be closed by its own button.
                    monitor.setChecked(context.debugWidget!=null);
                }
                main.postDelayed(this,DevStats.PERIOD);
            }
        };
        DevStats.start(context);
        page.onClose=() -> {
            main.removeCallbacks(refresh);
            DevStats.stop();
        };
        page.show();
        refresh.run();
    }

    private static String requests() {
        HttpLog.Entry last=HttpLog.latest();
        return !HttpLog.enabled?"Пауза":last==null?"Пока нет запросов":last.summary();
    }

    private static String hwid(MainActivity context) {
        SubscriptionDevice device=ServerRefresh.device;
        if (device==null || !device.allowed(context)) return "отключён";
        try { return device.header(context).substring(0,10)+"…"; }
        catch (Exception failure) { return "ошибка ANDROID_ID"; }
    }

    private static String console(MainActivity context) {
        String[] names={"Отключён","Запускается","Подключён","Заблокирован","Остановка","Ожидание сети"};
        int state=Tunnel.state, slot=Tunnel.slot;
        String current=Tunnel.current, ip=Tunnel.exitIp, country=Tunnel.exitCountry;
        String method=state==Tunnel.RUNNING && slot<ServerList.size()?" · "+ServerList.entry(slot).method:"";
        Runtime rt=Runtime.getRuntime();
        return String.join("\n",
                "DEV  "+BuildConfig.VERSION_NAME+" ("+BuildConfig.VERSION_CODE+") · Android "+Build.VERSION.RELEASE+", API "+Build.VERSION.SDK_INT,
                "Сборка   "+(BuildConfig.DEBUG?"Debug":"Release"),
                "Xray 26.11.9 · "+names[state]+(Tunnel.switching?" · смена":""),
                "Сервер   "+(current==null?"-":current+method),
                "Выход    "+(ip==null?"-":ip)+(country==null?"":" "+country),
                "Пинг     "+(Tunnel.ping>0?Tunnel.ping+" мс":"-"),
                "Трафик   ↓ "+TrafficView.format(Tunnel.traffic(0))+" · ↑ "+TrafficView.format(Tunnel.traffic(1)),
                "── Нагрузка приложения вместе с VPN",
                "CPU      "+DevStats.percent(DevStats.cpu)+" · потоков "+DevStats.threads,
                "ОЗУ      "+DevStats.bytes(DevStats.memory)+" · пик "+DevStats.bytes(DevStats.peak),
                "Куча     "+TrafficView.format(rt.totalMemory()-rt.freeMemory())+" · native "+DevStats.bytes(DevStats.nativeHeap),
                "ПЗУ      "+DevStats.bytes(DevStats.storage)+" · свободно "+DevStats.bytes(DevStats.free),
                "──",
                "Профили  "+ServerList.size()+" · "+(ServerList.loading?"загрузка":"готово"),
                "HWID     "+hwid(context),
                "Модель   "+Device.model(),
                "UA       "+Device.userAgent(),
                "MTU      "+Connector.mtu(context.preferences),
                "DNS      "+String.join(" / ",DnsSettings.current(context.preferences)),
                "API      "+BuildConfig.API_URL,
                ServerList.error!=null?ServerList.error:Tunnel.error!=null?Tunnel.error:"Ошибок нет");
    }
}
