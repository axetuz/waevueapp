package app.waevue.demo.ui;

import app.waevue.demo.MainActivity;
import app.waevue.demo.R;
import android.view.*;
import android.widget.*;

/** A message over the bottom of the screen that opens a page when tapped. System toasts take no taps. */
public final class Notice extends Ui {
    private static final int SHOWN=6000;
    private static Notice current;
    private final View view;
    private final Runnable hide=this::hide;

    private Notice(MainActivity context,String text,Runnable action) {
        super(context);
        LinearLayout box=new LinearLayout(context);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setPadding(dp(18),dp(12),dp(12),dp(12));
        box.setBackground(button(0xff2b2b2e,22));
        box.setElevation(dp(6));
        TextView label=label(text,14);
        label.setGravity(Gravity.START);
        box.addView(label,WRAP,WRAP);
        ImageView arrow=new ImageView(context);
        arrow.setImageResource(R.drawable.ic_arrow);
        arrow.setColorFilter(0xffa6a6ac);
        box.addView(arrow,dp(24),dp(20));
        box.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        box.setOnClickListener(v -> {
            hide();
            action.run();
        });
        view=box;
    }

    public static void show(MainActivity context,String text,Runnable action) {
        if (current!=null) current.remove();
        Notice notice=current=new Notice(context,text,action);
        FrameLayout.LayoutParams lp=new FrameLayout.LayoutParams(WRAP,WRAP,Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL);
        lp.leftMargin=lp.rightMargin=notice.dp(16);
        lp.bottomMargin=context.bottomInset()+notice.dp(96);
        context.addContentView(notice.view,lp);
        if (context.motion.enabled()) {
            notice.view.setAlpha(0);
            notice.view.setTranslationY(notice.dp(28));
            notice.view.animate().alpha(1).translationY(0).setDuration(340).setInterpolator(EASE).start();
        }
        notice.view.postDelayed(notice.hide,SHOWN);
    }

    private void hide() {
        view.removeCallbacks(hide);
        view.setClickable(false);
        if (!context.motion.enabled()) { remove(); return; }
        view.animate().alpha(0).translationY(dp(18)).setDuration(200).setInterpolator(EASE).withEndAction(this::remove).start();
    }

    private void remove() {
        view.removeCallbacks(hide);
        view.animate().cancel();
        if (view.getParent()!=null) ((ViewGroup)view.getParent()).removeView(view);
        if (current==this) current=null;
    }
}
