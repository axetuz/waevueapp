package app.waevue.demo.dev;

import android.view.Choreographer;

/** Counts the frames of the screen for the statistics monitor. Runs only while it is visible. */
public final class FrameMeter implements Choreographer.FrameCallback {
    /** Frames per second and the longest wait for a frame, in milliseconds, over the last second. */
    int fps, worst;
    private long last, since, longest;
    private int frames;
    private boolean running;

    void start() {
        if (running) return;
        running=true;
        last=since=longest=frames=0;
        Choreographer.getInstance().postFrameCallback(this);
    }

    void stop() {
        running=false;
        Choreographer.getInstance().removeFrameCallback(this);
    }

    @Override public void doFrame(long now) {
        if (!running) return;
        Choreographer.getInstance().postFrameCallback(this);
        if (last==0) { last=since=now; return; }
        frames++;
        longest=Math.max(longest,now-last);
        last=now;
        if (now-since<1_000_000_000L) return;
        fps=(int)Math.round(frames*1e9/(now-since));
        worst=(int)Math.round(longest/1e6);
        since=now;
        longest=frames=0;
    }
}
