package app.waevue.demo.settings;

import app.waevue.demo.MainActivity;
import app.waevue.demo.R;
import app.waevue.demo.TunnelService;
import app.waevue.demo.network.NetworkWatcher;
import app.waevue.demo.tunnel.OnDemand;
import app.waevue.demo.ui.Submenu;
import android.Manifest;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.provider.Settings;
import android.widget.*;
import java.nio.charset.StandardCharsets;

/** «Настройки → Правила On Demand». Edits a copy; the running VPN sees the rules after «Сохранить». */
public final class OnDemandSettings extends Submenu {
    static final int REQUEST=11;
    private static final String[] WIFI={"Во всех сетях","Во всех, кроме выбранных","Только в выбранных","Не подключать"};
    private final OnDemand rules;
    private EditText name;
    private String typed="", error;

    OnDemandSettings(MainActivity context) {
        super(context,"Правила On Demand");
        rules=OnDemand.read(context.preferences);
        onVisible=this::build;
        build();
    }

    /** Draws the page again, also after a return from the permission dialog or the system settings. */
    public void build() {
        if (name!=null) typed=name.getText().toString();
        name=null;
        body.removeAllViews();
        note("Выберите, в каких сетях работает VPN.");
        heading("Wi-Fi");
        choices(WIFI,rules.wifi,index -> {
            rules.wifi=index;
            error=null;
            build();
        });
        if (rules.listed()) networks();
        heading("Мобильная сеть");
        toggle(group(),R.drawable.ic_globe,"Подключать в мобильной сети",null,rules.cellular,value -> {
            rules.cellular=value;
            build();
        });
        if (error!=null) note(error).setTextColor(RED);
        action("Сохранить",this::save);
        note(rules.everywhere()?"Правила действуют, пока VPN включён."
                :"В остальных сетях трафик идёт без VPN, а приложение ждёт и подключается само, когда сеть подходит. «Отключиться» останавливает и ожидание.\n\n"
                +"Если нажать «Подключиться» в сети, где VPN не нужен, он проработает до смены сети. "
                +"Когда в Android включено «Блокировать соединения без VPN», VPN не отключается ни в какой сети.");
    }

    private void networks() {
        heading(rules.wifi==OnDemand.EXCEPT?"Сети-исключения":"Выбранные сети");
        if (!rules.networks.isEmpty()) {
            LinearLayout list=group();
            for (String network:rules.networks) {
                ImageView remove=icon(R.drawable.ic_close,RED);
                remove.setMinimumWidth(dp(44));
                remove.setMinimumHeight(dp(34));
                remove.setContentDescription("Удалить "+network);
                remove.setOnClickListener(v -> {
                    rules.networks.remove(network);
                    build();
                });
                row(list,0,network,null,remove,null);
            }
            gap(12);
        }
        name=input("Название сети Wi-Fi",typed);
        TextView add=action("Добавить сеть",() -> { if (add()) build(); });
        add.setBackground(button(PANEL,16));
        add.setTextColor(Color.WHITE);
        note("Введите название точно как в настройках Wi-Fi, с учётом регистра.");
        if (!NetworkWatcher.allowed(context)) {
            note("Android сообщает название Wi-Fi только приложениям с доступом к точной геопозиции. Без него VPN остаётся включённым в любой сети Wi-Fi. Координаты Waevue не запрашивает.").setTextColor(RED);
            action("Разрешить доступ",this::ask);
        } else if (!NetworkWatcher.locationOn(context)) {
            note("Геопозиция на телефоне выключена, поэтому Android не сообщает название Wi-Fi. VPN остаётся включённым в любой сети Wi-Fi.").setTextColor(RED);
            action("Включить геопозицию",() -> context.startActivity(new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)));
        }
    }

    private void ask() {
        // After a second refusal Android shows no dialog any more, only its settings help.
        boolean asked=context.preferences.getBoolean("locationAsked",false);
        if (asked && !context.shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_FINE_LOCATION)) {
            context.startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package",context.getPackageName(),null)));
            return;
        }
        context.preferences.edit().putBoolean("locationAsked",true).apply();
        context.requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION},REQUEST);
    }

    /** Takes the typed name. False when it cannot be a Wi-Fi name. */
    private boolean add() {
        String network=name.getText().toString().trim();
        error=null;
        if (network.isEmpty()) return true;
        if (network.getBytes(StandardCharsets.UTF_8).length>32) {
            error="Слишком длинное название: у сетей Wi-Fi оно не больше 32 байт.";
            build();
            return false;
        }
        if (!rules.networks.contains(network)) rules.networks.add(network);
        name.setText("");
        return true;
    }

    private void save() {
        if (rules.listed()) {
            // A name left in the field counts: it is easy to forget the button.
            if (!add()) return;
            if (rules.networks.isEmpty()) {
                error="Добавьте хотя бы одну сеть Wi-Fi.";
                build();
                return;
            }
        }
        rules.save(context.preferences);
        TunnelService.updateRules();
        close();
    }
}
