package app.waevue.demo.routing;

import app.waevue.demo.ui.Submenu;
import android.text.*;
import android.text.style.ForegroundColorSpan;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.function.Consumer;

/** The hints under the rule field. The rows are made once and filled again on every letter. */
final class HintList {
    private final Submenu page;
    private final Consumer<String> choose;
    private final LinearLayout box;
    private final TextView rest;
    private final List<LinearLayout> rows=new ArrayList<>();
    private List<Completion.Hint> shown=Collections.emptyList();

    HintList(Submenu page,Consumer<String> choose) {
        this.page=page;
        this.choose=choose;
        box=page.column();
        box.setBackground(page.rounded(Submenu.PANEL,15));
        box.setClipToOutline(true);
        rest=page.label("",13);
        rest.setTextColor(Submenu.MUTED);
        rest.setPadding(page.dp(16),page.dp(9),page.dp(16),page.dp(11));
        rest.setGravity(Gravity.START);
        box.addView(rest,-1,-2);
        box.setVisibility(View.GONE);
    }

    View view() {
        FrameLayout frame=new FrameLayout(page.context);
        frame.setPadding(0,page.dp(8),0,0);
        frame.addView(box,-1,-2);
        return frame;
    }

    boolean empty() { return shown.isEmpty(); }

    /** Takes the first hint, as the Tab key does. */
    void first() { if (!shown.isEmpty()) choose.accept(shown.get(0).text); }

    void show(Completion result,String typed) {
        shown=result.hints;
        while (rows.size()<shown.size()) addRow();
        for (int i=0;i<rows.size();i++) {
            LinearLayout row=rows.get(i);
            row.setVisibility(i<shown.size()?View.VISIBLE:View.GONE);
            if (i<shown.size()) fill(row,shown.get(i),typed.trim().toLowerCase(Locale.ROOT));
        }
        rest.setText(result.more==0?"":"Ещё "+result.more+" · продолжайте ввод");
        rest.setVisibility(result.more==0?View.GONE:View.VISIBLE);
        box.setVisibility(shown.isEmpty()?View.GONE:View.VISIBLE);
    }

    private void addRow() {
        int index=rows.size();
        LinearLayout row=new LinearLayout(page.context);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(page.dp(50));
        row.setPadding(page.dp(16),page.dp(7),page.dp(14),page.dp(7));
        LinearLayout texts=page.column();
        TextView name=page.label("",15), detail=page.label("",12);
        for (TextView text:new TextView[]{name,detail}) {
            text.setGravity(Gravity.START);
            text.setSingleLine(true);
            text.setEllipsize(TextUtils.TruncateAt.END);
            texts.addView(text,-1,-2);
        }
        detail.setTextColor(Submenu.MUTED);
        row.addView(texts,new LinearLayout.LayoutParams(0,-2,1));
        row.addView(page.label("",19));
        row.setOnClickListener(v -> choose.accept(shown.get(index).text));
        page.pressFeedback(row);
        rows.add(row);
        box.addView(row,index,new LinearLayout.LayoutParams(-1,-2));
    }

    private static void fill(LinearLayout row,Completion.Hint hint,String typed) {
        LinearLayout texts=(LinearLayout)row.getChildAt(0);
        SpannableString name=new SpannableString(hint.text);
        // The letters that matched.
        String part=typed.substring(typed.lastIndexOf(':')+1);
        if (part.startsWith("!") && hint.text.startsWith("geoip:!")) part=part.substring(1);
        int at=part.isEmpty()?-1:hint.text.indexOf(part,hint.text.endsWith(":")?0:hint.text.indexOf(':')+1);
        if (at>=0) name.setSpan(new ForegroundColorSpan(Submenu.MINT),at,at+part.length(),0);
        ((TextView)texts.getChildAt(0)).setText(name);
        ((TextView)texts.getChildAt(1)).setText(hint.detail);
        ((TextView)row.getChildAt(1)).setText(hint.flag);
        row.setContentDescription(hint.text+". "+hint.detail);
    }
}
