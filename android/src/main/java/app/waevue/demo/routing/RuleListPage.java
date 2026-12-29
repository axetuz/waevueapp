package app.waevue.demo.routing;

import app.waevue.demo.MainActivity;
import app.waevue.demo.ui.Submenu;
import android.widget.LinearLayout;
import java.util.List;

/** The rules of one action. */
final class RuleListPage extends Submenu {
    private final int group;
    private GeoIndex index;

    RuleListPage(MainActivity context,int group) {
        super(context,RuleStore.ACTIONS[group]);
        this.group=group;
        index=GeoIndex.get();
        onVisible=this::build;
        build();
        if (index==null) GeoIndex.load(context,ready -> {
            index=ready;
            if (ready!=null && showing()) build();
        });
    }

    private void build() {
        body.removeAllViews();
        action("Добавить правило",() -> new RuleEditor(context,group,null).show());
        gap(14);
        List<String> rules=new RuleStore(context.preferences).entries(group);
        if (rules.isEmpty()) note("Здесь появятся добавленные сайты, сети и списки.");
        LinearLayout list=group();
        for (String rule:rules) {
            String problem=index==null?null:index.problem(rule);
            link(list,0,rule,problem!=null?problem:Rules.explain(rule,index),() -> new RuleEditor(context,group,rule).show());
        }
    }
}
