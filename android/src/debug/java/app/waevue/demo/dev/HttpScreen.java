package app.waevue.demo.dev;

import app.waevue.demo.MainActivity;
import app.waevue.demo.R;
import app.waevue.demo.servers.ServerList;
import app.waevue.demo.servers.ServerRefresh;
import app.waevue.demo.tunnel.Tunnel;
import app.waevue.demo.ui.Submenu;
import android.graphics.*;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.util.*;

public final class HttpScreen extends Submenu {
    private final Handler main=new Handler(Looper.getMainLooper());
    private final List<HttpLog.Entry> visible=new ArrayList<>();
    private boolean errorsOnly;
    private long revision=-1;
    private final TextView message, capture;
    private final ListView list;
    private final Runnable update=new Runnable() {
        public void run() {
            if (!showing()) return;
            if (context.pages.current()==HttpScreen.this && context.hasWindowFocus() && revision!=HttpLog.revision)
                render();
            main.postDelayed(this,800);
        }
    };

    public HttpScreen(MainActivity context) {
        super(context,"HTTP-ответы");
        secure=true;
        LinearLayout controls=group();
        toggle(controls,0,"Запись ответов",null,HttpLog.enabled,value -> {
            HttpLog.enable(value);
            render();
        });
        toggle(controls,0,"Только ошибки",null,false,value -> {
            errorsOnly=value;
            render();
        });
        capture=action("Полные ответы",() -> {
            if (HttpLog.capturing(Long.MAX_VALUE)) {
                HttpLog.capture(false);
                render();
                return;
            }
            if (!HttpLog.enabled) {message("Сначала включите запись ответов");return;}
            Submenu warning=new Submenu(context,"Полные ответы");
            warning.secure=true;
            warning.note("Будут видны заголовки и тела новых ответов, включая токены, личные данные, ссылку подписки и ключи Xray. Не передавайте их другим людям.");
            warning.note("Оригиналы хранятся в памяти до 5 минут. После включения нажмите «Обновить серверы» и откройте нужную запись.");
            warning.action("Включить на 5 минут",() -> {
                HttpLog.capture(true);
                warning.close();
            });
            warning.show();
        });
        LinearLayout tools=new LinearLayout(context);
        TextView refresh=label("Обновить серверы",15);
        refresh.setTextColor(MINT);
        refresh.setOnClickListener(v -> {
            if (ServerList.loading) message("Обновление уже идёт");
            else if (Tunnel.state!=Tunnel.OFF) message("Сначала отключите VPN");
            else if (!HttpLog.enabled) message("Сначала включите запись ответов");
            else ServerRefresh.refresh(context,true);
        });
        tools.addView(refresh,new LinearLayout.LayoutParams(0,dp(46),1));
        TextView clear=label("Очистить",15);
        clear.setTextColor(RED);
        clear.setOnClickListener(v -> {HttpLog.clear();render();});
        tools.addView(clear,dp(96),dp(46));
        body.addView(tools,FULL,WRAP);
        message=note("");
        list=new ListView(context);
        list.setDivider(null);
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent,view,index,id) -> details(visible.get(index)));
        list(list);
        onVisible=this::render;
        onClose=() -> main.removeCallbacks(update);
    }

    private void message(String text) {
        Toast.makeText(context,text,Toast.LENGTH_SHORT).show();
    }

    @Override public void show() {
        super.show();
        render();
        main.postDelayed(update,800);
    }

    private void render() {
        revision=HttpLog.revision;
        capture.setText(HttpLog.capturing(Long.MAX_VALUE)?"Остановить и удалить оригиналы":"Записывать полные ответы");
        visible.clear();
        for (HttpLog.Entry item:HttpLog.snapshot()) if (!errorsOnly || item.failed()) visible.add(item);
        message.setText((!HttpLog.enabled?"Запись приостановлена. ":"")+
                (visible.isEmpty()?(errorsOnly?"Ошибок нет":"Ответов пока нет"):
                        "Показано "+visible.size()+" · последние "+HttpLog.CAPACITY+" в памяти"));
        adapter.notifyDataSetChanged();
    }

    private void details(HttpLog.Entry item) {
        Submenu page=new Submenu(context,"Ответ HTTP");
        page.secure=true;
        TextView status=page.note(item.time+"   ·   "+item.summary());
        status.setTextColor(item.failed()?RED:MINT);
        page.heading(item.request);
        if (!item.problem.isEmpty()) page.note(item.problem).setTextColor(RED);
        if (!item.headers.isEmpty()) {
            page.heading("Заголовки ответа");
            block(page,item.headers);
        }
        if (HttpLog.original(item)!=null) {
            page.action("Показать полный ответ",() -> original(item));
        } else if (HttpLog.capturing(Long.MAX_VALUE)) {
            page.note("Нет оригинала. Повторите запрос при включённой записи.");
        }
        page.heading("Содержимое ответа");
        block(page,item.preview);
        page.note("Секреты и личные данные скрыты. Для подписки показывается сводка без адресов и ключей.");
        page.show();
    }

    public void original(HttpLog.Entry item) {
        Submenu page=new Submenu(context,"Полный ответ");
        page.secure=true;
        page.note(item.request+" · "+item.summary());
        TextView position=page.note("");
        LinearLayout nav=new LinearLayout(context);
        TextView back=label("← Назад",15),next=label("Далее →",15);
        nav.addView(back,new LinearLayout.LayoutParams(0,dp(46),1));
        nav.addView(next,new LinearLayout.LayoutParams(0,dp(46),1));
        page.body.addView(nav,FULL,WRAP);
        TextView text=page.note("");
        text.setTypeface(Typeface.MONOSPACE);
        text.setTextColor(Color.WHITE);
        text.setTextIsSelectable(false);
        text.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        text.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        text.setSaveEnabled(false);
        int[] index={0};
        Runnable display=() -> {
            String full=HttpLog.original(item);
            if (full==null) {text.setText("");page.close();return;}
            int size=8192, start=index[0]*size, end=Math.min(full.length(),start+size);
            if (start>0 && Character.isLowSurrogate(full.charAt(start))) start--;
            if (end<full.length() && Character.isLowSurrogate(full.charAt(end))) end--;
            int count=(full.length()+size-1)/size;
            position.setText("Заголовки и тело · "+(index[0]+1)+" / "+count);
            nav.setVisibility(count>1?View.VISIBLE:View.GONE);
            back.setEnabled(index[0]>0);
            next.setEnabled(index[0]+1<count);
            back.setAlpha(back.isEnabled()?1f:.3f);
            next.setAlpha(next.isEnabled()?1f:.3f);
            text.setText(full.substring(start,end));
            ((ScrollView)page.body.getParent()).scrollTo(0,0);
        };
        back.setOnClickListener(v -> {index[0]--;display.run();});
        next.setOnClickListener(v -> {index[0]++;display.run();});
        Runnable expire=new Runnable() {
            public void run() {
                if (!page.showing()) return;
                if (HttpLog.original(item)==null) {text.setText("");page.close();}
                else main.postDelayed(this,500);
            }
        };
        page.onClose=() -> {main.removeCallbacks(expire);text.setText("");};
        page.show();
        display.run();
        main.postDelayed(expire,500);
    }

    private void block(Submenu page,String text) {
        TextView field=page.note(text);
        field.setTextColor(0xffe6e6e8);
        field.setTypeface(Typeface.MONOSPACE);
        field.setBackground(rounded(PANEL,14));
        field.setPadding(dp(13),dp(14),dp(13),dp(14));
    }

    private final BaseAdapter adapter=new BaseAdapter() {
        public int getCount() {return visible.size();}
        public HttpLog.Entry getItem(int position) {return visible.get(position);}
        public long getItemId(int position) {return position;}
        public View getView(int index,View recycled,ViewGroup parent) {
            LinearLayout row=(LinearLayout)recycled;
            if (row==null) {
                row=new LinearLayout(context);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(0,dp(10),0,dp(10));
                row.setMinimumHeight(dp(68));
                TextView code=label("",15);
                code.setBackground(rounded(PANEL,11));
                code.setTypeface(Typeface.DEFAULT_BOLD);
                row.addView(code,dp(54),dp(40));
                LinearLayout lines=column();
                lines.setPadding(dp(12),0,dp(4),0);
                for (int size:new int[]{15,12}) {
                    TextView text=label("",size);
                    text.setGravity(Gravity.START);
                    lines.addView(text,FULL,WRAP);
                }
                row.addView(lines,new LinearLayout.LayoutParams(0,WRAP,1));
                row.addView(icon(R.drawable.ic_arrow,MUTED),dp(23),dp(23));
            }
            HttpLog.Entry item=getItem(index);
            TextView code=(TextView)row.getChildAt(0);
            code.setText(item.code());
            code.setTextColor(item.failed()?RED:MINT);
            LinearLayout lines=(LinearLayout)row.getChildAt(1);
            ((TextView)lines.getChildAt(0)).setText(item.request);
            TextView subtitle=(TextView)lines.getChildAt(1);
            subtitle.setTextColor(MUTED);
            subtitle.setText(item.time+" · "+item.ms+" мс"+(item.problem.isEmpty()?"":" · "+item.problem));
            return row;
        }
    };
}
