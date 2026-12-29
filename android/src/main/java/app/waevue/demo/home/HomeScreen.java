package app.waevue.demo.home;

import app.waevue.demo.MainActivity;
import app.waevue.demo.R;
import app.waevue.demo.account.Account;
import app.waevue.demo.account.SignIn;
import app.waevue.demo.servers.Countries;
import app.waevue.demo.servers.CascadePage;
import app.waevue.demo.servers.ServerList;
import app.waevue.demo.servers.ServerRefresh;
import app.waevue.demo.tunnel.Tunnel;
import app.waevue.demo.ui.Ui;
import android.transition.*;
import android.view.*;
import android.widget.*;


public final class HomeScreen extends Ui {
    private TextView location, status, hint, chain, edit;
    private LinearLayout cascade;
    private boolean swipeEnabled;
    private ConnectionButton control;
    private Flags flags;
    private LinearLayout page;
    public final TrafficView traffic;

    public HomeScreen(MainActivity context) { super(context); traffic = new TrafficView(context); }

    public View create() {
        page = column();
        ImageView mark = new ImageView(context);
        mark.setImageResource(R.drawable.mark);
        page.addView(mark, dp(80), dp(80));
        spacer(page);

        LinearLayout picker = column();
        flags = new Flags(context, context.connection::choose);
        flags.setOnClickListener(v -> context.show(0));
        flags.setContentDescription("Выбрать страну");
        picker.addView(flags, dp(250), dp(80));
        location = label("", 22);
        location.setSingleLine(true);
        location.setEllipsize(android.text.TextUtils.TruncateAt.END);
        picker.addView(location, dp(300), WRAP);
        hint = label("", 11);
        hint.setTextColor(0xff999999);
        hint.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        picker.addView(hint, dp(300), WRAP);
        cascade=new LinearLayout(context);
        cascade.setGravity(Gravity.CENTER_VERTICAL);
        chain=label("",16);
        edit=label("✎",22);
        edit.setContentDescription("Изменить мультикаскад");
        edit.setOnClickListener(v -> new CascadePage(context).show());
        chain.setOnClickListener(v -> {
            if (ServerList.hasChain(context.preferences)) context.connection.choose(0);
            else new CascadePage(context).show();
        });
        cascade.addView(chain,new LinearLayout.LayoutParams(0,dp(46),1));
        cascade.addView(edit,dp(46),dp(46));
        picker.addView(cascade,dp(288),WRAP);
        page.addView(picker, FULL, WRAP);

        control=new ConnectionButton(context);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(250), WRAP);
        lp.topMargin = dp(9);
        page.addView(control.view(), lp);
        status = label("", 11);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setMinHeight(dp(23));
        page.addView(status);
        page.addView(traffic.create());
        spacer(page);
        page.addView(new Space(context), 1, dp(64));
        return page;
    }

    /** Exit address and ping of the running session. */
    private String session() {
        if (!ServerList.showsRunning(context.preferences)) return null;
        String ip = Tunnel.exitIp;
        int ping = Tunnel.ping;
        if (ip == null) return ping > 0 ? ping + " мс" : "";
        // The exit country by Cloudflare: the subscription's flag may name another one.
        String code = Tunnel.exitCountry == null ? "" : Tunnel.exitCountry.toUpperCase(java.util.Locale.ROOT);
        if (code.length() == 2) ip = Countries.flag(code) + " "
                + (code.equalsIgnoreCase(Tunnel.currentCode) ? "" : Countries.name(code) + " · ") + ip;
        return ip + (ping > 0 ? " · " + ping + " мс" : "");
    }

    public void render(int position) {
        android.content.SharedPreferences prefs = context.preferences;
        flags.select(position);
        boolean saved=ServerList.hasChain(prefs), selected=saved && position==0;
        cascade.setVisibility(ServerList.canConnect()?View.VISIBLE:View.GONE);
        cascade.setBackground(button(selected?0xff153e30:0xff222222,18));
        edit.setVisibility(saved?View.VISIBLE:View.GONE);
        chain.setText(saved?CascadePage.diagram(prefs):"＋  Мультикаскад");
        chain.setContentDescription(saved?"Выбрать мультикаскад. Смахните влево, чтобы удалить":"Создать мультикаскад");
        if (saved!=swipeEnabled) {
            swipeEnabled=saved;
            if (saved) CascadePage.swipe(context,chain);
            else chain.setOnTouchListener(null);
        }
        int state = Tunnel.state;
        boolean connected = state != Tunnel.OFF;
        flags.setEnabled(state == Tunnel.OFF || state == Tunnel.WAITING || state == Tunnel.RUNNING || state == Tunnel.BLOCKED
                || Tunnel.switching);
        boolean guest = ServerList.size()==0 && Account.name==null && !ServerList.loading;
        location.setText(ServerRefresh.registrationRequired ? "Доступ к подписке" : guest ? "Waevue"
                : selected ? "Мультикаскад" : ServerList.showsRunning(prefs) ? Tunnel.current
                : ServerList.labelAt(prefs, position));
        String info = connected ? session() : null;
        hint.setText(info != null ? info
                : SignIn.authMessage != null ? SignIn.authMessage
                : ServerList.error != null && !connected ? ServerList.error : "");
    }

    public void resetMotion() {
        TransitionManager.endTransitions(page);
        traffic.resetMotion();
        control.reset();
    }

    /** The next change of the layout moves the block smoothly: only its parts, not what is inside them. */
    private void glide() {
        ChangeBounds move = new ChangeBounds();
        for (int i = 0; i < page.getChildCount(); i++) move.addTarget(page.getChildAt(i));
        TransitionManager.beginDelayedTransition(page, move.setDuration(500).setInterpolator(EASE));
    }

    public void updateConnection(int state, boolean animate) {
        boolean loading = (ServerList.loading && state == Tunnel.OFF) || state == Tunnel.STARTING || state == Tunnel.STOPPING;
        // Only what needs attention: a blocked tunnel or an error.
        String text = Tunnel.switching ? "Смена сервера · трафик заблокирован"
                : state == Tunnel.BLOCKED ? "Трафик заблокирован · выберите другую страну"
                : state == Tunnel.WAITING ? (Tunnel.retrying ? "Ждём связь, чтобы подключиться"
                        : "VPN выключен правилами для этой сети")
                : state == Tunnel.STOPPING || loading ? null
                // The selection changed but the tunnel kept its server (it applies at the next connection).
                : state == Tunnel.RUNNING && Tunnel.current != null && !ServerList.showsRunning(context.preferences)
                        ? "Сейчас подключено: " + Tunnel.current : Tunnel.error;
        boolean visible = text != null;
        control.update(state,loading,animate);
        boolean moves = animate && context.motion.enabled();
        traffic.reveal(Tunnel.connected(), moves, () -> { if (moves) glide(); });
        if (visible) status.setText(text);
        status.animate().cancel();
        int visibility = visible ? View.VISIBLE : View.INVISIBLE;
        if (!animate || !context.motion.enabled()) {
            status.setVisibility(visibility);
            status.setAlpha(visible ? 1 : 0);
            status.setTranslationY(visible ? 0 : -dp(6));
            return;
        }
        status.setVisibility(View.VISIBLE);
        status.animate().alpha(visible ? 1 : 0).translationY(visible ? 0 : -dp(6))
                .setDuration(260).setInterpolator(EASE)
                .withEndAction(() -> status.setVisibility(visibility)).start();
    }
}
