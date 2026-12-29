package app.waevue.demo.settings;

import app.waevue.demo.Engine;
import app.waevue.demo.MainActivity;
import app.waevue.demo.R;
import app.waevue.demo.ui.Submenu;
import android.content.*;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.util.ArrayDeque;

// Xray keeps its log in process memory. Nothing is written to disk.
public final class XrayLog extends Submenu {
    public static final String LEVEL="logLevel", ACCESS="logAccess";
    static final String[] LEVELS={"Выключен","Ошибки","Предупреждения","Подробно","Отладка"};
    private static final int LINES=800;
    private final ArrayDeque<String> lines=new ArrayDeque<>();
    private final Handler main=new Handler(Looper.getMainLooper());
    private final TextView console;
    private final ScrollView scroller;
    private long seq;
    private boolean follow=true;
    private final Runnable poll=this::poll;
    private TextView levelLabel;

    public static void apply(SharedPreferences prefs) {
        try { Engine.logLevel(prefs.getInt(LEVEL,2),prefs.getBoolean(ACCESS,false)); }
        catch (LinkageError ignored) {}
    }

    public static String summary(SharedPreferences prefs) {
        int level=prefs.getInt(LEVEL,2);
        return LEVELS[Math.max(0,Math.min(4,level))]+(prefs.getBoolean(ACCESS,false)?" · Соединения":"");
    }

    public XrayLog(MainActivity context) {
        super(context,"Журнал Xray");
        SharedPreferences prefs=context.preferences;
        LinearLayout settings=group();
        LinearLayout level=row(settings,R.drawable.ic_tune,"Уровень",LEVELS[prefs.getInt(LEVEL,2)],icon(R.drawable.ic_arrow,MUTED),this::levels);
        levelLabel=(TextView)((LinearLayout)level.getChildAt(1)).getChildAt(1);
        toggle(settings,R.drawable.ic_globe,"Журнал соединений","Адреса и маршрут: VPN или напрямую",
                prefs.getBoolean(ACCESS,false),value -> {
                    prefs.edit().putBoolean(ACCESS,value).apply();
                    apply(prefs);
                });
        note("Журнал хранится только в памяти и очищается при закрытии приложения. Журнал соединений показывает посещаемые сайты, не пересылайте его посторонним.");
        console=new TextView(context);
        console.setTextColor(MINT);
        console.setTextSize(11);
        console.setTypeface(android.graphics.Typeface.MONOSPACE);
        console.setTextIsSelectable(true);
        console.setPadding(dp(12),dp(12),dp(12),dp(12));
        console.setHorizontallyScrolling(false);
        scroller=new ScrollView(context);
        scroller.setBackground(rounded(0xff171b1b,16));
        scroller.addView(console,FULL,WRAP);
        scroller.setOnScrollChangeListener((v,x,y,ox,oy) -> {
            View child=scroller.getChildAt(0);
            follow=child==null || y+scroller.getHeight()>=child.getHeight()-dp(24);
        });
        list(scroller);
        LinearLayout buttons=new LinearLayout(context);
        TextView copy=label("Копировать",15), clear=label("Очистить",15);
        for (TextView b:new TextView[]{copy,clear}) {
            b.setTextColor(DARK);
            b.setMinHeight(dp(50));
            b.setBackground(button(PAPER,14));
            pressFeedback(b);
        }
        copy.setOnClickListener(v -> {
            ClipboardManager clip=context.getSystemService(ClipboardManager.class);
            clip.setPrimaryClip(ClipData.newPlainText("Xray",String.join("\n",lines)));
            Toast.makeText(context,"Журнал скопирован",Toast.LENGTH_SHORT).show();
        });
        clear.setOnClickListener(v -> {
            Engine.clearLogs();
            lines.clear();
            render();
        });
        LinearLayout.LayoutParams half=new LinearLayout.LayoutParams(0,WRAP,1);
        half.rightMargin=dp(6);
        buttons.addView(copy,half);
        LinearLayout.LayoutParams other=new LinearLayout.LayoutParams(0,WRAP,1);
        other.leftMargin=dp(6);
        buttons.addView(clear,other);
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(FULL,WRAP);
        lp.topMargin=dp(12);
        body.addView(buttons,lp);
        onClose=() -> main.removeCallbacks(poll);
        render();
    }

    private void levels() {
        Submenu page=new Submenu(context,"Уровень журнала");
        SharedPreferences prefs=context.preferences;
        page.choices(LEVELS,prefs.getInt(LEVEL,2),index -> {
            prefs.edit().putInt(LEVEL,index).apply();
            apply(prefs);
            levelLabel.setText(LEVELS[index]);
            render();
        });
        page.note("«Подробно» и «Отладка» помогают найти причину ошибок подключения, но расходуют больше энергии.");
        page.show();
    }

    @Override public void show() {
        super.show();
        poll();
    }

    private void poll() {
        main.removeCallbacks(poll);
        if (!showing()) return;
        String chunk=Engine.text(Engine.logs(seq));
        if (chunk!=null) {
            String[] parts=chunk.split("\n");
            try { seq=Long.parseLong(parts[0]); } catch (NumberFormatException ignored) {}
            boolean changed=false;
            for (int i=1;i<parts.length;i++) {
                lines.addLast(parts[i]);
                if (lines.size()>LINES) lines.removeFirst();
                changed=true;
            }
            if (changed) render();
        }
        main.postDelayed(poll,1000);
    }

    private void render() {
        if (lines.isEmpty()) {
            console.setText(context.preferences.getInt(LEVEL,2)==0 ? "Журнал выключен. Выберите уровень выше."
                    : "Записей пока нет. Они появятся после подключения.");
            return;
        }
        console.setText(String.join("\n",lines));
        if (follow) scroller.post(() -> scroller.fullScroll(View.FOCUS_DOWN));
    }
}
