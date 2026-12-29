package app.waevue.demo.routing;

import app.waevue.demo.MainActivity;
import app.waevue.demo.R;
import app.waevue.demo.ui.Submenu;
import android.text.*;
import android.view.*;
import android.widget.*;
import java.util.*;

/** Adds or changes a rule. While it is typed the hints under the field offer how to go on. */
final class RuleEditor extends Submenu {
    private static final String HELP="Можно вставить ссылку или несколько правил сразу. «geosite:» - готовые списки сайтов, "
            +"«geoip:» - адреса страны, остальное подскажет поле.";
    private final RuleStore store;
    private final int from;
    private final String old;
    private final EditText field;
    private final HintList hints;
    private final TextView about, error;
    private int action;
    private GeoIndex index=GeoIndex.get();

    RuleEditor(MainActivity context,int from,String old) {
        super(context,old==null?"Новое правило":"Изменить правило");
        this.from=action=from;
        this.old=old;
        store=new RuleStore(context.preferences);
        heading("Сайт, адрес, сеть или список");
        field=input("example.org или geosite:google",old==null?"":old);
        field.setPadding(dp(16),field.getPaddingTop(),dp(48),field.getPaddingBottom());
        ImageView tab=trailing(field,R.drawable.ic_tab,"Дополнить");
        hints=new HintList(this,this::take);
        body.addView(hints.view(),FULL,WRAP);
        tab.setOnClickListener(v -> hints.first());
        field.setOnKeyListener((v,key,event) -> {
            if (key!=KeyEvent.KEYCODE_TAB || hints.empty()) return false;
            if (event.getAction()==KeyEvent.ACTION_DOWN) hints.first();
            return true;
        });
        field.setOnFocusChangeListener((v,focused) -> suggest());
        field.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s,int start,int count,int after) {}
            @Override public void onTextChanged(CharSequence s,int start,int before,int count) {}
            @Override public void afterTextChanged(Editable s) { suggest(); }
        });
        about=note(HELP);
        heading("Действие");
        choices(RuleStore.ACTIONS,from,index -> action=index);
        error=note("Если имя сайта скрыто, используйте его IP-адрес.");
        action("Сохранить",this::save);
        if (old!=null) {
            TextView remove=action("Удалить правило",() -> {
                store.remove(from,old);
                close();
            });
            remove.setBackground(button(PANEL,16));
            remove.setTextColor(RED);
        }
        suggest();
        if (index==null) GeoIndex.load(context,ready -> {
            index=ready;
            suggest();
        });
    }

    private void take(String text) {
        field.setText(text);
        field.setSelection(text.length());
        field.requestFocus();
    }

    private void suggest() {
        String text=field.getText().toString();
        // A saved rule is not a question: the hints wait for the first change.
        boolean asks=field.isFocused() && !text.equals(old);
        hints.show(asks?Completion.of(text,index,8):new Completion(),text);
        String meaning="";
        List<String> rules=Rules.split(text);
        if (rules.size()>1) meaning="Правил: "+rules.size();
        else if (rules.size()==1) try {
            String rule=Rules.clean(text), problem=index==null?null:index.problem(rule);
            meaning=problem!=null?(hints.empty()?problem:""):Rules.explain(rule,index);
        } catch (IllegalArgumentException unfinished) { /* Said when saving. */ }
        about.setText(meaning.isEmpty()?HELP:meaning);
        about.setTextColor(meaning.isEmpty()?MUTED:PAPER);
    }

    private void save() {
        try {
            Set<String> rules=new LinkedHashSet<>();
            for (String rule:Rules.split(field.getText().toString())) rules.add(Rules.clean(rule));
            if (rules.isEmpty()) Rules.clean("");
            for (String rule:rules) {
                Rules.parse(rule);
                String problem=index==null?null:index.problem(rule);
                if (problem!=null) throw new IllegalArgumentException(problem);
            }
            store.save(new ArrayList<>(rules),action,old,from);
            close();
        } catch (Exception ex) {
            error.setTextColor(RED);
            error.setText(ex.getMessage()==null?"Проверьте адрес":ex.getMessage());
        }
    }
}
