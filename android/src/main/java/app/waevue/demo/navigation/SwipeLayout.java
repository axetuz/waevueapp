package app.waevue.demo.navigation;

import app.waevue.demo.home.Flags;
import android.content.Context;
import android.view.*;
import android.widget.*;

/** Takes sideways swipes over its children. Vertical scrolling and taps stay with them, and so do
 *  the swipes of views that move sideways themselves: flags, switches, text fields. */
public final class SwipeLayout extends FrameLayout {
    interface Listener {
        /** A sideways movement has begun; false leaves the touch to the children. */
        boolean begin(boolean right);
        /** The distance from where the movement began. */
        void move(float dx);
        /** The finger is up; the speed in pixels per second. */
        void end(float dx,float speed);
        /** The touch was taken away: back to where it began. */
        void cancel();
    }

    private final Listener listener;
    private final int slop;
    private VelocityTracker tracker;
    private float downX, downY, startX;
    private int pointer, pieces;
    private long lasted;
    private boolean dragging, ignored;

    SwipeLayout(Context context,Listener listener) {
        super(context);
        this.listener=listener;
        slop=ViewConfiguration.get(context).getScaledPagingTouchSlop();
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent event) { return track(event); }

    @Override public boolean onTouchEvent(MotionEvent event) {
        track(event);
        return true;
    }

    private boolean track(MotionEvent event) {
        int action=event.getActionMasked();
        if (action==MotionEvent.ACTION_DOWN) {
            // A touch whose end was not seen.
            if (dragging) finish(downX,true);
            if (tracker!=null) tracker.recycle();
            tracker=VelocityTracker.obtain();
            pointer=event.getPointerId(0);
            downX=event.getX();
            downY=event.getY();
            pieces=0;
            ignored=owned(this,downX,downY);
        }
        if (tracker==null || ignored) return false;
        tracker.addMovement(event);
        if (action==MotionEvent.ACTION_MOVE) pieces+=1+event.getHistorySize();
        lasted=event.getEventTime()-event.getDownTime();
        int index=event.findPointerIndex(pointer);
        float x=index<0?startX:event.getX(index);
        switch (action) {
            case MotionEvent.ACTION_MOVE:
            case MotionEvent.ACTION_UP:
                if (index<0) break;
                if (!dragging) {
                    float dx=x-downX, dy=event.getY(index)-downY;
                    if (Math.abs(dx)<=slop || Math.abs(dx)<=Math.abs(dy)) break;
                    if (!listener.begin(dx>0)) { ignored=true; return false; }
                    dragging=true;
                    // Without the slop only: a quick swipe may arrive in one piece.
                    startX=downX+Math.copySign(slop,dx);
                    if (getParent()!=null) getParent().requestDisallowInterceptTouchEvent(true);
                }
                listener.move(x-startX);
                if (action==MotionEvent.ACTION_UP) {
                    finish(x,false);
                    // Also when it has only just begun, so that the child sees no tap.
                    return true;
                }
                break;
            case MotionEvent.ACTION_POINTER_UP:
                if (event.getPointerId(event.getActionIndex())==pointer) finish(x,false);
                break;
            case MotionEvent.ACTION_CANCEL: finish(x,true); break;
        }
        return dragging;
    }

    private void finish(float x,boolean cancelled) {
        ignored=true;
        if (!dragging) return;
        dragging=false;
        if (cancelled) { listener.cancel(); return; }
        tracker.computeCurrentVelocity(1000);
        float speed=tracker.getXVelocity(pointer);
        // A swipe that came in one piece leaves the tracker nothing to measure by.
        if (speed==0 && pieces<3 && lasted>0 && lasted<300) speed=(x-downX)*1000/lasted;
        listener.end(x-startX,speed);
    }

    private static boolean owned(ViewGroup group,float x,float y) {
        for (int i=group.getChildCount()-1;i>=0;i--) {
            View child=group.getChildAt(i);
            if (child.getVisibility()!=VISIBLE) continue;
            float cx=x+group.getScrollX()-child.getX(), cy=y+group.getScrollY()-child.getY();
            if (cx<0 || cy<0 || cx>=child.getWidth() || cy>=child.getHeight()) continue;
            if (child instanceof Flags) return ((Flags)child).swipes();
            if (child instanceof Switch || child instanceof EditText || child instanceof SeekBar
                    || child instanceof HorizontalScrollView) return true;
            return child instanceof ViewGroup && owned((ViewGroup)child,cx,cy);
        }
        return false;
    }
}
