package app.waevue.demo.account;

import app.waevue.demo.MainActivity;
import app.waevue.demo.R;
import app.waevue.demo.home.TrafficView;
import app.waevue.demo.tunnel.TrafficHistory;
import app.waevue.demo.ui.Submenu;
import app.waevue.demo.ui.Ui;
import android.graphics.*;
import android.graphics.drawable.Drawable;
import android.view.*;
import android.widget.*;
import java.util.Arrays;

public final class ProfileScreen extends Ui {
    private LinearLayout guest, member;
    private ImageView photo, guestGear;
    private TextView initials, name, summary;
    private final TextView[] metrics=new TextView[3];
    private ActivityMap activity;

    public ProfileScreen(MainActivity context) { super(context); }

    private TextView buttonText(int icon,String text,boolean primary,Runnable run) {
        TextView item=label(text,primary?23:15);
        item.setTextColor(primary?DARK:0xff9a9a9f);
        Drawable mark=context.getDrawable(icon).mutate();
        mark.setTint(item.getCurrentTextColor());
        int side=dp(primary?28:21);
        mark.setBounds(0,0,side,side);
        item.setCompoundDrawables(mark,null,null,null);
        item.setCompoundDrawablePadding(dp(8));
        item.setTypeface(Typeface.create("sans-serif",primary?Typeface.BOLD:Typeface.NORMAL));
        item.setOnClickListener(v -> run.run());
        pressFeedback(item);
        return item;
    }

    private void mainButton(LinearLayout page,int icon,String text,Runnable run) {
        FrameLayout surface=new FrameLayout(context);
        surface.setBackground(button(PAPER,15));
        TextView item=buttonText(icon,text,true,run);
        surface.addView(item,new FrameLayout.LayoutParams(WRAP,WRAP,Gravity.CENTER));
        surface.setOnClickListener(v -> run.run());
        item.setClickable(false);
        pressFeedback(surface);
        page.addView(surface,dp(250),dp(55));
    }

    public View create() {
        LinearLayout page=column();
        ImageView mark=new ImageView(context);
        mark.setImageResource(R.drawable.mark);
        FrameLayout top=new FrameLayout(context);
        top.addView(mark,new FrameLayout.LayoutParams(dp(80),dp(80),Gravity.CENTER));
        guestGear=new ImageView(context);
        guestGear.setImageResource(R.drawable.ic_gear);
        guestGear.setColorFilter(0xff9a9a9f);
        guestGear.setContentDescription("Настройки");
        guestGear.setScaleType(ImageView.ScaleType.CENTER);
        guestGear.setOnClickListener(v -> context.openSettings());
        FrameLayout.LayoutParams gear=new FrameLayout.LayoutParams(dp(48),dp(48),Gravity.END|Gravity.CENTER_VERTICAL);
        gear.rightMargin=dp(14);
        top.addView(guestGear,gear);
        page.addView(top,FULL,dp(80));
        spacer(page);
        guest=column();
        mainButton(guest,R.drawable.ic_login,"Войти",context.account::act);
        guest.addView(buttonText(R.drawable.ic_external,"У меня нет аккаунта",false,() -> new Registration(context).show()),WRAP,dp(50));
        guest.setPadding(0,dp(52),0,0);
        page.addView(guest,FULL,WRAP);

        member=column();
        FrameLayout avatar=new FrameLayout(context);
        avatar.setBackground(rounded(0xff303135,45));
        avatar.setClipToOutline(true);
        photo=new ImageView(context);
        photo.setScaleType(ImageView.ScaleType.CENTER_CROP);
        initials=label("",32);
        avatar.addView(initials,FULL,FULL);
        avatar.addView(photo,FULL,FULL);
        avatar.setContentDescription("Изменить профиль");
        avatar.setOnClickListener(v -> context.account.edit());
        member.addView(avatar,dp(90),dp(90));
        name=label("",30);
        name.setSingleLine(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        name.setTypeface(Typeface.DEFAULT_BOLD);
        name.setPadding(0,dp(5),0,dp(16));
        member.addView(name,FULL,WRAP);
        LinearLayout cards=new LinearLayout(context);
        int[] icons={R.drawable.ic_shield,R.drawable.ic_calendar,R.drawable.ic_wallet};
        for (int i=0;i<icons.length;i++) {
            FrameLayout card=new FrameLayout(context);
            card.setBackground(rounded(PAPER,11));
            ImageView glyph=new ImageView(context);
            glyph.setImageResource(icons[i]);
            glyph.setColorFilter(Color.BLACK);
            FrameLayout.LayoutParams lp=new FrameLayout.LayoutParams(dp(15),dp(15));
            lp.leftMargin=lp.topMargin=dp(4);
            card.addView(glyph,lp);
            TextView value=metrics[i]=label("-",16);
            value.setTextColor(Color.BLACK);
            value.setTypeface(Typeface.DEFAULT_BOLD);
            value.setSingleLine(true);
            value.setEllipsize(android.text.TextUtils.TruncateAt.END);
            value.setAutoSizeTextTypeUniformWithConfiguration(11,16,1,android.util.TypedValue.COMPLEX_UNIT_SP);
            value.setPadding(dp(4),dp(10),dp(4),0);
            card.addView(value,FULL,FULL);
            LinearLayout.LayoutParams box=new LinearLayout.LayoutParams(0,dp(51),1);
            if (i>0) box.leftMargin=dp(5);
            cards.addView(card,box);
        }
        member.addView(cards,FULL,WRAP);
        LinearLayout history=column();
        history.setPadding(dp(12),dp(20),dp(12),dp(18));
        TextView heading=label("Статистика",16);
        heading.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
        heading.setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_chart,0,0,0);
        heading.setCompoundDrawablePadding(dp(5));
        history.addView(heading,FULL,WRAP);
        activity=new ActivityMap(context);
        LinearLayout.LayoutParams cells=new LinearLayout.LayoutParams(FULL,WRAP);
        cells.topMargin=dp(6);
        history.addView(activity,cells);
        summary=label("",12);
        summary.setPadding(0,dp(8),0,0);
        summary.setTextColor(0xffaaaaaf);
        history.addView(summary,FULL,WRAP);
        history.setOnClickListener(v -> details());
        member.addView(history,FULL,WRAP);
        mainButton(member,R.drawable.ic_gear,"Настройки",context::openSettings);
        page.addView(member,dp(Math.min(370,context.getResources().getConfiguration().screenWidthDp-32)),WRAP);
        spacer(page);
        return page;
    }

