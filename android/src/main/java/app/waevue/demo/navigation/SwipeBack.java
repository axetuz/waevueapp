package app.waevue.demo.navigation;

import app.waevue.demo.MainActivity;
import app.waevue.demo.ui.Submenu;
import app.waevue.demo.ui.Ui;
import android.view.*;

/** A swipe to the right closes the page on top: it follows the finger and shows the one under it. */
public final class SwipeBack implements SwipeLayout.Listener {
    private static final float DEPTH=.25f, DIM=.55f;
    private final MainActivity activity;
    /** The page under the finger and the one below; null while nothing moves. */
    private View page, below;

    SwipeBack(MainActivity activity) { this.activity=activity; }

    @Override public boolean begin(boolean right) {
        Submenu top=activity.pages.current();
        if (!right || top==null || top.locked) return false;
        stop();
        ViewGroup host=(ViewGroup)top.root.getParent();
        page=top.root;
        below=host.getChildAt(host.indexOfChild(page)-1);
        page.animate().cancel();
        page.setAlpha(1);
        below.animate().cancel();
        below.setVisibility(View.VISIBLE);
        move(0);
        return true;
    }

    @Override public void move(float dx) {
        if (page==null) return;
        float width=Math.max(1,page.getWidth()), x=Math.max(0,Math.min(width,dx));
        page.setTranslationX(x);
        below.setTranslationX(-DEPTH*(width-x));
        below.setAlpha(DIM+(1-DIM)*x/width);
    }

    @Override public void end(float dx,float speed) {
        if (page!=null) settle(dx>0 && dx+speed*.2f>page.getWidth()*.5f && !activity.pages.current().locked);
    }

    @Override public void cancel() { if (page!=null) settle(false); }

    private void settle(boolean close) {
        float width=page.getWidth();
        Runnable done=() -> {
            stop();
            if (close) activity.pages.pop(false);
        };
        if (!activity.motion.enabled()) { done.run(); return; }
        below.animate().translationX(close?0:-DEPTH*width).alpha(close?1:DIM).setDuration(220).setInterpolator(Ui.EASE).start();
        page.animate().translationX(close?width:0).setDuration(220).setInterpolator(Ui.EASE).withEndAction(done).start();
    }

    /** Puts both pages back where they stand at rest. The stack may change only after this. */
    void stop() {
        if (page==null) return;
        View top=page, under=below;
        page=below=null;
        top.animate().withEndAction(null).cancel();
        under.animate().cancel();
        top.setTranslationX(0);
        under.setTranslationX(0);
        under.setAlpha(1);
        under.setVisibility(View.INVISIBLE);
    }
}
