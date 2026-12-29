package app.waevue.demo.account;

import app.waevue.demo.tunnel.Tunnel;
import android.content.*;
import android.os.*;
import org.json.*;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;

/** Traffic of the subscription: the numbers of the server plus this session. */
public final class SubscriptionUsage {
    private SubscriptionUsage() {}

    public static String text;

    // Subscription traffic from the API and the session traffic at that moment.
    public static volatile long usedBytes=-1, limitBytes=-1, usageBase;

    public static void update(SubscriptionPlan profile) {
        usedBytes=profile.used;
        limitBytes=profile.limit;
        usageBase=Tunnel.total();
    }

    public static void clear() {
        text=null;
        usedBytes=limitBytes=-1;
    }

    /** Spent subscription traffic, including what this session added since the last update. */
    public static long spent() {
        long used=usedBytes;
        if (used<0) return -1;
        return used+Math.max(0,Tunnel.total()-usageBase);
    }
}
