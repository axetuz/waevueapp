package app.waevue.demo.dev;

import app.waevue.demo.MainActivity;
import app.waevue.demo.R;
import app.waevue.demo.home.TrafficView;
import app.waevue.demo.tunnel.Tunnel;
import app.waevue.demo.ui.Submenu;
import android.os.SystemClock;
import android.view.*;
import android.widget.*;

/** The floating statistics monitor, line for line as on iOS: core state, frames, live speed, traffic
 *  and ping, load, storage and the last request. There is no separate line for the VPN: on Android
 *  it runs in the process of the app and is part of its numbers. */
public final class DevMonitor extends LinearLayout {
    private final TextView info;
    private final FrameMeter frames=new FrameMeter();
    private final Runnable tick=this::tick;
    private boolean running;
    private float left, top;
    private long lastDown=-1, lastUp, lastAt, downSpeed, upSpeed;

    DevMonitor(MainActivity context,Submenu page,Runnable close) {
        super(context);
        setGravity(Gravity.TOP);
        setBackground(page.rounded(0xf0202226,16));
        setElevation(page.dp(6));
        info=page.label("",11);
        info.setPadding(page.dp(12),page.dp(9),0,page.dp(9));
        info.setGravity(Gravity.START);
        info.setTextColor(Submenu.MINT);
        info.setTypeface(android.graphics.Typeface.MONOSPACE);
        addView(info,page.dp(232),Submenu.WRAP);
        ImageView cross=page.icon(R.drawable.ic_close,Submenu.PAPER);
        cross.setContentDescription("Закрыть монитор");
        cross.setOnClickListener(v -> close.run());
        addView(cross,page.dp(42),page.dp(42));
        int edge=page.dp(30);
        setOnTouchListener((view,event) -> {
            if (event.getActionMasked()==MotionEvent.ACTION_DOWN) {
                left=getX()-event.getRawX();
                top=getY()-event.getRawY();
            } else if (event.getActionMasked()==MotionEvent.ACTION_MOVE) {
                View parent=(View)getParent();
                setX(Math.max(0,Math.min(parent.getWidth()-getWidth(),event.getRawX()+left)));
                setY(Math.max(edge,Math.min(parent.getHeight()-getHeight()-edge,event.getRawY()+top)));
            }
            return true;
        });
    }

    /** Measures only while it can be seen. */
    @Override protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        run(visibility==VISIBLE);
    }

    @Override protected void onDetachedFromWindow() {
        run(false);
        super.onDetachedFromWindow();
    }

    private void run(boolean on) {
        if (on==running) return;
        running=on;
        removeCallbacks(tick);
        if (on) {
            lastDown=-1;
            DevStats.start(getContext());
            frames.start();
            tick();
        } else {
            DevStats.stop();
            frames.stop();
        }
    }

    private void tick() {
        if (!running) return;
        speed();
        info.setText(text());
        postDelayed(tick,DevStats.PERIOD);
    }

    private void speed() {
        long down=Tunnel.traffic(0), up=Tunnel.traffic(1), now=SystemClock.elapsedRealtime();
        boolean known=lastDown>=0 && now>lastAt && down>=lastDown && up>=lastUp;
        downSpeed=known?(down-lastDown)*1000/(now-lastAt):0;
        upSpeed=known?(up-lastUp)*1000/(now-lastAt):0;
        lastDown=down;
        lastUp=up;
        lastAt=now;
    }

    private String text() {
        String[] labels={"OFF","START","ON","BLOCK","STOP","WAIT"};
        HttpLog.Entry last=HttpLog.latest();
        return "DEV · XRAY "+labels[Tunnel.state]+(Tunnel.switching?" ⇄":"")
                +"\nFPS "+frames.fps+" · худший кадр "+frames.worst+" мс"
                +"\n↓ "+TrafficView.format(downSpeed)+"/с  ↑ "+TrafficView.format(upSpeed)+"/с"
                +"\nΣ "+TrafficView.format(Tunnel.total())+" · "+(Tunnel.ping>0?Tunnel.ping+" мс":"-")
                +"\nCPU "+DevStats.percent(DevStats.cpu)+" · ОЗУ "+DevStats.bytes(DevStats.memory)
                +"\nПЗУ "+DevStats.bytes(DevStats.storage)+" · своб. "+DevStats.bytes(DevStats.free)
                +"\nHTTP "+(!HttpLog.enabled?"пауза":last==null?"-":last.summary());
    }
}
