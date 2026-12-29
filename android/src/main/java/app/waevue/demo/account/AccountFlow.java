package app.waevue.demo.account;

import app.waevue.demo.BuildConfig;
import app.waevue.demo.MainActivity;
import app.waevue.demo.servers.ServerList;
import app.waevue.demo.servers.ServerRefresh;
import app.waevue.demo.servers.SubscriptionDevice;
import app.waevue.demo.tunnel.Tunnel;
import app.waevue.demo.ui.Submenu;
import android.content.Intent;

/** The way in and out of the account, and its pages. */
public final class AccountFlow {
    private final MainActivity activity;
    private LoginDialog login;
    private AccountSettings settings;

    public AccountFlow(MainActivity activity) { this.activity=activity; }

    /** The state of the account has changed: open the second factor, close what belongs to a former session. */
    public void sync() {
        if (SignIn.challenge!=null && (login==null || !login.showing()) && !activity.isFinishing() && !activity.isDestroyed()) {
            login=new LoginDialog(activity);
            login.show();
        }
        if (login!=null) login.sync();
        if (Account.name==null && settings!=null && settings.showing()) settings.close();
    }

    /** A photo has been chosen. */
    public void picked(int request,Intent data) {
        if (request==AccountSettings.PICK && data!=null && settings!=null) settings.picked(data.getData());
    }

    private boolean editable() {
        if (Tunnel.state == Tunnel.OFF) return true;
        activity.message("Сначала отключите VPN");
        return false;
    }

    public void edit() {
        settings = new AccountSettings(activity);
        settings.show();
    }

    /** HWID of the subscription: on again, or off in the diagnostics. */
    public void device() {
        SubscriptionDevice current=ServerRefresh.device;
        if (current==null || ServerList.loading || !editable()) return;
        boolean enable=!current.allowed(activity);
        if (enable) {
            // HWID is required: turning it back on (after the debug switch) needs no confirmation.
            current.permit(activity,true);
            ServerRefresh.refresh(activity,true);
            return;
        }
        if (!BuildConfig.DEBUG) return;
        Submenu page=new Submenu(activity,enable?"Регистрация устройства":"Отключить HWID?");
        page.note(enable?"Для подписки на "+current.host+" нужен идентификатор устройства. При обновлении отправим HWID для этого аккаунта и название ОС. Устройство может занять место в лимите подписки."
                :"Отправка HWID прекратится. Запись об устройстве останется в личном кабинете.");
        page.action(enable?"Зарегистрировать":"Отключить",() -> {
            if (ServerRefresh.device!=current || ServerList.loading) return;
            current.permit(activity,enable);
            page.close();
            ServerRefresh.refresh(activity,true);
        });
        page.show();
    }

    /** Sign in, or the question before signing out. */
    public void act() {
        if (!editable() || ServerList.loading) return;
        if (Account.name == null) {
            login = new LoginDialog(activity);
            login.show();
        } else {
            Submenu page=new Submenu(activity,"Выйти из аккаунта?");
            page.note("Сессия завершится, а серверы аккаунта будут удалены с устройства.");
            page.action("Выйти",() -> {
                if (ServerList.loading || !editable()) return;
                while (activity.pages.current()!=null && !activity.pages.current().locked) activity.pages.pop();
                SignIn.logout(activity);
            });
            page.show();
        }
    }
}
