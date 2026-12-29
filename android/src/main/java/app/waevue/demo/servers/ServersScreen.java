package app.waevue.demo.servers;

import app.waevue.demo.MainActivity;
import app.waevue.demo.R;
import app.waevue.demo.tunnel.Tunnel;
import app.waevue.demo.ui.Ui;
import android.view.*;
import android.widget.*;
import android.graphics.Color;

public final class ServersScreen extends Ui {
    private LinearLayout[] rows = new LinearLayout[0];
    private TextView[] names = new TextView[0], pings = new TextView[0];
    private LinearLayout list;
    private TextView refresh, measure;
    private String shown;
    int count() { return rows.length; }

    public ServersScreen(MainActivity context) { super(context); }

    public View create() {
        // The mark is where the other tabs have it. A short list sits in the middle under it.
        LinearLayout page = column();
        ImageView mark = new ImageView(context);
        mark.setImageResource(R.drawable.mark);
        page.addView(mark, dp(80), dp(80));
        spacer(page);
        list = column();
        page.addView(list, FULL, WRAP);
        spacer(page);
        return page;
    }

    private TextView tool(String text, Runnable action) {
        TextView view = label(text, 15);
        view.setMinHeight(dp(46));
        view.setBackground(button(0xff222222, 14));
        view.setOnClickListener(v -> action.run());
        pressFeedback(view);
        return view;
    }

    static String ping(Integer ms) {
        return ms == null ? "" : ms > 0 ? ms + " мс" : "нет ответа";
    }

    private static int pingColor(Integer ms) {
        return ms == null || ms <= 0 ? 0xffff9a97 : ms < 150 ? 0xff72e3a2 : ms < 400 ? 0xffe6d06a : 0xffffb070;
    }

    /** Brings the list up to date. The views are made anew only when the servers themselves have changed. */
    public void rebuild() {
        android.content.SharedPreferences prefs = context.preferences;
        int total = ServerList.count(prefs);
        StringBuilder content = new StringBuilder().append(ServerList.error);
        for (int i = 0; i < total; i++) content.append('\n').append(title(ServerList.entryAt(prefs, i)));
        if (!content.toString().equals(shown)) {
            shown = content.toString();
            fill(prefs, total);
        }
        refresh.setText(ServerList.loading ? "Обновление…" : "Обновить серверы");
        measure.setText(Pings.running ? "Замер…" : "Измерить пинг");
        measure.setEnabled(!Pings.running && ServerList.canConnect());
        measure.setAlpha(measure.isEnabled() ? 1 : .5f);
        for (int i = 0; i < total; i++) {
            int id = ServerList.entryAt(prefs, i);
            Integer ms = id < 0 ? null : Pings.times.get(ServerList.entry(id).name);
            pings[i].setText(ping(ms));
            pings[i].setTag(ms);
        }
    }

    private String title(int id) {
        if (id==ServerList.CASCADE) return "Мультикаскад\n"+CascadePage.diagram(context.preferences);
        if (id < 0) return ServerList.AUTO_FLAG + "   Автоподключение";
        ServerList.Entry entry = ServerList.entry(id);
        return entry.flag + "   " + entry.name;
    }

    private void fill(android.content.SharedPreferences prefs, int total) {
        list.removeAllViews();
        rows = new LinearLayout[total];
        names = new TextView[total];
        pings = new TextView[total];
        list.addView(label("Серверы", 26));
        LinearLayout tools = new LinearLayout(context);
        refresh = tool("", () -> {
            if (Tunnel.settled()) ServerRefresh.refresh(context,true);
            else Toast.makeText(context,"Дождитесь подключения",Toast.LENGTH_SHORT).show();
        });
        measure = tool("", () -> {
            if (Tunnel.settled()) Pings.measureAll(context);
            else Toast.makeText(context,"Дождитесь подключения",Toast.LENGTH_SHORT).show();
        });
        LinearLayout.LayoutParams left = new LinearLayout.LayoutParams(0, WRAP, 1);
        left.rightMargin = dp(5);
        LinearLayout.LayoutParams right = new LinearLayout.LayoutParams(0, WRAP, 1);
        right.leftMargin = dp(5);
        tools.addView(refresh, left);
        tools.addView(measure, right);
        LinearLayout.LayoutParams bar = new LinearLayout.LayoutParams(dp(320), WRAP);
        bar.topMargin = dp(8);
        list.addView(tools, bar);
        if (ServerList.error!=null) list.addView(label(ServerList.error,14));
        for (int i = 0; i < total; i++) {
            int position = i;
            LinearLayout row = rows[i] = new LinearLayout(context);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setMinimumHeight(dp(58));
            row.setPadding(dp(16), dp(8), dp(16), dp(8));
            TextView name = names[i] = label(title(ServerList.entryAt(prefs, i)), 16);
            name.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            row.addView(name, new LinearLayout.LayoutParams(0, WRAP, 1));
            TextView value = pings[i] = label("", 13);
            value.setPadding(dp(8), 0, 0, 0);
            row.addView(value, WRAP, WRAP);
            row.setOnClickListener(v -> {
                context.connection.choose(position);
                context.show(1);
            });
            if (ServerList.entryAt(prefs,i)==ServerList.CASCADE) CascadePage.swipe(context,row);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(320), WRAP);
            lp.topMargin = dp(12);
            list.addView(row, lp);
        }
    }

    public void render(int position) {
        for (int i = 0; i < rows.length; i++) {
            boolean selected = i == position;
            pressFeedback(rows[i]);
            names[i].setTextColor(selected ? DARK : Color.WHITE);
            Integer ms = (Integer) pings[i].getTag();
            pings[i].setTextColor(selected ? DARK : pingColor(ms));
            if (rows[i].getBackground() != null && rows[i].isSelected() == selected) continue;
            rows[i].setSelected(selected);
            rows[i].setBackground(button(selected ? PAPER : 0xff222222, 15));
        }
    }
}
