package app.waevue.demo.storage;

import android.content.*;
import android.os.*;
import org.json.*;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;

/** The one background queue of the account and the server list, and the way back to the main thread. */
public final class Work {
    private Work() {}

    public static final ExecutorService worker = Executors.newSingleThreadExecutor();

    public static final Handler main = new Handler(Looper.getMainLooper());
}
