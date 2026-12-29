package app.waevue.demo.navigation;

import app.waevue.demo.MainActivity;
import app.waevue.demo.R;
import app.waevue.demo.ui.Ui;
import android.os.SystemClock;
import android.view.*;
import android.widget.*;

public final class Navigation extends Ui implements SwipeLayout.Listener {
    private static final String[] TABS = {"Серверы", "Главная", "Профиль"};
    private final View[] pages;
    private final View[] tabs = new View[3];
    private View indicator;
    public int tab = -1;
    /** The place between the tabs under the finger: 1 is «Главная», 1.5 is halfway to «Профиль». */
    private float middle, grabbed;
    /** How far the finger has moved, in widths of the screen; to the next tab is positive. */
    private float pulled;
    private long swiped = -1000;
    private boolean dragging;

    public Navigation(MainActivity context, LinearLayout root, View... screens) {
        super(context);
        pages = screens;
        SwipeLayout content = new SwipeLayout(context, this);
        root.addView(content, new LinearLayout.LayoutParams(FULL, 0, 1));
        for (int i = 0; i < pages.length; i++) {
            pages[i] = scroll(pages[i]);
            content.addView(pages[i], FULL, FULL);
        }
        root.addView(navigation(), FULL, dp(84));
    }

    private View navigation() {
        FrameLayout surface = new FrameLayout(context);
        surface.setBackground(rounded(PAPER, 15));
        indicator = new View(context);
        indicator.setBackground(rounded(0xff959595, 11));
        surface.addView(indicator, new FrameLayout.LayoutParams(dp(48), dp(48), Gravity.CENTER));
        LinearLayout bar = new LinearLayout(context);
        bar.setGravity(Gravity.CENTER);
        surface.addView(bar, FULL, FULL);
        int[] icons = {R.drawable.servers, R.drawable.home, R.drawable.profile};
        for (int i = 0; i < tabs.length; i++) {
            int index = i;
            ImageView item = new ImageView(context);
            item.setImageResource(icons[i]);
            item.setScaleType(ImageView.ScaleType.CENTER);
            item.setContentDescription(TABS[i]);
            pressFeedback(item);
            item.setOnClickListener(v -> show(index));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(48), dp(48));
            lp.leftMargin = lp.rightMargin = dp(10);
            bar.addView(item, lp);
            tabs[i] = item;
        }
        FrameLayout holder = new FrameLayout(context);
        holder.setPadding(dp(16), 0, dp(16), 0);
        int width = Math.min(330, context.getResources().getConfiguration().screenWidthDp - 32);
        holder.addView(surface, new FrameLayout.LayoutParams(dp(width), dp(60), Gravity.CENTER));
        return holder;
    }

    public void show(int index) {
        if (index == tab) return;
        display(index, tab >= 0 && context.motion.enabled());
    }

    public void resetMotion() {
        for (View item : tabs) pressFeedback(item);
        display(tab, false);
    }

    // A swipe moves the neighbour in beside the page; a tap on the bar keeps the fade.

    @Override public boolean begin(boolean right) {
        if (tab < 0) return false;
        indicator.animate().cancel();
        for (View page : pages) page.animate().cancel();
        grabbed = tab - pages[tab].getTranslationX() / width();
        dragging = true;
        move(0);
        return true;
    }

    @Override public void move(float dx) {
        if (!dragging) return;
        pulled = -dx / width();
        middle = Math.max(tab - 1, Math.min(tab + 1, grabbed + pulled));
        // Past the first and the last tab the page gives way a little and returns.
        if (middle < 0) middle *= .25f;
        if (middle > pages.length - 1) middle = pages.length - 1 + (middle - pages.length + 1) * .25f;
        indicator.setTranslationX(slot(Math.max(0, Math.min(pages.length - 1, middle))));
        for (int i = 0; i < pages.length; i++) {
            boolean near = Math.abs(i - middle) < 1;
            pages[i].setVisibility(near ? View.VISIBLE : View.INVISIBLE);
            pages[i].setAlpha(near ? 1 : 0);
            pages[i].setTranslationX(near ? (i - middle) * width() : 0);
        }
    }

    @Override public void end(float dx, float speed) {
        if (!dragging) return;
        float flight = -speed * .2f / width();
        int target = Math.round(middle + flight);
        // The second of two quick swipes starts between the tabs, before the first one has settled.
        // It leads to the next tab by its own movement, wherever it started.
        if (Math.abs(pulled + flight) > .35f) target = pulled + flight > 0 ? Math.max(target, tab + 1) : Math.min(target, tab - 1);
        settle(Math.max(Math.max(0, tab - 1), Math.min(Math.min(pages.length - 1, tab + 1), target)));
    }

    @Override public void cancel() { if (dragging) settle(tab); }

    private void settle(int target) {
        dragging = false;
        swiped = SystemClock.uptimeMillis();
        if (!context.motion.enabled()) { display(target, false); return; }
        select(target);
        indicator.animate().translationX(slot(target)).setDuration(280).setInterpolator(EASE).start();
        for (int i = 0; i < pages.length; i++) {
            View page = pages[i];
            if (page.getVisibility() != View.VISIBLE) continue;
            page.animate().translationX((i - target) * width()).setDuration(280).setInterpolator(EASE).withEndAction(() -> {
                if (page == pages[tab]) return;
                page.setVisibility(View.INVISIBLE);
                page.setAlpha(0);
                page.setTranslationX(0);
            }).start();
        }
    }

    /** Shortly after a swipe between tabs. */
    public boolean moving() { return SystemClock.uptimeMillis() - swiped < 600; }

    private float width() { return Math.max(1, ((View) pages[0].getParent()).getWidth()); }

    private float slot(float index) { return (index - 1) * (dp(48) + 2 * dp(10)); }

    private void select(int index) {
        tab = index;
        for (int i = 0; i < tabs.length; i++) {
            tabs[i].setSelected(i == tab);
            pages[i].setImportantForAccessibility(i == tab ? View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
                    : View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        }
    }

    private void display(int index, boolean animate) {
        dragging = false;
        int offset = Integer.signum(index - tab) * dp(20);
        select(index);
        float x = slot(tab);
        indicator.animate().cancel();
        if (animate) indicator.animate().translationX(x).setDuration(320).setInterpolator(EASE).start();
        else indicator.setTranslationX(x);

        pages[tab].bringToFront();
        for (int i = 0; i < tabs.length; i++) {
            View page = pages[i];
            boolean active = i == tab;
            page.animate().cancel();
            if (!animate) {
                page.setVisibility(active ? View.VISIBLE : View.INVISIBLE);
                page.setAlpha(active ? 1 : 0);
                page.setTranslationX(0);
            } else if (active) {
                if (!page.isShown()) page.setTranslationX(offset);
                page.setVisibility(View.VISIBLE);
                page.animate().alpha(1).translationX(0).setDuration(300).setInterpolator(EASE).start();
            } else if (page.getVisibility() == View.VISIBLE) {
                page.animate().alpha(0).translationX(-offset).setDuration(180).setInterpolator(EASE)
                        .withEndAction(() -> {
                            if (page != pages[tab]) page.setVisibility(View.INVISIBLE);
                        }).start();
            }
        }
    }
}
