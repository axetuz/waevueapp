package app.waevue.demo.network;

import app.waevue.demo.BuildConfig;
import android.os.Build;

/** How the app introduces itself: its own User-Agent with the system and the device model,
 *  e.g. "Waevue/1.8.0 (Android 15; Google Pixel 8)". The subscription also gets the model in x-device-model. */
public final class Device {
    private Device() {}

    public static String model() {
        String maker=Build.MANUFACTURER==null?"":Build.MANUFACTURER.trim();
        String model=Build.MODEL==null?"":Build.MODEL.trim();
        if (!maker.isEmpty() && !model.toLowerCase().startsWith(maker.toLowerCase()))
            model=Character.toUpperCase(maker.charAt(0))+maker.substring(1)+" "+model;
        String clean=ascii(model);
        return clean.isEmpty()?"Android":clean;
    }

    public static String userAgent() {
        return ascii("Waevue/"+BuildConfig.VERSION_NAME+" (Android "+Build.VERSION.RELEASE+"; "+model()+")");
    }

    /** Header values must stay printable ASCII. */
    public static String ascii(String text) {
        StringBuilder out=new StringBuilder();
        for (char ch:(text==null?"":text).toCharArray()) if (ch>=0x20 && ch<0x7f) out.append(ch);
        return out.toString().trim();
    }
}
