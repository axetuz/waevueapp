package app.waevue.demo.servers;

import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.view.*;
import android.widget.*;
import app.waevue.demo.MainActivity;
import app.waevue.demo.TunnelService;
import app.waevue.demo.routing.Routes;
import app.waevue.demo.tunnel.Tunnel;
import app.waevue.demo.ui.Submenu;
import java.util.*;
import org.json.JSONArray;

public final class CascadePage extends Submenu {
    private final List<String> names;
    public CascadePage(MainActivity host) {
        super(host,"Мультикаскад");
        names=Routes.chain(host.preferences);
        build();
    }

    private static String flag(String name) {
        for (ServerList.Entry e:ServerList.entries) if (name.equals(e.name)) return e.flag;
        return "⚠";
    }

    public static String diagram(SharedPreferences prefs) {
        List<String> nodes=new ArrayList<>();
        for (String name:Routes.chain(prefs)) nodes.add(flag(name));
        int n=nodes.size();
        if (n>5) return nodes.get(0)+"  →  +"+(n-2)+"  →  "+nodes.get(n-1);
        return String.join("  →  ",nodes);
    }

    private void arrow(LinearLayout row,String text,String description,boolean enabled,Runnable run) {
        TextView v=label(text,22);
        v.setContentDescription(description);
        v.setAlpha(enabled?1f:.22f);
        if (enabled) v.setOnClickListener(t -> { run.run(); build(); });
        row.addView(v,dp(44),dp(48));
    }

    private void build() {
        body.removeAllViews();
        note("Сверху вниз — от входа к выходу. Стрелками меняйте порядок подключения.");
        LinearLayout panel=group();
        List<String> options=new ArrayList<>();
        for (ServerList.Entry e:ServerList.entries) if (!names.contains(e.name)) options.add(e.name);
        for (int i=0;i<names.size();i++) {
            int k=i;
            LinearLayout row=new LinearLayout(context);
            row.setGravity(Gravity.CENTER_VERTICAL);
            String role=i==0?"Вход":i==names.size()-1?"Выход":"Узел "+(i+1);
            TextView node=label(flag(names.get(i))+"  "+role+"\n"+names.get(i),14);
            node.setGravity(Gravity.START);
            node.setPadding(dp(12),dp(10),0,dp(10));
            row.addView(node,new LinearLayout.LayoutParams(0,WRAP,1));
            arrow(row,"↑","Выше",i>0,() -> Collections.swap(names,k,k-1));
            arrow(row,"↓","Ниже",i+1<names.size(),() -> Collections.swap(names,k,k+1));
            arrow(row,"×","Удалить узел",true,() -> names.remove(k));
            panel.addView(row,FULL,WRAP);
        }
        if (!options.isEmpty() && names.size()<32) action("＋ Добавить сервер",() -> {
            String[] labels=new String[options.size()];
            for (int i=0;i<labels.length;i++) labels[i]=flag(options.get(i))+"  "+options.get(i);
            new AlertDialog.Builder(context).setTitle("Добавить сервер").setItems(labels,(d,i) -> {
                names.add(options.get(i)); build();
            }).show();
        });
        if (names.size()<2) note("Выберите минимум два сервера из подписки.");
        else action("Сохранить и выбрать",() -> {
            if (!ServerList.canConnect()) { context.message("Обновите список серверов"); return; }
            if (Tunnel.state==Tunnel.STARTING || Tunnel.state==Tunnel.STOPPING) {
                context.message("Дождитесь подключения"); return;
            }
            context.preferences.edit().putString("cascade",new JSONArray(names).toString()).apply();
            context.relist();
            context.connection.choose(0);
            close();
        });
        if (ServerList.hasChain(context.preferences)) action("Удалить цепочку",() -> confirm(context,this::close));
    }

    public static void swipe(MainActivity host,View view) {
        view.setOnTouchListener(new View.OnTouchListener() {
            float x,y;
            public boolean onTouch(View v,MotionEvent event) {
                float dx=event.getRawX()-x,dy=event.getRawY()-y;
                switch(event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        x=event.getRawX(); y=event.getRawY();
                        v.getParent().requestDisallowInterceptTouchEvent(true);
                        break;
                    case MotionEvent.ACTION_MOVE:
                        if (Math.abs(dy)>Math.abs(dx) && Math.abs(dy)>ViewConfiguration.get(host).getScaledTouchSlop())
                            v.getParent().requestDisallowInterceptTouchEvent(false);
                        v.setTranslationX(Math.max(-v.getWidth()*.4f,Math.min(0,dx)));
                        break;
                    case MotionEvent.ACTION_UP:
                        v.setTranslationX(0);
                        if (-dx>v.getWidth()*.22f && -dx>Math.abs(dy)) confirm(host,() -> {});
                        else if (Math.abs(dx)+Math.abs(dy)<ViewConfiguration.get(host).getScaledTouchSlop()*2) v.performClick();
                        break;
                    case MotionEvent.ACTION_CANCEL: v.setTranslationX(0); break;
                }
                return true;
            }
        });
    }

    private static void confirm(MainActivity host,Runnable done) {
        boolean active=ServerList.cascade(host.preferences) && Tunnel.state!=Tunnel.OFF;
        new AlertDialog.Builder(host).setTitle("Удалить мультикаскад?")
            .setMessage(active?"VPN будет отключён. Серверы останутся в подписке.":"Серверы останутся в подписке.")
            .setNegativeButton("Отмена",null).setPositiveButton("Удалить",(dialog,i) -> {
                if (active) host.startService(new Intent(host,TunnelService.class).setAction(TunnelService.STOP));
                host.preferences.edit().remove("cascade").remove("cascadeEnabled").apply();
                host.relist();
                done.run();
            }).show();
    }
}
