package app.waevue.demo.routing;

import app.waevue.demo.MainActivity;
import app.waevue.demo.R;
import app.waevue.demo.ui.Submenu;
import android.content.SharedPreferences;
import android.widget.LinearLayout;

/** Built-in rules, the ad block and the user's own rules. */
public final class SitesPage extends Submenu {
    static final String LATER="Изменения применятся при следующем подключении.";
    private static final int[] ICONS={R.drawable.ic_close,R.drawable.ic_shield,R.drawable.ic_external};

    public SitesPage(MainActivity context) {
        super(context,"Сайты и IP-адреса");
        onVisible=this::build;
        build();
        GeoIndex.load(context,index -> {});
    }

    private void build() {
        SharedPreferences prefs=context.preferences;
        body.removeAllViews();
        heading("Встроенные правила");
        int mask=Routes.mask(prefs);
        LinearLayout options=group();
        for (int i=0;i<Routes.PRESETS.length;i++) {
            int bit=1<<i;
            toggle(options,R.drawable.ic_globe,Routes.PRESETS[i],i==0?"Российские IP и домены заблокированы":"",(mask&bit)!=0,on -> {
                int next=bit==1?1:on?(mask&~1)|bit:mask&~bit;
                prefs.edit().putInt("routeMask",next==0?1:next).apply();
                build();
            });
        }
        note("Российские IP и домены заблокированы, пока выключена «Россия напрямую». Первый режим выбирается отдельно. При конфликте правил локальной сети действует блокировка.");
        note("При прямом соединении трафик идёт вне туннеля.");
        gap(8);
        toggle(group(),R.drawable.ic_shield,"Блокировка рекламы","GeoSite category-ads-all",
                prefs.getBoolean("ads",false),value -> prefs.edit().putBoolean("ads",value).apply());
        note("Реклама и трекеры блокируются до правил VPN и прямого доступа.");
        heading("Мои правила");
        RuleStore store=new RuleStore(prefs);
        LinearLayout rules=group();
        for (int i=0;i<RuleStore.ACTIONS.length;i++) {
            int group=i, count=store.entries(i).size();
            link(rules,ICONS[i],RuleStore.ACTIONS[i],count==0?"Нет правил":"Правил · "+count,() -> new RuleListPage(context,group).show());
        }
        action("Добавить правило",() -> new RuleEditor(context,1,null).show());
        note("Сайты, адреса и готовые списки GeoSite и GeoIP. Блокировку России без режима «Россия напрямую» нельзя отменить личными правилами. "
                +"Сначала проверяется блокировка, затем VPN и прямой доступ. "+LATER);
    }
}
