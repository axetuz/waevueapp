package app.waevue.demo.routing;

import app.waevue.demo.MainActivity;
import app.waevue.demo.R;
import app.waevue.demo.ui.Submenu;
import java.util.*;

/** Which apps use the VPN. */
public final class AppsPage extends Submenu {
    public AppsPage(MainActivity context) {
        super(context,"Приложения");
        onVisible=this::build;
        build();
    }

    private void build() {
        body.removeAllViews();
        int mode=context.preferences.getInt("appMode",0);
        heading("Какие приложения используют VPN");
        choices(Routes.MODES,mode,index -> {
            if (index!=0) { new AppPicker(context,index).show(); return; }
            context.preferences.edit().putInt("appMode",0).apply();
            build();
        });
        if (mode!=0) {
            gap(12);
            Set<String> selected=context.preferences.getStringSet("appList",Collections.emptySet());
            link(group(),R.drawable.ic_apps,"Изменить список","Выбрано приложений · "+selected.size(),
                    () -> new AppPicker(context,mode).show());
        }
        note("Для программ вне VPN правила сайтов не действуют. "+SitesPage.LATER);
    }
}
