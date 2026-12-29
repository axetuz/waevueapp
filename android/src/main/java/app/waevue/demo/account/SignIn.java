package app.waevue.demo.account;

import app.waevue.demo.BuildConfig;
import app.waevue.demo.dev.HttpLog;
import app.waevue.demo.network.ApiFailure;
import app.waevue.demo.network.RefreshFailure;
import app.waevue.demo.servers.ServerList;
import app.waevue.demo.servers.ServerRefresh;
import app.waevue.demo.servers.ServerStore;
import app.waevue.demo.servers.SubscriptionDevice;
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

/** Signing in, the second factor, signing out and the end of a session. */
public final class SignIn {
    private SignIn() {}

    public static boolean authenticating;

    public static SignInChallenge challenge;

    private static final Runnable expireFactor = new Runnable() {
        @Override public void run() {
            if (challenge==null) return;
            if (authenticating) Work.main.postDelayed(this,1000);
            else cancelFactor("Время подтверждения истекло. Войдите снова.");
        }
    };

    public static String authMessage;

    public static void login(Context context, String login, String password) {
        authenticate(context,login,password,null);
    }

    static void confirm(Context context, String method, String code) {
        if (challenge!=null) authenticate(context,null,code,method);
    }

    static void cancelFactor(String message) {
        if (challenge==null || authenticating) return;
        Work.main.removeCallbacks(expireFactor);
        challenge = null;

        authMessage = message;
        Work.worker.execute(Account.api::cancelChallenge);
        ServerList.notifyUi();
    }

    private static void authenticate(Context context, String login, String secret, String method) {
        if (ServerList.loading || Tunnel.state!=Tunnel.OFF || Account.name!=null) return;
        Context c = context.getApplicationContext();
        ServerList.loading = authenticating = true;
        authMessage = ServerList.error = null;
        ServerList.notifyUi();
        Work.worker.execute(() -> {
            try {
                Session session = method == null ? Account.api.signIn(login,secret) : Account.api.verifyCode(method,secret);
                // The server has accepted the code and spent the challenge: a failure from here on is local.
                try {
                    clearAccount(c);
                    session.store(c,Session.SLOT);
                } catch (Exception local) { throw new RefreshFailure.Store(local); }
                Work.main.post(() -> {
                    Work.main.removeCallbacks(expireFactor);
                    challenge = null;

                    ServerList.resetSelection(c);
                    Account.name = session.label;
                    authenticating = false;
                    ServerList.notifyUi();
                });
                ServerRefresh.refreshAccount(c,session);
            } catch (SignInChallenge next) {
                Work.main.post(() -> {
                    ServerList.loading = authenticating = false;
                    challenge = next;

                    Work.main.removeCallbacks(expireFactor);
                    Work.main.postDelayed(expireFactor,Math.max(0,next.deadline-SystemClock.elapsedRealtime()));
                    ServerList.notifyUi();
                });
            } catch (RefreshFailure.Store local) {
                Work.main.post(() -> {
                    Work.main.removeCallbacks(expireFactor);
                    challenge = null;
                    ServerList.loading = authenticating = false;
                    authMessage = "Вход подтверждён, но Android не дал сохранить сессию на устройстве. Войдите снова.";
                    ServerList.notifyUi();
                });
            } catch (Exception failure) {
                int status = failure instanceof ApiFailure ? ((ApiFailure)failure).status : 0;
                Work.main.post(() -> {
                    ServerList.loading = authenticating = false;
                    String code = failure instanceof ApiFailure ? ((ApiFailure)failure).code : "";
                    if (method!=null) {
                        if (status==429 || "TOO_MANY_ATTEMPTS".equals(code)) {
                            cancelFactor(status==429 ? "Лимит попыток. Попробуйте через 15 минут."
                                    : "Попытки исчерпаны. Войдите снова.");
                            return;
                        }
                        if (status==403 || "CHALLENGE_EXPIRED".equals(code) || "USER_NOT_FOUND".equals(code)
                                || failure instanceof JSONException) {
                            cancelFactor(status==403 ? "Аккаунт заблокирован." : "Подтверждение истекло. Войдите снова.");
                            return;
                        }
                        authMessage = "INVALID_CODE".equals(code) ? "Неверный код. Попробуйте ещё раз."
                                : "Не удалось проверить код. Повторите попытку.";
                        ServerList.notifyUi();
                        return;
                    }
                    authMessage = status==401 || status==400 ? "Проверьте логин и пароль"
                            : status==429 ? "Слишком много попыток. Попробуйте позже"
                            : status==403 ? "Аккаунт заблокирован"
                            : "Войти не удалось. Проверьте соединение и повторите попытку";
                    ServerList.notifyUi();
                });
            }
        });
    }

    private static void clearAccount(Context c) throws IOException {
        for (int file : new int[]{ServerStore.ACCOUNT_CACHE,Session.SLOT}) {
            if (Profiles.exists(c,file) && !Profiles.remove(c,file)) throw new IOException();
        }
    }

    static void logout(Context context) {
        if (ServerList.loading || Tunnel.state!=Tunnel.OFF) return;
        Context c = context.getApplicationContext();
        ServerList.loading = authenticating = true;
        authMessage = ServerList.error = null;
        ServerList.notifyUi();
        Work.worker.execute(() -> {
            boolean revoked = false;
            try {
                Session session = Session.read(c,Session.SLOT);
                if (session!=null) Account.api.signOut(session);
                revoked = true;
            } catch (ApiFailure e) { revoked = e.status==401; }
            catch (Exception ignored) {}
            endSession(c,revoked ? null : "Вы вышли на устройстве. Сервер не подтвердил завершение сессии.");
        });
    }

    public static void endSession(Context c, String reason) {
        if (BuildConfig.DEBUG) HttpLog.capture(false);
        try { clearAccount(c); }
        catch (IOException failed) {
            Work.main.post(() -> {
                ServerList.loading = authenticating = false;
                authMessage = "Не удалось очистить данные сессии";
                ServerList.notifyUi();
            });
            return;
        }
        Work.main.post(() -> {
            Account.name = null;
            Account.dashboard = null;
            ServerRefresh.device = null;
            ServerRefresh.registrationRequired = false;
            c.getSharedPreferences("settings",0).edit().remove(SubscriptionDevice.KEY).apply();
            ServerStore.accountCountries = null;
            ServerList.resetSelection(c);
            ServerList.loading = authenticating = false;
            authMessage = reason;
            ServerList.notifyUi();
            ServerRefresh.refresh(c,true);
        });
    }
}
