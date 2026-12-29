package app.waevue.demo.navigation;

import app.waevue.demo.MainActivity;
import app.waevue.demo.ui.Submenu;
import app.waevue.demo.ui.Ui;
import android.os.Build;
import android.view.*;
import android.view.inputmethod.InputMethodManager;
import java.util.ArrayDeque;

/** The pages over the tabs: the newest is on top, the rest wait hidden under it. */
public final class PageStack {
    public final SwipeLayout host;
    private final MainActivity activity;
    private final SwipeBack back;
    private final ArrayDeque<Submenu> stack=new ArrayDeque<>();

    public PageStack(MainActivity activity) {
        this.activity=activity;
        back=new SwipeBack(activity);
        host=new SwipeLayout(activity,back);
    }

    public Submenu current() { return stack.peek(); }

    private View top() { return host.getChildAt(host.getChildCount()-1); }

    public void push(Submenu page) {
        back.stop();
        top().setVisibility(View.INVISIBLE);
        stack.push(page);
        host.addView(page.root,Ui.FULL,Ui.FULL);
        if (Build.VERSION.SDK_INT>=28) page.root.setAccessibilityPaneTitle(page.title.getText());
        protectFields();
        if (activity.motion.enabled()) {
            page.root.setTranslationX(page.dp(32));
            page.root.setAlpha(.45f);
            page.root.animate().translationX(0).alpha(1).setDuration(245).setInterpolator(Ui.EASE).start();
        }
    }

    // No screenshots while a page with a password is open.
    private void protectFields() {
        for (Submenu page:stack) if (page.secure) {
            activity.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
            return;
        }
        activity.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
    }

    public void pop() { pop(activity.motion.enabled()); }

    /** animate: false when a swipe has already moved the page away. */
    public void pop(boolean animate) {
        if (stack.isEmpty() || current().locked) return;
        back.stop();
        activity.getSystemService(InputMethodManager.class).hideSoftInputFromWindow(host.getWindowToken(),0);
        Submenu old=stack.pop();
        old.root.animate().cancel();
        host.removeView(old.root);
        View next=top();
        next.setVisibility(View.VISIBLE);
        if (animate) {
            next.setTranslationX(-old.dp(18));
            next.setAlpha(.72f);
            next.animate().translationX(0).alpha(1).setDuration(200).setInterpolator(Ui.EASE).start();
        }
        old.removed();
        protectFields();
        if (current()!=null && current().onVisible!=null) current().onVisible.run();
        activity.renderSettings();
    }

    /** The activity is going away. */
    public void clear() { while (!stack.isEmpty()) stack.pop().removed(); }
}
