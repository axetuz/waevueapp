package app.waevue.demo.home;

import app.waevue.demo.MainActivity;
import app.waevue.demo.R;
import app.waevue.demo.account.SubscriptionUsage;
import app.waevue.demo.ui.Ui;
import android.graphics.*;
import android.view.*;
import android.widget.*;
import java.util.Locale;

public final class TrafficView extends Ui {
    private final TextView[] values=new TextView[3];
    private final long[] last={-1,-1,-1};
    private final String[] names={"Получено","Всего","Отправлено"};
    private UsageBar bar;
    private LinearLayout stats;
    private boolean shown;

    public static String format(long bytes) {
        if (bytes < 1024) return bytes + " Б";
        if (bytes < 1048576) return bytes / 1024 + " КБ";
        if (bytes < 1073741824) return String.format(Locale.getDefault(), "%.1f МБ", bytes / 1048576d);
        return String.format(Locale.getDefault(), "%.2f ГБ", bytes / 1073741824d);
    }

    private void set(int index,long amount) {
        if (last[index]==amount) return;
        last[index]=amount;
        String display=format(amount);
        values[index].setText(display);
        values[index].setContentDescription(names[index]+" "+display);
    }

    /** Session counters and the subscription balance above them. */
    public void update(long down,long up) {
        // While the counters fade out they keep the last numbers.
        if (shown) {
            set(0,down);
            set(1,down+up);
            set(2,up);
        }
        long used=SubscriptionUsage.spent(), limit=SubscriptionUsage.limitBytes;
        String text;
        float fill;
        if (used>=0 && limit>0) {
            long left=Math.max(0,limit-used);
            text="осталось "+format(left)+" из "+format(limit);
            fill=(float)left/limit;
        } else if (used>=0) {
            text="израсходовано "+format(used)+(limit==0?" · безлимит":"");
            fill=limit==0?1:0;
        } else {
            text="за сеанс "+format(down+up);
            fill=0;
        }
        bar.set(text,fill);
    }

    /** Shows the counters while the connection is up: they rise into place one after another, and fade
     *  out together. Hidden views take no space, so the block above stays in the middle of the screen.
     *  before: called right before the layout changes, to let the block move. */
    void reveal(boolean connected,boolean animate,Runnable before) {
        // Without subscription data and a session there is nothing to show.
        int balance=SubscriptionUsage.spent()<0 && !connected?View.GONE:View.VISIBLE;
        if (connected==shown) {
            if (bar.getVisibility()!=balance && stats.getVisibility()!=View.VISIBLE) bar.setVisibility(balance);
            if (!animate && !connected) hide(balance);
            return;
        }
        shown=connected;
        stats.animate().cancel();
        stats.setAlpha(1);
        if (connected) {
            before.run();
            bar.setVisibility(balance);
            stats.setVisibility(View.VISIBLE);
            for (int i=0;i<stats.getChildCount();i++) {
                View item=stats.getChildAt(i);
                item.animate().cancel();
                item.setAlpha(animate?0:1);
                item.setTranslationY(animate?dp(12):0);
                if (animate) item.animate().alpha(1).translationY(0).setStartDelay(150+80*i).setDuration(450).setInterpolator(EASE).start();
            }
        } else if (!animate) hide(balance);
        else stats.animate().alpha(0).setDuration(220).withEndAction(() -> {
            if (shown) return;
            before.run();
            hide(SubscriptionUsage.spent()<0?View.GONE:View.VISIBLE);
        }).start();
    }

    private void hide(int balance) {
        stats.setVisibility(View.GONE);
        bar.setVisibility(balance);
    }

    void resetMotion() {
        stats.animate().cancel();
        stats.setAlpha(1);
        for (int i=0;i<stats.getChildCount();i++) {
            View item=stats.getChildAt(i);
            item.animate().cancel();
            item.setAlpha(1);
            item.setTranslationY(0);
        }
        if (!shown) hide(SubscriptionUsage.spent()<0?View.GONE:View.VISIBLE);
    }

