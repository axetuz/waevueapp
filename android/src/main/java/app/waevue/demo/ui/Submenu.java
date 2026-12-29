package app.waevue.demo.ui;

import app.waevue.demo.MainActivity;
import app.waevue.demo.R;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.text.*;
import android.view.*;
import android.widget.*;
import java.util.function.IntConsumer;

public class Submenu extends Ui {
    public static final int PANEL=0xff1d1d1f, MUTED=0xffa6a6ac, MINT=0xffacf2c2, RED=0xffff9a97;
    public final LinearLayout root, body;
    public final TextView title;
    public boolean secure, locked;
    /** A form (sign-in, registration, password reset): the column sits in the middle of the screen
     *  and its texts and fields are centred. Call before adding views. */
    public boolean centered;
    public Runnable onClose, onVisible;
    private final FrameLayout viewport;
    private boolean open;

    public Submenu(MainActivity activity,String name) {
        super(activity);
        root=column();
        root.setBackgroundColor(DARK);
        LinearLayout bar=new LinearLayout(context);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(10),dp(8),dp(18),dp(12));
        ImageView back=icon(R.drawable.ic_back,Color.WHITE);
        back.setBackground(button(PANEL,24));
        back.setContentDescription("Назад");
        back.setOnClickListener(v -> close());
        bar.addView(back,dp(46),dp(46));
        title=label(name,22);
        title.setPadding(dp(14),0,0,0);
        title.setGravity(Gravity.START);
        bar.addView(title,new LinearLayout.LayoutParams(0,WRAP,1));
        root.addView(bar,FULL,WRAP);
        viewport=new FrameLayout(context);
        body=column();
        body.setGravity(Gravity.TOP|Gravity.CENTER_HORIZONTAL);
        body.setPadding(dp(18),dp(4),dp(18),dp(26));
        viewport.addView(scroll(body),FULL,FULL);
        root.addView(viewport,new LinearLayout.LayoutParams(FULL,0,1));
    }

    public void list(View list) {
        ((ViewGroup)body.getParent()).removeView(body);
        viewport.removeAllViews();
        viewport.addView(body,FULL,FULL);
        body.setPadding(dp(18),0,dp(18),dp(6));
        body.addView(list,new LinearLayout.LayoutParams(FULL,0,1));

    }

    public void center() {
        centered=true;
        body.setGravity(Gravity.CENTER);
        body.setPadding(dp(24),dp(4),dp(24),dp(48));
    }

    public void show() { open=true; context.pages.push(this); }
    public boolean showing() { return open && !context.isDestroyed(); }
    public void close() { if (showing() && context.pages.current()==this && !locked) context.pages.pop(); }
    public void removed() { open=false; if (onClose!=null) onClose.run(); }

    public void gap(int size) { body.addView(new Space(context),1,dp(size)); }
    public TextView note(String text) {
        TextView v=label(text,14);
        v.setTextColor(MUTED);
        v.setGravity(centered?Gravity.CENTER:Gravity.START);
        v.setPadding(dp(4),dp(8),dp(4),dp(14));
        v.setLineSpacing(dp(2),1);
        body.addView(v,FULL,WRAP);
        return v;
    }

    public void heading(String text) {
        TextView v=label(text,15);
        v.setGravity(centered?Gravity.CENTER:Gravity.START);
        v.setPadding(dp(4),dp(17),0,dp(9));
        body.addView(v,FULL,WRAP);
    }

    public LinearLayout group() {
        LinearLayout group=column();
        group.setBackground(rounded(PANEL,18));
        body.addView(group,FULL,WRAP);
        return group;
    }

    public ImageView icon(int resource,int color) {
        ImageView image=new ImageView(context);
        image.setImageResource(resource);
        image.setColorFilter(color);
        image.setScaleType(ImageView.ScaleType.CENTER);
        return image;
    }

    public LinearLayout row(LinearLayout parent,int drawable,String name,String description,View end,Runnable action) {
        if (parent.getChildCount()>0) {
            View rule=new View(context);
            rule.setBackgroundColor(0xff323235);
            LinearLayout.LayoutParams line=new LinearLayout.LayoutParams(FULL,1);
            line.leftMargin=dp(drawable==0?16:54);
            parent.addView(rule,line);
        }
        LinearLayout row=new LinearLayout(context);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(58));
        row.setPadding(dp(16),dp(12),dp(14),dp(12));
        if (drawable!=0) row.addView(icon(drawable,PAPER),dp(24),dp(28));
        LinearLayout texts=column();
        texts.setPadding(drawable==0?0:dp(14),0,dp(6),0);
        TextView text=label(name,16);
        text.setGravity(Gravity.START);
        texts.addView(text,FULL,WRAP);
        if (description!=null && !description.isEmpty()) {
            TextView detail=label(description,13);
            detail.setPadding(0,dp(3),0,0);
            detail.setTextColor(MUTED);
            detail.setGravity(Gravity.START);
            texts.addView(detail,FULL,WRAP);
        }
        row.addView(texts,new LinearLayout.LayoutParams(0,WRAP,1));
        if (end!=null) row.addView(end);
        if (action!=null) {
            row.setOnClickListener(v -> action.run());
            pressFeedback(row);
        }
        parent.addView(row,FULL,WRAP);
        return row;
    }

    public void link(LinearLayout group,int icon,String title,String subtitle,Runnable action) {
        row(group,icon,title,subtitle,icon(R.drawable.ic_arrow,MUTED),action);
    }

    public Switch toggle(LinearLayout group,int icon,String text,String detail,boolean checked,java.util.function.Consumer<Boolean> action) {
        Switch sw=new Switch(context);
        sw.setChecked(checked);
        sw.setContentDescription(text);
        sw.setThumbTintList(ColorStateList.valueOf(Color.WHITE));
        sw.setTrackTintList(new ColorStateList(new int[][]{{android.R.attr.state_checked},{}},new int[]{0xff49ae79,0xff55555a}));
        sw.setOnClickListener(v -> action.accept(sw.isChecked()));
        row(group,icon,text,detail,sw,sw::performClick);
        return sw;
    }

    public void choices(String[] options,int selected,IntConsumer change) {
        LinearLayout group=group();
        ImageView[] marks=new ImageView[options.length];
        for (int i=0;i<options.length;i++) {
            int index=i;
            marks[i]=icon(R.drawable.ic_check,MINT);
            marks[i].setVisibility(i==selected?View.VISIBLE:View.INVISIBLE);
            LinearLayout r=row(group,0,options[i],null,marks[i],() -> {
                for (int j=0;j<marks.length;j++) {
                    marks[j].setVisibility(j==index?View.VISIBLE:View.INVISIBLE);
                    ((View)marks[j].getParent()).setSelected(j==index);
                }
                change.accept(index);
            });
            r.setSelected(i==selected);
        }
    }

    public EditText input(String hint,String initial) {
        EditText field=new EditText(context);
        field.setHint(hint);
        field.setTextSize(16);
        field.setTextColor(Color.WHITE);
        field.setHintTextColor(0xff94949a);
        field.setSingleLine(true);
        field.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        field.setPadding(dp(16),dp(12),dp(16),dp(12));
        field.setBackground(rounded(PANEL,15));
        field.setMinHeight(dp(54));
        field.setText(initial);
        field.setSaveEnabled(false);
        if (centered) field.setGravity(Gravity.CENTER);
        body.addView(field,FULL,WRAP);
        return field;
    }

    /** Puts a button into the right end of a field. Its parent is the box to show or hide in place of
     *  the field; a field that is already on the page is replaced by the box there. */
    public ImageView trailing(EditText field,int drawable,String text) {
        FrameLayout box=new FrameLayout(context);
        ViewGroup parent=(ViewGroup)field.getParent();
        if (parent!=null) {
            int index=parent.indexOfChild(field);
            ViewGroup.LayoutParams lp=field.getLayoutParams();
            parent.removeView(field);
            parent.addView(box,index,lp);
        }
        box.addView(field,FULL,WRAP);
        ImageView button=icon(drawable,MUTED);
        button.setContentDescription(text);
        box.addView(button,new FrameLayout.LayoutParams(dp(48),FULL,Gravity.END));
        return button;
    }

    /** Adds an eye to a password field. Returns the view to show or hide in place of the field. */
    public View reveal(EditText field) {
        // The same space on both sides keeps centred text in the middle.
        field.setPadding(dp(48),field.getPaddingTop(),dp(48),field.getPaddingBottom());
        ImageView eye=trailing(field,R.drawable.ic_eye,"Показать пароль");
        eye.setOnClickListener(v -> {
            boolean show=field.getTransformationMethod()!=null;
            int start=field.getSelectionStart(), end=field.getSelectionEnd();
            field.setTransformationMethod(show?null:android.text.method.PasswordTransformationMethod.getInstance());
            if (start>=0 && end>=0) field.setSelection(start,end);
            eye.setImageResource(show?R.drawable.ic_eye_off:R.drawable.ic_eye);
            eye.setContentDescription(show?"Скрыть пароль":"Показать пароль");
        });
        return (View)eye.getParent();
    }

    public TextView action(String text,Runnable run) {
        TextView v=label(text,17);
        v.setTextColor(DARK);
        v.setMinHeight(dp(54));
        v.setBackground(button(PAPER,16));
        pressFeedback(v);
        v.setOnClickListener(view -> run.run());
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(FULL,WRAP);
        lp.topMargin=dp(12);
        body.addView(v,lp);
        return v;
    }

    public void confirm(String title,String message,String button,Runnable action) {
        Submenu page=new Submenu(context,title);
        page.note(message);
        page.action(button,() -> {page.close();action.run();});
        page.show();
    }
}