    public void render() {
        if (guest==null) return;
        boolean logged=Account.name!=null;
        guestGear.setVisibility(logged?View.GONE:View.VISIBLE);
        guest.setVisibility(logged?View.GONE:View.VISIBLE);
        member.setVisibility(logged?View.VISIBLE:View.GONE);
        Dashboard p=Account.dashboard;
        photo.setImageBitmap(logged && p!=null?p.avatar:null);
        String label=!logged?"":p!=null && !p.nickname.isEmpty()?p.nickname:Account.name;
        name.setText(label);
        String letter=label.replaceFirst("^@","");
        initials.setText(letter.isEmpty()?"":letter.substring(0,letter.offsetByCodePoints(0,1)).toUpperCase(java.util.Locale.ROOT));
        String[] values=p==null?new String[]{"-","-","-"}:new String[]{p.plan,p.days,p.balance};
        String[] keys={"Тариф","До окончания","Баланс"};
        for (int i=0;i<3;i++) {
            metrics[i].setText(values[i]);
            metrics[i].setContentDescription(keys[i]+" · "+values[i]);
        }
        activity.set(TrafficHistory.read(context,p));
        summary.setText(SubscriptionUsage.text==null?"Трафик на устройстве за 18 недель":SubscriptionUsage.text);
    }

    private void details() {
        Submenu page=new Submenu(context,"Статистика");
        page.note("Суммарный трафик VPN на этом устройстве за 18 недель. Чем ярче ячейка, тем больше данных за день.");
        long[] days=TrafficHistory.read(context,Account.dashboard);
        LinearLayout rows=page.group();
        for (int i=days.length-1;i>=0;i--) if (days[i]>0) {
            String date=java.time.LocalDate.now().minusDays(days.length-i-1)
                    .format(java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy"));
            page.row(rows,0,date,null,label(TrafficView.format(days[i]),15),null);
        }
        if (rows.getChildCount()==0) page.note("История появится после первого сеанса VPN.");
        page.show();
    }

    private static final class ActivityMap extends View {
        private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int[] palette={0xff1a212b,0xff0f3561,0xff1057a8,0xff1372dc,0xff3087f5,0xff74bfff};
        private long[] days=new long[TrafficHistory.DAYS];
        private long max;
        ActivityMap(MainActivity context) { super(context); setContentDescription("Трафик VPN по дням"); }
        void set(long[] next) {
            if (Arrays.equals(days,next)) return;
            days=next;
            max=0;
            for (long value:days) max=Math.max(max,value);
            invalidate();
        }
        @Override protected void onMeasure(int w,int h) {
            int width=MeasureSpec.getSize(w);
            setMeasuredDimension(width,Math.round(width*7f/18));
        }
        @Override protected void onDraw(Canvas canvas) {
            float step=getWidth()/18f, size=step*.84f;
            for (int i=0;i<days.length;i++) {
                float x=(i/7)*step,y=(i%7)*step;
                int level=days[i]==0?0:1+(int)(4*Math.sqrt((double)days[i]/max));
                paint.setColor(palette[level]);
                canvas.drawRoundRect(x,y,x+size,y+size,step*.12f,step*.12f,paint);
            }
        }
    }
}
