package app.waevue.demo;

import app.waevue.demo.account.AccountFlow;
import app.waevue.demo.account.ProfileScreen;
import app.waevue.demo.dev.DevPanel;
import app.waevue.demo.home.ConnectionControl;
import app.waevue.demo.home.HomeScreen;
import app.waevue.demo.navigation.Motion;
import app.waevue.demo.navigation.Navigation;
import app.waevue.demo.navigation.PageStack;
import app.waevue.demo.network.NetCheck;
import app.waevue.demo.servers.ServerList;
import app.waevue.demo.servers.ServerRefresh;
import app.waevue.demo.servers.ServersScreen;
import app.waevue.demo.settings.NotificationAccess;
import app.waevue.demo.settings.OnDemandSettings;
import app.waevue.demo.settings.SettingsScreen;
import app.waevue.demo.settings.XrayLog;
import app.waevue.demo.storage.Work;
import app.waevue.demo.tunnel.Tunnel;
import app.waevue.demo.ui.Ui;
import app.waevue.demo.updates.UpdateCheck;
import android.app.Activity;
import android.content.*;
import android.graphics.Insets;
import android.os.*;
import android.view.*;
import android.widget.*;

public final class MainActivity extends Activity {
    public SharedPreferences preferences;
    private HomeScreen home;
    private ServersScreen servers;
    private ProfileScreen profile;
    private SettingsScreen settings;
    private Navigation navigation;
    /** The parts of the activity that the pages use. */
    public PageStack pages;
    public Motion motion;
    public NotificationAccess notifications;
    public final AccountFlow account=new AccountFlow(this);
    public final ConnectionControl connection=new ConnectionControl(this);
    public View debugWidget;
    private int server;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable sample = this::sampleTraffic;
    private final Runnable changes = () -> {
        server=ServerList.position(preferences);
        servers.rebuild();
        servers.render(server);
        home.render(server);
        if (Tunnel.state==Tunnel.OFF) profile.render();
        updateConnection(true);
    };
    private final Runnable catalogChanges = this::reload;
    // Periodic server updates while the app is open. ServerRefresh.refresh skips until the period has passed.
    private final Runnable updates = new Runnable() {
        @Override public void run() {
            ServerRefresh.refresh(MainActivity.this,false);
            UpdateCheck.checkIfDue(MainActivity.this);
            NetCheck.maybeRun(MainActivity.this);
            handler.postDelayed(this, 60000);
        }
    };
    private final BroadcastReceiver powerReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            applyMotion();
        }
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        preferences = getSharedPreferences("settings", MODE_PRIVATE);
        motion = new Motion(this);
        notifications = new NotificationAccess(this);
        server = ServerList.position(preferences);
        XrayLog.apply(preferences);
        motion.read();
        home = new HomeScreen(this);
        servers = new ServersScreen(this);
        profile = new ProfileScreen(this);
        pages=new PageStack(this);
        LinearLayout root = home.column();
        root.setBackgroundColor(Ui.DARK);
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            pages.host.setOnApplyWindowInsetsListener((view, insets) -> {
                Insets safe = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
                return insets;
            });
        }
        navigation = new Navigation(this, root, servers.create(), home.create(), profile.create());
        pages.host.addView(root,Ui.FULL,Ui.FULL);
        setContentView(pages.host);
        refresh();
        show(state == null ? 1 : state.getInt("tab"));
        DevPanel.restore(this);
        registerReceiver(powerReceiver, new IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED));
    }

    @Override protected void onResume() {
        super.onResume();
        applyMotion();
        Tunnel.observer = changes;
        ServerList.listener = catalogChanges;
        reload();
        ServerRefresh.refresh(this,false);
        UpdateCheck.checkIfDue(this);
        if (pages.current() instanceof OnDemandSettings) ((OnDemandSettings)pages.current()).build();
        handler.removeCallbacks(updates);
        handler.postDelayed(updates, 60000);
    }

    private void reload() {
        account.sync();
        relist();
    }

    @Override protected void onPause() {
        UpdateCheck.pause(this);
        if (ServerList.listener == catalogChanges) ServerList.listener = null;
        if (Tunnel.observer == changes) Tunnel.observer = null;
        handler.removeCallbacks(sample);
        handler.removeCallbacks(updates);
        super.onPause();
    }

    public void openSettings() {
        settings=new SettingsScreen(this);
        settings.show();
        renderSettings();
    }

    public void renderSettings() {
        profile.render();
        if (settings!=null && settings.showing()) settings.render(motion.saving(),notifications.allowed());
    }

    public void show(int tab) {
        if (tab==2) profile.render();
        navigation.show(tab);
    }

    /** The system bar and the keyboard below the pages. */
    public int bottomInset() { return pages.host.getPaddingBottom(); }

    public boolean tabsMoving() { return navigation!=null && navigation.moving(); }

    public void applyMotion() {
        if (motion.read()) {
            navigation.resetMotion();
            home.resetMotion();
            home.render(server);
            home.updateConnection(Tunnel.state, false);
            servers.render(server);
        }
        renderSettings();
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (result != RESULT_OK) return;
        account.picked(request, data);
        connection.allowed(request);
    }

    public void openLog() { new XrayLog(this).show(); }

    /** The user has chosen a row of the list. */
    public void select(int position) {
        server = position;
        refresh();
    }

    /** The list has changed: the automatic row came or went. */
    public void relist() {
        server = ServerList.position(preferences);
        servers.rebuild();
        refresh();
    }

    /** Puts the flags back to the current row. */
    public void keepSelection() { home.render(server); }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        notifications.answered(code, results);
    }

    public void message(String text) { Toast.makeText(this, text, Toast.LENGTH_LONG).show(); }

    private void sampleTraffic() {
        handler.removeCallbacks(sample);
        if (Tunnel.state != Tunnel.OFF) {
            home.traffic.update(Tunnel.traffic(0), Tunnel.traffic(1));
            handler.postDelayed(sample, motion.saving() ? 5000 : 1500);
        } else home.traffic.update(0, 0);
    }

    private void updateConnection(boolean animate) {
        home.updateConnection(Tunnel.state, animate);
        sampleTraffic();
    }

    private void refresh() {
        home.render(server);
        servers.render(server);
        renderSettings();
        updateConnection(false);
    }

    @Override public void onBackPressed() {
        if (pages.current() != null) { pages.pop(); return; }
        if (navigation.tab != 1) show(1);
        else super.onBackPressed();
    }

    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level < TRIM_MEMORY_UI_HIDDEN) return;
        Work.worker.execute(() -> {
            try { Engine.trim(); } catch (LinkageError ignored) {}
        });
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putInt("tab", navigation.tab);
        super.onSaveInstanceState(state);
    }

    @Override protected void onDestroy() {
        pages.clear();
        unregisterReceiver(powerReceiver);
        super.onDestroy();
    }
}
