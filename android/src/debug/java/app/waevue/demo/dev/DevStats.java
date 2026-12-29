package app.waevue.demo.dev;

import app.waevue.demo.home.TrafficView;
import android.content.Context;
import android.os.*;
import java.io.*;

/** Load of the app process for the dev diagnostics: CPU, memory, threads and storage.
 *  On Android the VPN service runs in the same process, so this includes the core.
 *  Measured on a worker, only while something shows the numbers: reading the memory of a process
 *  takes long enough to drop frames. */
public final class DevStats {
    static final int PERIOD=1500;
    static volatile double cpu;
    public static volatile long memory=-1, peak, nativeHeap=-1, storage=-1, free=-1;
    static volatile int threads=-1;
    private static long lastCpu, lastWall, lastStorage;
    private static int users;
    private static HandlerThread thread;
    private static Handler worker;

    /** Views that show the numbers call start when they appear and stop when they go. */
    static synchronized void start(Context context) {
        if (users++>0) return;
        Context app=context.getApplicationContext();
        thread=new HandlerThread("dev-stats",android.os.Process.THREAD_PRIORITY_BACKGROUND);
        thread.start();
        Handler handler=worker=new Handler(thread.getLooper());
        handler.post(new Runnable() {
            public void run() {
                sample(app);
                handler.postDelayed(this,PERIOD);
            }
        });
    }

    static synchronized void stop() {
        if (users==0 || --users>0) return;
        worker.removeCallbacksAndMessages(null);
        thread.quit();
    }

    private static synchronized void load() {
        long now=SystemClock.elapsedRealtime(), time=android.os.Process.getElapsedCpuTime();
        // Percent of one core: 200 % is two cores busy.
        if (lastWall>0 && now-lastWall>200) cpu=Math.max(0,(time-lastCpu)*100.0/(now-lastWall));
        lastCpu=time;
        lastWall=now;
    }

    private static void sample(Context context) {
        load();
        // Proportional set size: the app's share of RAM, as the system's memory settings show it.
        memory=Debug.getPss()*1024L;
        peak=Math.max(peak,memory);
        nativeHeap=Debug.getNativeHeapAllocatedSize();
        threads=countThreads();
        long now=SystemClock.elapsedRealtime();
        if (storage>=0 && now-lastStorage<20000) return;
        lastStorage=now;
        File data=context.getFilesDir().getParentFile(), cache=context.getCacheDir();
        storage=size(data)+(cache.getParentFile().equals(data)?0:size(cache));
        free=new StatFs(context.getFilesDir().getAbsolutePath()).getAvailableBytes();
    }

    private static int countThreads() {
        try (BufferedReader in=new BufferedReader(new FileReader("/proc/self/status"))) {
            for (String line; (line=in.readLine())!=null;)
                if (line.startsWith("Threads:")) return Integer.parseInt(line.substring(8).trim());
        } catch (Exception ignored) {}
        return -1;
    }

    private static long size(File file) {
        if (file==null) return 0;
        if (file.isFile()) return file.length();
        long total=0;
        File[] list=file.listFiles();
        if (list!=null) for (File f:list) total+=size(f);
        return total;
    }

    static String percent(double value) { return Math.round(value)+" %"; }

    static String bytes(long value) { return value<0?"…":TrafficView.format(value); }
}
