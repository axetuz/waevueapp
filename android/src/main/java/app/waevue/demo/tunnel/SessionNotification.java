package app.waevue.demo.tunnel;

import app.waevue.demo.MainActivity;
import app.waevue.demo.R;
import app.waevue.demo.TunnelService;
import app.waevue.demo.home.TrafficView;
import android.app.*;
import android.content.*;

public final class SessionNotification {
    public static final String ENABLED = "notifications", SERVER = "server_detail",
            TRAFFIC = "traffic_detail", TIMER = "duration_detail";
    private static final String CHANNEL = "session";
    public static final int ID = 1;
    private final Context context;
    private final NotificationManager manager;
    private final SharedPreferences preferences;

    public SessionNotification(Context context) {
        this.context = context;
        preferences = context.getSharedPreferences("settings", Context.MODE_PRIVATE);
        manager = context.getSystemService(NotificationManager.class);
        NotificationChannel channel = new NotificationChannel(CHANNEL, "Состояние подключения",
                NotificationManager.IMPORTANCE_LOW);
        channel.setShowBadge(false);
        manager.createNotificationChannel(channel);
    }

    public boolean allowed() {
        return manager.areNotificationsEnabled()
                && manager.getNotificationChannel(CHANNEL).getImportance() != NotificationManager.IMPORTANCE_NONE;
    }

    public Notification build(int state, boolean switching, String server, long since, long bytes) {
        Intent open = new Intent(context, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        Intent stop = new Intent(context, TunnelService.class).setAction(TunnelService.STOP);
        boolean details = preferences.getBoolean(ENABLED, false);
        String title = state == Tunnel.RUNNING ? "Туннель Xray запущен"
                : state == Tunnel.BLOCKED ? "Ошибка Xray · Трафик заблокирован"
                : state == Tunnel.WAITING ? "VPN ждёт подходящую сеть"
                : switching ? "Смена сервера · Трафик заблокирован" : "Запуск Xray…";
        String text = details && preferences.getBoolean(SERVER, true) && server != null ? server : "Waevue VPN";
        if (details && preferences.getBoolean(TRAFFIC, false)) text += " · " + TrafficView.format(bytes);
        Notification.Builder builder = new Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.notification)
                .setContentTitle(title).setContentText(text)
                .setContentIntent(PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_IMMUTABLE))
                .addAction(new Notification.Action.Builder(android.R.drawable.ic_delete, "Отключить",
                        PendingIntent.getService(context, 1, stop, PendingIntent.FLAG_IMMUTABLE)).build())
                .setVisibility(Notification.VISIBILITY_SECRET)
                .setCategory(Notification.CATEGORY_SERVICE)
                .setOngoing(true).setOnlyAlertOnce(true).setShowWhen(false);
        if (since != 0 && details && preferences.getBoolean(TIMER, true)) {
            builder.setWhen(since).setShowWhen(true).setUsesChronometer(true);
        }
        return builder.build();
    }
}
