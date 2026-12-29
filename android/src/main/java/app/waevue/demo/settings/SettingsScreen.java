package app.waevue.demo.settings;

import app.waevue.demo.BuildConfig;
import app.waevue.demo.MainActivity;
import app.waevue.demo.R;
import app.waevue.demo.TunnelService;
import app.waevue.demo.account.Account;
import app.waevue.demo.dev.DevPanel;
import app.waevue.demo.network.NetCheck;
import app.waevue.demo.routing.Routes;
import app.waevue.demo.routing.AppsPage;
import app.waevue.demo.routing.SitesPage;
import app.waevue.demo.servers.AutoSelect;
import app.waevue.demo.servers.Pings;
import app.waevue.demo.servers.ServerList;
import app.waevue.demo.servers.ServerRefresh;
import app.waevue.demo.tunnel.Connector;
import app.waevue.demo.tunnel.Ipv6;
import app.waevue.demo.tunnel.OnDemand;
import app.waevue.demo.tunnel.Tunnel;
import app.waevue.demo.ui.Submenu;
import app.waevue.demo.updates.UpdateCheck;
import android.content.*;
import android.view.*;
import android.widget.*;
import static app.waevue.demo.tunnel.SessionNotification.*;

public final class SettingsScreen extends Submenu {
    private Switch auto,motion,details;
    private LinearLayout options;
    private TextView motionNote;
    private final SharedPreferences prefs;
    private boolean signedIn,needsDevice;

    public SettingsScreen(MainActivity context) {
        super(context,"Настройки");
        prefs=context.preferences;
        onVisible=this::build;
        build();
    }

    private void build() {
        body.removeAllViews();
        signedIn=Account.name!=null;
        needsDevice=ServerRefresh.registrationRequired;
        LinearLayout account=group();
        if (signedIn) {
            link(account,R.drawable.profile,"Настройки аккаунта","Имя, никнейм и фото",context.account::edit);
            if (ServerRefresh.registrationRequired) link(account,R.drawable.ic_shield,"Включить HWID","Отключён в диагностике",context.account::device);
        } else {
            link(account,R.drawable.ic_login,"Вход в Waevue",null,context.account::act);
        }
        heading("Подключение");
        LinearLayout connection=group();
        auto=toggle(connection,R.drawable.ic_spark,"Автоподключение","Строка вверху списка стран",prefs.getBoolean(ServerList.AUTO,true),context.connection::automatic);
        link(connection,R.drawable.servers,"Автообновление серверов",ServerRefresh.UPDATES[Math.max(0,Math.min(3,prefs.getInt(ServerRefresh.UPDATE,1)))],this::updates);
        LinearLayout ping=row(connection,R.drawable.ic_chart,"Способ пинга",AutoSelect.PINGS[AutoSelect.pingMode(prefs)],icon(R.drawable.ic_arrow,MUTED),null);
        ping.setOnClickListener(view -> pingMode((TextView)((LinearLayout)ping.getChildAt(1)).getChildAt(1)));
        pressFeedback(ping);
        link(connection,R.drawable.ic_tune,"Xray","MTU и журнал",this::xray);
        link(connection,R.drawable.ic_globe,"DNS",String.join(" · ",DnsSettings.current(prefs)),() -> new DnsSettings(context).show());
        LinearLayout v6=row(connection,R.drawable.ic_globe,"IPv6",Ipv6.summary(context,prefs),icon(R.drawable.ic_arrow,MUTED),null);
        v6.setOnClickListener(view -> ipv6((TextView)((LinearLayout)v6.getChildAt(1)).getChildAt(1)));
        pressFeedback(v6);
        note("Автоподключение выбирает сервер с наименьшим пингом выбранным способом и проверяет его через прокси. Страну можно сменить без отключения: туннель остаётся, и на время смены трафик блокируется.");
        heading("Маршрутизация");
        LinearLayout routing=group();
        link(routing,R.drawable.ic_apps,"Приложения",Routes.MODES[prefs.getInt("appMode",0)],() -> new AppsPage(context).show());
        link(routing,R.drawable.ic_globe,"Сайты и IP-адреса",Routes.summary(prefs),() -> new SitesPage(context).show());
        link(routing,R.drawable.ic_shield,"Системная защита","Постоянная VPN и блокировка",() ->
                context.startActivity(new Intent(android.provider.Settings.ACTION_VPN_SETTINGS)));
        link(routing,R.drawable.servers,"Правила On Demand",OnDemand.read(prefs).summary(),() -> new OnDemandSettings(context).show());
        heading("Приложение");
        LinearLayout app=group();
        motion=toggle(app,R.drawable.ic_spark,"Анимации",null,prefs.getBoolean("motion",true),value -> context.notifications.change("motion",value));
        link(app,R.drawable.ic_bell,"Уведомления",null,this::notifications);
        link(app,R.drawable.download,"Обновление приложения",UpdateCheck.summary(),() -> UpdateCheck.open(context));
        Switch[] check=new Switch[1];
        check[0]=toggle(app,R.drawable.ic_globe,"Проверка доступности сети","Добровольно, напрямую через ваш интернет",
                NetCheck.enabled(prefs),value -> netCheck(check[0],value));
        motionNote=note("");
        if (BuildConfig.DEBUG) {
            LinearLayout dev=group();
            link(dev,R.drawable.ic_tune,"Диагностика","Debug-сборка",() -> DevPanel.open(context));
            gap(10);
        }
        if (signedIn) {
            TextView exit=action("Выйти из аккаунта",context.account::act);
            exit.setBackground(button(PANEL,16));
            exit.setTextColor(RED);
        }
        note("Waevue "+BuildConfig.VERSION_NAME+"   ·   Xray 26.11.9");
    }

