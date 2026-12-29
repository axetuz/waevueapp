package app.waevue.demo.network;

import android.content.Context;
import android.net.ConnectivityManager;
import android.system.*;
import java.io.*;
import java.net.*;
import java.security.GeneralSecurityException;
import javax.net.ssl.SSLException;
import org.json.JSONException;

/** The cause of a failed refresh in words, so that "try again" is not all the user sees.
 *  The same texts as RefreshFailure.swift. */
public final class RefreshFailure {
    private RefreshFailure() {}

    /** The subscription server answered a download with this status. */
    public static final class Status extends IOException {
        final int status;
        public Status(int status) { super(Integer.toString(status)); this.status=status; }
        /** The link itself no longer works. */
        public boolean revoked() { return status==401 || status==403 || status==404 || status==410; }
    }

    /** The subscription server answered with a web page (a firewall's browser check), not profiles. */
    public static final class Challenge extends IOException {}

    /** The data arrived but was not saved on the device. */
    public static final class Store extends IOException {
        public Store(Exception cause) { super(cause); }
    }

    public static String message(ApiFailure failure) {
        if (failure.status==424) return "Подписка вернула заглушку. Проверьте серверы в кабинете.";
        if ("NO_MATCH".equals(failure.code)) return "Флаги серверов не совпадают с разрешёнными странами";
        if ("NO_PROFILES".equals(failure.code)) return "В подписке нет профилей Xray";
        switch (failure.status) {
            case 422: return "Страны совпали, но Xray отклонил конфигурации";
            case 409: return "Нет доступных стран";
            case 404: return "Подписка не найдена";
            case 410: return "Подписка неактивна";
            case 403: return "Доступ к подписке закрыт";
            default: return "Сервис Waevue недоступен";
        }
    }

    public static String message(Context context,Throwable failure) {
        if (failure instanceof Status) return status((Status)failure);
        if (failure instanceof Challenge)
            return "Сервер подписки не пропускает клиент Waevue: его защита просит проверку браузера. На сервере нужно разрешить User-Agent «Waevue/».";
        if (failure instanceof Store) return "Не удалось сохранить серверы на устройстве";
        if (failure instanceof GeneralSecurityException)
            return "Android не дал доступ к хранилищу ключей. Разблокируйте телефон и повторите.";
        // Plain exceptions without a text are our own checks of the answer: its size, address or format.
        if (failure instanceof JSONException || (failure.getClass()==IOException.class && failure.getMessage()==null))
            return "Сервер подписки прислал неверный ответ";
        if (failure instanceof IOException) return network(context,(IOException)failure);
        return "Не удалось обновить подписку ("+failure.getClass().getSimpleName()+"). Повторите попытку.";
    }

    private static String status(Status failure) {
        if (failure.revoked()) return "Ссылка подписки недоступна";
        if (failure.status==429) return "Сервер подписки ограничил запросы (429). Повторите позже.";
        return "Сервер подписки ответил ошибкой "+failure.status+". Повторите попытку.";
    }

    private static String network(Context context,IOException failure) {
        if (offline(context,failure)) return "Нет подключения к интернету";
        if (failure instanceof SocketTimeoutException) return "Сервер подписки не ответил вовремя. Повторите попытку.";
        if (failure instanceof UnknownHostException) return "Адрес сервера подписки не найден (DNS)";
        if (failure instanceof SSLException) return "Не удалось установить защищённое соединение с сервером подписки";
        if (failure instanceof ConnectException) return "Сервер подписки не принимает соединения";
        return "Ошибка сети при загрузке подписки ("+failure.getClass().getSimpleName()+")";
    }

    private static boolean offline(Context context,IOException failure) {
        if (context.getSystemService(ConnectivityManager.class).getActiveNetwork()==null) return true;
        for (Throwable cause=failure;cause!=null;cause=cause.getCause())
            if (cause instanceof ErrnoException && ((ErrnoException)cause).errno==OsConstants.ENETUNREACH) return true;
        return false;
    }
}
