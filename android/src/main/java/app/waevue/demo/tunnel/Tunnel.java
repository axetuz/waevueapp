package app.waevue.demo.tunnel;

import app.waevue.demo.Engine;
import android.content.*;
import android.net.*;
import android.os.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLongArray;

/** What the VPN is doing now. The service writes it, the screens read it. */
public final class Tunnel {
    private Tunnel() {}

    public static final int OFF = 0, STARTING = 1, RUNNING = 2, BLOCKED = 3, STOPPING = 4;

    /** The rules keep the VPN off in this network. The service stays and connects in a suitable one. */
    public static final int WAITING = 5;

    public static volatile int state;

    public static volatile int slot;

    public static volatile String error;

    public static volatile Runnable observer;

    // The connected server and what the exit reports about itself.
    public static volatile String current, currentCode, exitIp, exitCountry;

    public static volatile int ping = -1;

    public static volatile boolean switching;

    /** WAITING in a suitable network: the connection failed and will be tried again. */
    public static volatile boolean retrying;

    public static final AtomicLongArray base = new AtomicLongArray(2);

    /** Session traffic, kept across server switches. */
    public static long traffic(int index) {
        return state == OFF || state == WAITING ? 0 : base.get(index) + Engine.traffic(index);
    }

    /** The connection is up, a server switch included. Not while it is being set up or closed. */
    public static boolean connected() { return state == RUNNING || state == BLOCKED || (state == STARTING && switching); }

    /** Nothing is changing: servers may be refreshed and measured. */
    public static boolean settled() { return state == OFF || state == WAITING || (state == RUNNING && !switching); }

    public static long total() { return traffic(0) + traffic(1); }

    public static void change(int next) {
        state = next;
        notifyUi();
    }

    static void notifyUi() {
        Runnable listener = observer;
        if (listener != null) listener.run();
    }

    /** Forgets the server and its exit. */
    public static void clear() {
        current = currentCode = exitIp = exitCountry = null;
        ping = -1;
    }

    public static void resetTraffic() {
        base.set(0, 0);
        base.set(1, 0);
    }
}