    TrafficView(MainActivity context) { super(context); }

    View create() {
        LinearLayout page=column();
        bar=new UsageBar(context);
        page.addView(bar,dp(266),dp(35));
        stats=new LinearLayout(context);
        stats.setGravity(Gravity.CENTER);
        int[] icons={R.drawable.download,R.drawable.total,R.drawable.upload};
        for (int i=0;i<icons.length;i++) {
            LinearLayout pair=new LinearLayout(context);
            pair.setGravity(Gravity.CENTER);
            ImageView image=new ImageView(context);
            image.setImageResource(icons[i]);
            image.setColorFilter(PAPER);
            image.setScaleType(ImageView.ScaleType.FIT_CENTER);
            pair.addView(image,dp(17),dp(17));
            TextView value=values[i]=label("0 Б",13);
            value.setTypeface(Typeface.DEFAULT_BOLD);
            value.setPadding(dp(4),0,0,0);
            value.setSingleLine(true);
            value.setAutoSizeTextTypeUniformWithConfiguration(9,13,1,android.util.TypedValue.COMPLEX_UNIT_SP);
            pair.addView(value,WRAP,dp(24));
            stats.addView(pair,new LinearLayout.LayoutParams(0,dp(30),1));
        }
        LinearLayout.LayoutParams row=new LinearLayout.LayoutParams(dp(276),WRAP);
        row.topMargin=dp(5);
        page.addView(stats,row);
        stats.setVisibility(View.GONE);
        bar.setVisibility(View.GONE);
        update(0,0);
        return page;
    }

    // Dashed outline with the remaining share filled from the right, as in the first design.
    static final class UsageBar extends View {
        private final Paint stroke=new Paint(Paint.ANTI_ALIAS_FLAG), solid=new Paint(Paint.ANTI_ALIAS_FLAG),
                text=new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF box=new RectF();
        private final float density;
        private String caption="";
        private float fill;

        UsageBar(MainActivity context) {
            super(context);
            density=context.getResources().getDisplayMetrics().density;
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeWidth(3*density);
            stroke.setColor(PAPER);
            stroke.setPathEffect(new DashPathEffect(new float[]{20*density,8*density},0));
            solid.setColor(PAPER);
            text.setTextAlign(Paint.Align.CENTER);
            text.setTypeface(Typeface.DEFAULT_BOLD);
            text.setTextSize(13*context.getResources().getDisplayMetrics().scaledDensity);
        }

        void set(String caption,float fill) {
            fill=Math.max(0,Math.min(1,fill));
            if (caption.equals(this.caption) && Math.abs(fill-this.fill)<.001f) return;
            this.caption=caption;
            this.fill=fill;
            setContentDescription(caption);
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            float inset=1.5f*density, radius=15*density;
            box.set(inset,inset,getWidth()-inset,getHeight()-inset);
            canvas.drawRoundRect(box,radius,radius,stroke);
            float baseline=getHeight()/2f-(text.descent()+text.ascent())/2;
            String shown=fit(caption,getWidth()-24*density);
            text.setColor(Color.WHITE);
            canvas.drawText(shown,getWidth()/2f,baseline,text);
            if (fill<=0) return;
            float start=getWidth()*(1-fill);
            canvas.save();
            canvas.clipRect(start,0,getWidth(),getHeight());
            box.set(0,0,getWidth(),getHeight());
            canvas.drawRoundRect(box,radius,radius,solid);
            text.setColor(0xff262626);
            canvas.drawText(shown,getWidth()/2f,baseline,text);
            canvas.restore();
        }

        private String fit(String value,float width) {
            if (text.measureText(value)<=width) return value;
            int n=text.breakText(value,true,width-text.measureText("…"),null);
            return value.substring(0,Math.max(0,n))+"…";
        }
    }
}
