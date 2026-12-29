package app.waevue.demo.settings;

import app.waevue.demo.MainActivity;
import app.waevue.demo.TunnelService;
import app.waevue.demo.tunnel.SessionNotification;
import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.provider.Settings;
import android.widget.Toast;
import static app.waevue.demo.tunnel.SessionNotification.ENABLED;

/** The switches of the settings, and the permission that the notification details need. */
public final class NotificationAccess {
    private static final int REQUEST = 10;
    private final MainActivity activity;
    private final SessionNotification notification;

    public NotificationAccess(MainActivity activity) {
        this.activity = activity;
        notification = new SessionNotification(activity);
    }

    public boolean allowed() { return notification.allowed(); }

    /** Saves a switch of the settings. The details in the notification need the permission first. */
    void change(String key, boolean value) {
        if (key.equals(ENABLED) && value && !allowed()) {
            activity.renderSettings();
            if (Build.VERSION.SDK_INT >= 33 &&
                    activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                    && (!activity.preferences.getBoolean("denied", false)
                        || activity.shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS))) {
                activity.requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQUEST);
            } else {
                activity.startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, activity.getPackageName()));
            }
            return;
        }
        activity.preferences.edit().putBoolean(key, value).apply();
        activity.applyMotion();
        TunnelService.updateNotification();
    }

    public void answered(int code, int[] results) {
        if (code != REQUEST) return;
        boolean granted = results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED;
        activity.preferences.edit().putBoolean(ENABLED, granted).putBoolean("denied", !granted).apply();
        if (!granted) Toast.makeText(activity, "Уведомления выключены", Toast.LENGTH_SHORT).show();
        activity.renderSettings();
        TunnelService.updateNotification();
    }
}
