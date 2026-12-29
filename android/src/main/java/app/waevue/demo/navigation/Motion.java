package app.waevue.demo.navigation;

import app.waevue.demo.MainActivity;
import android.animation.ValueAnimator;
import android.content.Context;
import android.os.PowerManager;

/** Whether the app may animate: the setting of the app, of Android and the battery saver. */
public final class Motion {
    private final MainActivity activity;
    private boolean saving, enabled;

    public Motion(MainActivity activity) { this.activity=activity; }

    public boolean enabled() { return enabled; }

    /** The battery saver is on. */
    public boolean saving() { return saving; }

    /** Returns whether the answer has changed. */
    public boolean read() {
        boolean previous=enabled;
        saving=((PowerManager)activity.getSystemService(Context.POWER_SERVICE)).isPowerSaveMode();
        enabled=!saving && activity.preferences.getBoolean("motion",true) && ValueAnimator.areAnimatorsEnabled();
        return previous!=enabled;
    }
}
