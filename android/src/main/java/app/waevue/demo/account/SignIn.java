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
import java.util.function.Consumer;

/** Signing in, the second factor, a new account, signing out and the end of a session. */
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
        authenticate(context,() -> Account.api.signIn(login,password),() -> {},SignIn::passwordFailed);
    }

    static void confirm(Context context, String method, String code) {
        if (challenge!=null) authenticate(context,() -> Account.api.verifyCode(method,code),() -> {},SignIn::codeFailed);
    }

    /** Creates the account with the code from the mail and signs it in. Returns false when the app is busy
     *  and nothing was sent. Otherwise one of the two is called on the main thread: created before the
     *  screens learn about the account, failed when the server refused or did not answer. */
    static boolean register(Context context,String email,String code,String username,String password,String referredBy,
                            Runnable created,Consumer<Exception> failed) {
        return authenticate(context,() -> Account.api.confirmSignUp(email,code,username,password,referredBy),created,failed);
    }

    static void cancelFactor(String message) {
        if (challenge==null || authenticating) return;
        Work.main.removeCallbacks(expireFactor);
        challenge = null;

        authMessage = message;
        Work.worker.execute(Account.api::cancelChallenge);
        ServerList.notifyUi();
    }

    private interface Request { Session send() throws Exception; }

    private static boolean authenticate(Context context, Request request, Runnable accepted, Consumer<Exception> failed) {
        if (ServerList.loading || Tunnel.state!=Tunnel.OFF || Account.name!=null) return false;
        Context c = context.getApplicationContext();
        ServerList.loading = authenticating = true;
        authMessage = ServerList.error = null;
        ServerList.notifyUi();
        Work.worker.execute(() -> {
            try {
                Session session = request.send();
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
                    accepted.run();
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
                    accepted.run();
                    ServerList.notifyUi();
                });
            } catch (Exception failure) {
                Work.main.post(() -> {
                    ServerList.loading = authenticating = false;
                    failed.accept(failure);
                    ServerList.notifyUi();
                });
            }
        });
        return true;
    }

    private static void passwordFailed(Exception failure) {
        int status = failure instanceof ApiFailure ? ((ApiFailure)failure).status : 0;
        authMessage = status==401 || status==400 ? "Проверьте логин и пароль"
                : status==429 ? "Слишком много попыток. Попробуйте позже"
                : status==403 ? "Аккаунт заблокирован"
                : "Войти не удалось. Проверьте соединение и повторите попытку";
    }

    private static void codeFailed(Exception failure) {
        int status = failure instanceof ApiFailure ? ((ApiFailure)failure).status : 0;
        String code = failure instanceof ApiFailure ? ((ApiFailure)failure).code : "";
        if (status==429 || "TOO_MANY_ATTEMPTS".equals(code)) {
            cancelFactor(status==429 ? "Лимит попыток. Попробуйте через 15 минут."
                    : "Попытки исчерпаны. Войдите снова.");
        } else if (status==403 || "CHALLENGE_EXPIRED".equals(code) || "USER_NOT_FOUND".equals(code)
                || failure instanceof JSONException) {
            cancelFactor(status==403 ? "Аккаунт заблокирован." : "Подтверждение истекло. Войдите снова.");
        } else authMessage = "INVALID_CODE".equals(code) ? "Неверный код. Попробуйте ещё раз."
                : "Не удалось проверить код. Повторите попытку.";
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
