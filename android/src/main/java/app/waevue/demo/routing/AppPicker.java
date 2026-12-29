package app.waevue.demo.routing;

import app.waevue.demo.MainActivity;
import app.waevue.demo.R;
import app.waevue.demo.ui.Submenu;
import android.content.*;
import android.content.pm.*;
import android.graphics.drawable.Drawable;
import android.text.*;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.concurrent.*;

public final class AppPicker extends Submenu {
    private final Set<String> selected;
    private final List<Entry> all=new ArrayList<>(), shown=new ArrayList<>();
    private final PackageManager packages;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final TextView save;
    private final EditText search;

    private static final class Entry {
        final String id, name;
        Drawable icon;
        boolean requested;
        public Entry(String id,String name) {this.id=id;this.name=name;}
    }

    AppPicker(MainActivity context,int mode) {
        super(context,mode==1?"Только через VPN":"Без VPN");
        packages=context.getPackageManager();
        selected=new HashSet<>(context.preferences.getStringSet("appList",Collections.emptySet()));
        search=input("Поиск по названию","");
        gap(8);
        ListView list=new ListView(context);
        list.setDivider(null);
        list.setSelector(android.R.color.transparent);
        list.setAdapter(adapter);
        list(list);
        save=label("Загрузка…",17);
        save.setTextColor(DARK);
        save.setBackground(button(PAPER,16));
        save.setEnabled(false);
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(FULL,dp(54));
        lp.leftMargin=lp.rightMargin=dp(18);
        lp.bottomMargin=dp(12);
        root.addView(save,lp);
        save.setOnClickListener(v -> {
            if (selected.isEmpty()) return;
            context.preferences.edit().putStringSet("appList",new HashSet<>(selected)).putInt("appMode",mode).apply();
            close();
        });
        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s,int start,int count,int after) {}
            public void onTextChanged(CharSequence s,int start,int before,int count) {filter();}
            public void afterTextChanged(Editable s) {}
        });
        onClose=worker::shutdownNow;
        worker.execute(this::load);
    }

    private void load() {
        Intent launch=new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        Set<String> unique=new HashSet<>();
        List<Entry> found=new ArrayList<>();
        for (ResolveInfo app:packages.queryIntentActivities(launch,0)) {
            String id=app.activityInfo.packageName;
            if (context.getPackageName().equals(id) || !unique.add(id)) continue;
            try {found.add(new Entry(id,app.loadLabel(packages).toString()));}
            catch (RuntimeException ignored) {}
        }
        found.sort(Comparator.comparing(e -> e.name,String.CASE_INSENSITIVE_ORDER));
        context.runOnUiThread(() -> {
            if (!showing()) return;
            all.addAll(found);
            selected.retainAll(unique);
            filter();
            updateCount();
        });
    }

    private void filter() {
        String q=search.getText().toString().trim().toLowerCase(Locale.ROOT);
        shown.clear();
        for (Entry entry:all) if (entry.name.toLowerCase(Locale.ROOT).contains(q)) shown.add(entry);
        adapter.notifyDataSetChanged();
    }

    private void updateCount() {
        save.setEnabled(!selected.isEmpty());
        save.setAlpha(selected.isEmpty()?.55f:1f);
        save.setText(selected.isEmpty()?"Выберите приложения":"Сохранить · "+selected.size());
    }

    private final BaseAdapter adapter=new BaseAdapter() {
        public int getCount() {return shown.size();}
        public Entry getItem(int position) {return shown.get(position);}
        public long getItemId(int position) {return position;}
        public View getView(int index,View recycled,ViewGroup parent) {
            LinearLayout row=(LinearLayout)recycled;
            if (row==null) {
                row=new LinearLayout(context);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(6),dp(10),dp(6),dp(10));
                row.addView(new ImageView(context),dp(38),dp(38));
                TextView name=label("",16);
                name.setGravity(Gravity.START);
                name.setPadding(dp(14),0,dp(8),0);
                row.addView(name,new LinearLayout.LayoutParams(0,WRAP,1));
                row.addView(icon(R.drawable.ic_check,DARK),dp(26),dp(26));
            }
            Entry entry=getItem(index);
            ((TextView)row.getChildAt(1)).setText(entry.name);
            ImageView image=(ImageView)row.getChildAt(0);
            image.setImageDrawable(entry.icon);
            if (!entry.requested && !worker.isShutdown()) {
                entry.requested=true;
                worker.execute(() -> {
                    try {
                        Drawable logo=packages.getApplicationIcon(entry.id);
                        context.runOnUiThread(() -> {
                            if (!showing()) return;
                            entry.icon=logo;
                            notifyDataSetChanged();
                        });
                    } catch (PackageManager.NameNotFoundException ignored) {}
                });
            }
            ImageView mark=(ImageView)row.getChildAt(2);
            boolean checked=selected.contains(entry.id);
            mark.setBackground(rounded(checked?MINT:0xff36363b,9));
            mark.setImageResource(checked?R.drawable.ic_check:0);
            row.setSelected(checked);
            row.setOnClickListener(v -> {
                if (!selected.add(entry.id)) selected.remove(entry.id);
                updateCount();
                notifyDataSetChanged();
            });
            return row;
        }
    };
}
