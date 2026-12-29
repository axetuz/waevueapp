package app.waevue.demo.ui;

import app.waevue.demo.MainActivity;
import android.animation.*;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.*;
import android.view.*;
import android.view.animation.PathInterpolator;
import android.widget.*;

public abstract class Ui {
    public final MainActivity context;
    public Ui(MainActivity context) { this.context = context; }

    public static final int PAPER = 0xffd9d9d9;
    public static final int DARK = 0xff0c0c0c;
    public static final int FULL = -1, WRAP = -2;
    public static final PathInterpolator EASE = new PathInterpolator(.22f, .05f, .16f, 1);

    public ScrollView scroll(View page) {
        ScrollView scroll = new ScrollView(context);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(page, FULL, WRAP);
        return scroll;
    }

    public void pressFeedback(View view) {
        view.setStateListAnimator(null);
        view.setScaleX(1);
        view.setScaleY(1);
        if (!context.motion.enabled()) return;
        StateListAnimator states = new StateListAnimator();
        for (boolean pressed : new boolean[]{true, false}) {
            float scale = pressed ? .965f : 1f;
            ObjectAnimator anim = ObjectAnimator.ofPropertyValuesHolder(view,
                    PropertyValuesHolder.ofFloat(View.SCALE_X, scale),
                    PropertyValuesHolder.ofFloat(View.SCALE_Y, scale));
            anim.setDuration(pressed ? 100 : 240);
            anim.setInterpolator(EASE);
            states.addState(pressed ? new int[]{android.R.attr.state_pressed} : new int[0], anim);
        }
        view.setStateListAnimator(states);
    }

    public LinearLayout column() {
        LinearLayout layout = new LinearLayout(context);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setGravity(Gravity.CENTER);
        return layout;
    }

    public void spacer(LinearLayout page) {
        page.addView(new Space(context), new LinearLayout.LayoutParams(FULL, dp(12), 1));
    }

    public TextView label(String text, int size) {
        TextView label = new TextView(context);
        label.setGravity(Gravity.CENTER);
        label.setTextColor(Color.WHITE);
        label.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        label.setTextSize(size);
        label.setText(text);
        return label;
    }

    public GradientDrawable rounded(int color, int radius) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(color);
        bg.setCornerRadius(dp(radius));
        return bg;
    }

    public Drawable button(int color, int radius) {
        if (!context.motion.enabled()) return rounded(color, radius);
        return new RippleDrawable(ColorStateList.valueOf(0x33000000), rounded(color, radius), null);
    }

    public int dp(int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }
}
