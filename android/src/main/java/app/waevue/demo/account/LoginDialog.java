package app.waevue.demo.account;

import app.waevue.demo.MainActivity;
import app.waevue.demo.R;
import app.waevue.demo.servers.ServerList;
import app.waevue.demo.ui.Submenu;
import android.graphics.Color;
import android.text.InputType;
import android.view.*;
import android.view.inputmethod.EditorInfo;
import android.widget.*;

public final class LoginDialog extends Submenu {
    private final EditText login, password, code;
    private final View secret;
    private final TextView submit, error;
    private final RadioGroup methods;
    private final RadioButton app, backup;
    private final LinearLayout links;
    private boolean secondStep;

    LoginDialog(MainActivity activity) {
        super(activity,"Вход в Waevue");
        secure=true;
        center();
        LinearLayout form=body;
        ImageView mark=new ImageView(activity);
        mark.setImageResource(R.drawable.mark);
        form.addView(mark,dp(64),dp(64));
        login = field("Почта или имя пользователя",false);
        password = field("Пароль",true);
        addField(form,login);
        secret = reveal(password);
        addField(form,secret);
        methods = new RadioGroup(activity);
        app = method("Приложение-аутентификатор");
        backup = method("Резервный код");
        addField(form,methods);
        code = field("Код подтверждения",true);
        code.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        addField(form,code);
        methods.setOnCheckedChangeListener((group,id) -> updateMethod());
        error = label("",14);
        error.setTextColor(0xffffb6ac);
        error.setPadding(0,dp(12),0,0);
        error.setGravity(Gravity.CENTER);
        error.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        form.addView(error,FULL,WRAP);
        submit = label("Войти",18);
        submit.setTextColor(Color.BLACK);
        submit.setBackground(button(PAPER,13));
        submit.setMinHeight(dp(52));
        submit.setOnClickListener(v -> send());
        addField(form,submit);
        links=new LinearLayout(activity);
        links.setGravity(Gravity.CENTER);
        TextView forgot=link("Забыли пароль?",() -> new ForgotPassword(context).show());
        TextView create=link("Создать аккаунт",() -> new Registration(context).show());
        links.addView(forgot,WRAP,dp(48));
        LinearLayout.LayoutParams gap=new LinearLayout.LayoutParams(WRAP,dp(48));
        gap.leftMargin=dp(22);
        links.addView(create,gap);
        addField(form,links);
        password.setOnEditorActionListener((v, action, event) -> {
            if (action != EditorInfo.IME_ACTION_DONE) return false;
            send();
            return true;
        });
        code.setOnEditorActionListener((v, action, event) -> {
            if (action != EditorInfo.IME_ACTION_DONE) return false;
            send();
            return true;
        });
        onClose=() -> {
            password.setText("");
            code.setText("");
            if (!context.isChangingConfigurations()) SignIn.cancelFactor(null);
        };
    }

    private TextView link(String text,Runnable action) {
        TextView view=label(text,15);
        view.setTextColor(0xffb8b8bd);
        view.setPadding(dp(4),0,dp(4),0);
        view.setOnClickListener(v -> { if (!ServerList.loading) action.run(); });
        return view;
    }

    private RadioButton method(String name) {
        RadioButton button = new RadioButton(context);
        button.setId(View.generateViewId());
        button.setText(name);
        button.setMinHeight(dp(44));
        methods.addView(button,FULL,WRAP);
        return button;
    }

    private void updateMethod() {
        code.setText("");
        error.setText("");
        code.setHint(backup.isChecked() ? "Резервный код" : "Код подтверждения");
        code.setInputType(backup.isChecked()
                ? InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                : InputType.TYPE_CLASS_NUMBER);
        error.setVisibility(View.GONE);
    }

    private EditText field(String hint, boolean secret) {
        EditText input = new EditText(context);
        input.setHint(hint);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | (secret ? InputType.TYPE_TEXT_VARIATION_PASSWORD
                : InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS));
        input.setAutofillHints(secret ? View.AUTOFILL_HINT_PASSWORD : View.AUTOFILL_HINT_USERNAME);
        input.setImeOptions(secret ? EditorInfo.IME_ACTION_DONE : EditorInfo.IME_ACTION_NEXT);
        input.setSaveEnabled(false);
        input.setBackground(rounded(0xff2a2a2a,12));
        input.setPadding(dp(14),dp(12),dp(14),dp(12));
        input.setTextSize(16);
        input.setMinHeight(dp(52));
        input.setGravity(Gravity.CENTER);
        return input;
    }

    private void addField(LinearLayout form, View child) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(FULL,WRAP);
        lp.topMargin = dp(14);
        form.addView(child,lp);
    }

    private void invalid(String message) {
        error.setVisibility(View.VISIBLE);
        error.setText(message);
    }

    private void send() {
        if (ServerList.loading) return;
        if (secondStep) {
            String value = code.getText().toString().trim();
            if (value.isEmpty()) { invalid("Введите код"); return; }
            if (app.isChecked() && !value.matches("[0-9]{6}")) {
                invalid("Введите 6 цифр из приложения");
                return;
            }
            String method = backup.isChecked() ? "backup_code" : "totp";
            code.setText("");
            SignIn.confirm(context,method,value);
            return;
        }
        String id = login.getText().toString().trim();
        if (id.isEmpty()) { invalid("Введите почту или имя"); return; }
        if (password.length()>128) { invalid("Максимум 128 символов"); return; }
        if (password.length()==0) { invalid("Введите пароль"); return; }
        SignIn.login(context,id,password.getText().toString());
        password.setText("");
    }

    public void show() {
        super.show();
        sync();
    }

    void sync() {
        if (!showing()) return;
        if (Account.name!=null) { locked=false; close(); return; }
        SignInChallenge challenge = SignIn.challenge;
        boolean entering = challenge!=null && !secondStep;
        secondStep = challenge!=null;
        title.setText(secondStep ? "Подтверждение входа" : "Вход в Waevue");
        login.setVisibility(secondStep ? View.GONE : View.VISIBLE);
        secret.setVisibility(secondStep ? View.GONE : View.VISIBLE);
        methods.setVisibility(secondStep ? View.VISIBLE : View.GONE);
        code.setVisibility(secondStep ? View.VISIBLE : View.GONE);
        links.setVisibility(secondStep ? View.GONE : View.VISIBLE);
        if (entering) {
            backup.setVisibility(challenge.backup ? View.VISIBLE : View.GONE);
            app.setVisibility(challenge.totp ? View.VISIBLE : View.GONE);
            methods.check((challenge.totp ? app : backup).getId());
            updateMethod();
        }
        for (int i=0;i<methods.getChildCount();i++) methods.getChildAt(i).setEnabled(!ServerList.loading);
        code.setEnabled(!ServerList.loading);
        locked=SignIn.authenticating;
        login.setEnabled(!ServerList.loading);
        password.setEnabled(!ServerList.loading);
        submit.setEnabled(!ServerList.loading);
        submit.setText(SignIn.authenticating ? "Подождите…" : secondStep ? "Подтвердить" : "Войти");
        error.setText(SignIn.authMessage);
        error.setVisibility(SignIn.authMessage==null ? View.GONE : View.VISIBLE);
    }

    void dismiss() { close(); }
}
