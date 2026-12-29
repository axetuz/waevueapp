package app.waevue.demo.home;

import app.waevue.demo.MainActivity;
import app.waevue.demo.servers.ServerList;
import app.waevue.demo.ui.Ui;
import android.animation.ValueAnimator;
import android.graphics.*;
import android.view.*;
import java.util.function.IntConsumer;

public final class Flags extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Shader fade = new LinearGradient(0, 0, 250, 0,
            new int[]{0xff0c0c0c, 0x990c0c0c, 0x000c0c0c, 0x000c0c0c, 0x990c0c0c, 0xff0c0c0c},
            new float[]{0, .21f, .32f, .68f, .79f, 1}, Shader.TileMode.CLAMP);
    private float position;
    private int count;
    private final IntConsumer onSwipe;
    private final MainActivity host;
    private final int slop;
    private float downX, downY, startPosition;
    private int selected;
    private boolean moved, dragging, cancelled, yields;
    private final ValueAnimator slide = new ValueAnimator();

    Flags(MainActivity context, IntConsumer onSwipe) {
        super(context);
        host = context;
        this.onSwipe = onSwipe;
        slop = ViewConfiguration.get(context).getScaledTouchSlop();
        slide.setDuration(400);
        slide.setInterpolator(Ui.EASE);
        slide.addUpdateListener(anim -> {
            position = (float) anim.getAnimatedValue();
            invalidate();
        });
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setTextSize(76);
    }

    /** Whether a sideways swipe over the flags changes the country. */
    public boolean swipes() { return isEnabled() && count > 1 && !host.tabsMoving(); }

    void select(int server) {
        if (count != ServerList.count(host.preferences)) {
            count = ServerList.count(host.preferences);
            position = server;
            invalidate();
        }
        selected = server;
        slide.cancel();
        invalidate();
        // Pick the nearest copy of the country on the circular strip.
        int target = count < 2 ? 0 : server + count * Math.round((position - server) / count);
        if (!isLaidOut() || !host.motion.enabled()) {
            position = server;
            invalidate();
        } else if (position != target) {
            slide.setFloatValues(position, target);
            slide.start();
        }
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (!isEnabled()) return false;
        float dx = event.getX() - downX;
        float dy = event.getY() - downY;
        float step = getWidth() * 112f / 250;
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                slide.cancel();
                downX = event.getX();
                downY = event.getY();
                startPosition = position;
                moved = dragging = cancelled = false;
                // Right after a swipe between tabs the next one belongs to the tabs as well.
                yields = host.tabsMoving();
                break;
            case MotionEvent.ACTION_POINTER_DOWN:
            case MotionEvent.ACTION_CANCEL:
                cancelled = true;
                select(selected);
                break;
            case MotionEvent.ACTION_MOVE:
            case MotionEvent.ACTION_UP:
                if (cancelled) break;
                if (!moved && Math.hypot(dx, dy) > slop) {
                    moved = true;
                    dragging = !yields && Math.abs(dx) > Math.abs(dy);
                    if (dragging) getParent().requestDisallowInterceptTouchEvent(true);
                }
                if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                    if (count > 1 && dragging && Math.abs(dx) >= step * .25f) {
                        onSwipe.accept(Math.floorMod(selected + (dx < 0 ? 1 : -1), count));
                    } else {
                        select(selected);
                        if (!moved && event.getEventTime() - event.getDownTime()
                                < ViewConfiguration.getLongPressTimeout()) performClick();
                    }
                } else if (count > 1 && dragging) {
                    position = startPosition - Math.max(-1f, Math.min(1f, dx / step));
                    invalidate();
                }
                break;
        }
        return true;
    }

    @Override public boolean performClick() {
        return super.performClick();
    }

    @Override protected void onDetachedFromWindow() {
        slide.end();
        super.onDetachedFromWindow();
    }

    @Override protected void onDraw(Canvas canvas) {
        canvas.scale(getWidth() / 250f, getHeight() / 80f);
        int center = Math.round(position);
        int radius = count > 1 ? 1 : 0;
        for (int i = center - radius; i <= center + radius; i++) {
            float distance = i-position;
            float scale = 1 - .1f * Math.min(1,Math.abs(distance));
            canvas.save();
            canvas.translate(125+112*distance,40);
            canvas.scale(scale,scale);
            String flag = count == 0 ? "🌐" : ServerList.flagAt(host.preferences, Math.floorMod(i,count));
            canvas.drawText(flag,0,26,paint);
            canvas.restore();
        }
        paint.setShader(fade);
        canvas.drawRect(0, 0, 250, 80, paint);
        paint.setShader(null);
    }
}
