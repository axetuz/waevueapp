package app.waevue.demo.settings;

import app.waevue.demo.MainActivity;
import app.waevue.demo.ui.Submenu;
import android.content.SharedPreferences;
import android.system.*;
import android.view.View;
import android.widget.*;
import java.net.InetAddress;

public final class DnsSettings extends Submenu {
    private static final String[][] SERVERS={{"1.1.1.1","1.0.0.1"},{"9.9.9.9","149.112.112.112"}};
    // Used when every custom server is IPv6 and the tunnel carries IPv4 only.
    public static final String[] FALLBACK={"1.1.1.1","1.0.0.1"};
    private static final String[] LABELS={"Cloudflare · 1.1.1.1","Quad9 · 9.9.9.9","Свой DNS"};
    private int mode;

    static int mode(SharedPreferences prefs) {
        return prefs.getInt("dnsMode",prefs.getBoolean("quad9",false)?1:0);
    }

    public static String[] current(SharedPreferences prefs) {
        int selected=mode(prefs);
        if (selected==0 || selected==1) return SERVERS[selected].clone();
        return custom(prefs.getString("dnsPrimary",""),prefs.getString("dnsSecondary",""));
    }

    public static String[] custom(String first,String second) {
        String[] result=second.isEmpty() || first.equals(second)?new String[]{first}:new String[]{first,second};
        for (String address:result) {
            InetAddress ip=Os.inet_pton(address.contains(":")?OsConstants.AF_INET6:OsConstants.AF_INET,address);
            if (ip==null || ip.isAnyLocalAddress() || ip.isLoopbackAddress() || ip.isMulticastAddress()
                    || ip.isLinkLocalAddress() || address.equals("255.255.255.255"))
                throw new IllegalArgumentException();
        }
        return result;
    }

    public DnsSettings(MainActivity context) {
        super(context,"DNS");
        SharedPreferences prefs=context.preferences;
        mode=mode(prefs);
        note("Выберите службу DNS или введите IP-адреса своих серверов. Изменения применятся при следующем подключении.");
        java.util.List<View> fields=new java.util.ArrayList<>();
        choices(LABELS,mode,index -> {
            mode=index;
            for (View field:fields) field.setVisibility(mode==2?View.VISIBLE:View.GONE);
        });
        int firstField=body.getChildCount();
        heading("Основной DNS");
        EditText first=input("IPv4 или IPv6",prefs.getString("dnsPrimary",""));
        heading("Дополнительный DNS");
        EditText second=input("Необязательно",prefs.getString("dnsSecondary",""));
        for (int i=firstField;i<body.getChildCount();i++) fields.add(body.getChildAt(i));
        for (View field:fields) field.setVisibility(mode==2?View.VISIBLE:View.GONE);
        TextView error=note("");
        error.setTextColor(RED);
        error.setVisibility(View.GONE);
        action("Сохранить",() -> {
            String primary=first.getText().toString().trim(),secondary=second.getText().toString().trim();
            if (mode==2) try { custom(primary,secondary); }
            catch (IllegalArgumentException ex) {
                error.setVisibility(View.VISIBLE);
                error.setText("Проверьте IP-адрес. URL и порты не поддерживаются.");
                return;
            }
            prefs.edit().putInt("dnsMode",mode).putString("dnsPrimary",primary)
                    .putString("dnsSecondary",secondary).apply();
            close();
        });
    }
}
