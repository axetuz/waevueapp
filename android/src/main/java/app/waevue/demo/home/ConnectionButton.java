package app.waevue.demo.home;

import app.waevue.demo.MainActivity;
import app.waevue.demo.account.Account;
import app.waevue.demo.servers.ServerList;
import app.waevue.demo.servers.ServerRefresh;
import app.waevue.demo.tunnel.Tunnel;
import app.waevue.demo.ui.Ui;
import android.animation.*;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.view.*;
import android.widget.*;

public final class ConnectionButton extends Ui {
    private final LinearLayout face;
    private final Plug plug;
    private final TextView label;
    private final ProgressBar spinner;
    private final GradientDrawable fill;
    private final ArgbEvaluator colors=new ArgbEvaluator();
    private final ValueAnimator motion=new ValueAnimator();
    private float progress;
    private boolean joined;

    ConnectionButton(MainActivity context) {
        super(context);
        face=new LinearLayout(context);
        face.setGravity(Gravity.CENTER);
        face.setMinimumHeight(dp(56));
        face.setPadding(dp(9),dp(8),dp(9),dp(8));
        fill=rounded(PAPER,16);
        face.setBackground(fill);
        face.setOnClickListener(v -> context.connection.toggle());
        face.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        face.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View host,android.view.accessibility.AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host,info);
                info.setClassName(Button.class.getName());
            }
        });
        plug=new Plug(context);
        face.addView(plug,dp(31),dp(31));
        spinner=new ProgressBar(context);
        spinner.setIndeterminateTintList(ColorStateList.valueOf(DARK));
        spinner.setVisibility(View.GONE);
        face.addView(spinner,dp(31),dp(31));
        label=label("",22);
        label.setTextColor(Color.BLACK);
        label.setTypeface(Typeface.DEFAULT_BOLD);
        label.setSingleLine(true);
        label.setAutoSizeTextTypeUniformWithConfiguration(15,22,1,android.util.TypedValue.COMPLEX_UNIT_SP);
        label.setPadding(dp(7),0,0,0);
        label.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        face.addView(label,WRAP,dp(36));
        motion.setDuration(440);
        motion.setInterpolator(EASE);
        motion.addUpdateListener(anim -> draw((float)anim.getAnimatedValue()));
        reset();
    }

    View view() { return face; }

    private void draw(float value) {
        progress=value;
        plug.progress=value;
        plug.invalidate();
        fill.setColor((int)colors.evaluate(value,PAPER,0xffadf2bf));
    }

    void reset() {
        motion.cancel();
        draw(joined?1:0);
        pressFeedback(face);
    }

    void update(int state,boolean loading,boolean animate) {
        boolean busy=loading && context.motion.enabled();
        boolean running=state==Tunnel.RUNNING;
        face.setEnabled(state!=Tunnel.STOPPING && !(ServerList.loading && state==Tunnel.OFF));
        String text=state==Tunnel.STOPPING?"Отключение…":state==Tunnel.OFF && loading?"Загрузка…":
                loading?"Подключение…":state!=Tunnel.OFF?"Отключиться":ServerRefresh.registrationRequired?"Включить HWID":
                ServerList.canConnect()?"Подключиться":Account.name==null?"Войти":"Обновить";
        label.setText(text);
        face.setContentDescription(state==Tunnel.STARTING?"Отменить подключение":text);
        spinner.setVisibility(busy?View.VISIBLE:View.GONE);
        plug.setVisibility(busy?View.GONE:View.VISIBLE);
        if (joined==running) return;
        joined=running;
        motion.cancel();
        if (animate && context.motion.enabled()) {
            motion.setFloatValues(progress,running?1:0);
            motion.start();
        } else draw(running?1:0);
    }

    private static final class Plug extends View {
        final Paint pen=new Paint(Paint.ANTI_ALIAS_FLAG);
        final Path end=new Path();
        float progress;

        Plug(MainActivity context) {
            super(context);
            pen.setStyle(Paint.Style.STROKE);
            pen.setStrokeWidth(2.5f);
            pen.setStrokeCap(Paint.Cap.ROUND);
            pen.setStrokeJoin(Paint.Join.ROUND);
            end.moveTo(0,-5);
            end.lineTo(-4,-5);
            end.cubicTo(-11,-5,-11,5,-4,5);
            end.lineTo(0,5);
            end.close();
        }

        @Override protected void onDraw(Canvas c) {
            c.save();
            c.translate(getWidth()/2f,getHeight()/2f);
            c.scale(getWidth()/32f,getHeight()/32f);
            c.rotate(-45);
            float gap=3.9f*(1-progress);
            for (int i=0;i<2;i++) {
                c.save();
                c.translate(-gap,0);
                c.drawLine(-17+gap,0,-9,0,pen);
                c.drawPath(end,pen);
                if (i==0 && gap>.4f) {
                    float pin=Math.min(3.6f,gap*2);
                    c.drawLine(0,-2,pin,-2,pen);
                    c.drawLine(0,2,pin,2,pen);
                }
                c.restore();
                c.rotate(180);
            }
            c.restore();
        }
    }
}