    private void notifications() {
        Submenu page=new Submenu(context,"Уведомления");
        details=page.toggle(page.group(),R.drawable.ic_bell,"Детали подключения",null,
                prefs.getBoolean(ENABLED,false),value -> context.notifications.change(ENABLED,value));
        page.note("Служебное уведомление Android останется, пока работает VPN.");
        options=page.group();
        String[] keys={SERVER,TRAFFIC,TIMER}, labels={"Название сервера","Трафик за сеанс","Время подключения"};
        for (int i=0;i<keys.length;i++) {
            String key=keys[i];
            page.toggle(options,0,labels[i],null,prefs.getBoolean(key,i!=1),value -> context.notifications.change(key,value));
        }
        page.onClose=() -> {details=null; options=null;};
        page.show();
        context.renderSettings();
    }

    private void updates() {
        Submenu page=new Submenu(context,"Автообновление серверов");
        page.choices(ServerRefresh.UPDATES,Math.max(0,Math.min(3,prefs.getInt(ServerRefresh.UPDATE,1))),
                index -> prefs.edit().putInt(ServerRefresh.UPDATE,index).apply());
        page.note("Список серверов обновляется, пока открыто приложение или работает VPN. Во время сеанса загрузка идёт через туннель, а новый список применяется при смене страны или следующем подключении.");
        page.show();
    }

    // Off by default. Turning it on needs the agreement; leaving the page without it keeps it off.
    private void netCheck(Switch toggle,boolean value) {
        if (!value) { NetCheck.disable(prefs); return; }
        toggle.setChecked(false);
        Submenu page=new Submenu(context,"Проверка доступности сети");
        page.note(NetCheck.AGREEMENT);
        page.action("Согласен, участвовать",() -> {
            NetCheck.accept(prefs);
            toggle.setChecked(true);
            page.close();
            NetCheck.maybeRun(context);
        });
        page.show();
    }

    private void pingMode(TextView subtitle) {
        Submenu page=new Submenu(context,"Способ пинга");
        TextView[] note=new TextView[1];
        page.choices(AutoSelect.PINGS,AutoSelect.pingMode(prefs),index -> {
            prefs.edit().putInt(AutoSelect.PING,index).apply();
            Pings.times.clear();
            note[0].setText(AutoSelect.PING_NOTES[index]);
        });
        note[0]=page.note(AutoSelect.PING_NOTES[AutoSelect.pingMode(prefs)]);
        page.note("Способ применяется к кнопке «Измерить пинг» и к автоподключению. При автоподключении сервер с лучшим прямым пингом всё равно проверяется через прокси.");
        page.onClose=() -> subtitle.setText(AutoSelect.PINGS[AutoSelect.pingMode(prefs)]);
        page.show();
    }

    private void ipv6(TextView subtitle) {
        Submenu page=new Submenu(context,"IPv6");
        page.choices(Ipv6.MODES,Ipv6.mode(prefs),index -> {
            if (index==Ipv6.mode(prefs)) return;
            prefs.edit().putInt(Ipv6.MODE,index).apply();
            Ipv6.forget(prefs);
            // Rebuild the tunnel right away; traffic stays blocked while it switches.
            Boolean live=TunnelService.ipv6Live();
            if (live!=null && live!=Ipv6.enabled(context,prefs,Tunnel.current)) TunnelService.reconnect();
        });
        page.note("Автоматически: IPv6 включается, только если он есть в вашей сети и работает через выбранный сервер. Это проверяется после подключения. Если сервер не отвечает по IPv6, туннель пересобирается без него. Без IPv6 приложения сразу переходят на IPv4 и не ждут таймаутов.");
        page.onClose=() -> subtitle.setText(Ipv6.summary(context,prefs));
        page.show();
    }

    private void xray() {
        Submenu page=new Submenu(context,"Настройки Xray");
        LinearLayout xray=page.group();
        page.link(xray,R.drawable.ic_chart,"Журнал Xray",XrayLog.summary(prefs),context::openLog);
        page.heading("MTU туннеля");
        String[] sizes={"1280","1360","1400","1420","1500"};
        int selected=java.util.Arrays.asList(sizes).indexOf(Integer.toString(Connector.mtu(prefs)));
        page.choices(sizes,selected,index -> prefs.edit().putInt("mtu",Integer.parseInt(sizes[index])).apply());
        page.note("По умолчанию 1400. Изменения применятся при следующем подключении.");
        page.show();
    }

    public void render(boolean powerSave,boolean allowed) {
        if ((signedIn!=(Account.name!=null) || needsDevice!=ServerRefresh.registrationRequired) && context.pages.current()==this) build();
        auto.setChecked(prefs.getBoolean("autoServer",true));
        motion.setChecked(prefs.getBoolean("motion",true));
        motionNote.setText(powerSave?"Анимации приостановлены для экономии энергии.":"При энергосбережении анимации отключаются автоматически.");
        if (details!=null) {
            boolean enabled=allowed && prefs.getBoolean(ENABLED,false);
            details.setChecked(enabled);
            options.setVisibility(enabled?View.VISIBLE:View.GONE);
        }
    }
}
