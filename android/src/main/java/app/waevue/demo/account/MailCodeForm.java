package app.waevue.demo.account;

import app.waevue.demo.MainActivity;
import app.waevue.demo.R;
import app.waevue.demo.network.ApiFailure;
import app.waevue.demo.storage.Work;
import app.waevue.demo.ui.Submenu;
import android.os.SystemClock;
import android.text.InputType;
import android.widget.*;

/** A form in two steps: the server mails a 6-digit code to the address, and the code finishes the action. */
abstract class MailCodeForm extends Submenu {
    static final String LENGTH="Пароль должен быть от 8 до 128 символов.";

    interface Call<T> { T run() throws Exception; }
    interface Reply<T> { void run(T value,Exception failure); }

    private final Runnable tick=this::countDown;
    String email="";
    /** The fields of the current step, null in the other one. */
    EditText mail, code, password;
    TextView submit;
    private TextView status, resend;
    /** When another code may be requested, by elapsedRealtime. */
    private long resendAt;

    MailCodeForm(MainActivity context,String name) {
        super(context,name);
        secure=true;
        center();
    }

    /** Fills the page with the first step: the address. */
    abstract void askMail();
    /** Fills the page with the second step: the code and the rest. */
    abstract void askCode();
    /** Asks the server for a code. Returns the seconds until another one can be requested. */
    abstract int requestCode(String address) throws Exception;
    /** Why this address is not suitable, null for a failure that has nothing to do with it. */
    abstract String refusal(ApiFailure failure);

    void start(String name,String info) {
        body.removeAllViews();
        mail=code=password=null;
        resend=null;
        title.setText(name);
        body.addView(icon(R.drawable.ic_shield,PAPER),dp(48),dp(48));
        note(info);
    }

    void mailField() {
        mail=input("name@example.com",email);
        mail.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        status=note("");
        submit=action("Отправить код",() -> {
            email=mail.getText().toString().trim();
            request();
        });
    }

    void codeField() {
        code=input("Код из письма","");
        code.setInputType(InputType.TYPE_CLASS_NUMBER);
    }

    void passwordField(String hint) {
        password=input(hint,"");
        password.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);
        reveal(password);
    }

    /** The end of the second step: the message, the button and the links under it. */
    void finish(String button,Runnable action) {
        status=note("");
        submit=action(button,action);
        gap(10);
        resend=link(this::request);
        TextView other=link(this::askMail);
        other.setText("Другая почта");
        countDown();
    }

    private TextView link(Runnable action) {
        TextView v=label("",15);
        v.setTextColor(MUTED);
        v.setMinHeight(dp(44));
        v.setOnClickListener(view -> { if (!locked) action.run(); });
        body.addView(v,FULL,WRAP);
        return v;
    }

    private void request() {
        if (!android.util.Patterns.EMAIL_ADDRESS.matcher(email).matches()) {
            show("Введите адрес почты, например name@example.com.",true);
            return;
        }
        String address=email;
        send("Отправка…",() -> requestCode(address),(seconds,failure) -> {
            ApiFailure refused=failure instanceof ApiFailure?(ApiFailure)failure:null;
            if (failure==null) {
                boolean again=code!=null;
                resendAt=SystemClock.elapsedRealtime()+seconds*1000L;
                if (!again) askCode();
                else {
                    code.setText("");
                    countDown();
                    show("Новый код отправлен. Прежний больше не действует.",false);
                }
            } else if (refused!=null && refused.status==429) {
                // A code may already be in the mail: let it be entered.
                resendAt=SystemClock.elapsedRealtime()+60000;
                if (code==null) askCode(); else countDown();
                show("Код уже запрашивали недавно. Введите его или запросите новый позже: не чаще раза в минуту и 5 раз в час.",true);
            } else {
                String reason=refused==null?null:refusal(refused);
                show(reason!=null?reason:"Не удалось отправить код. Проверьте соединение и повторите попытку.",true);
            }
        });
    }

    /** The digits of the code, null after a message when they or the password are not ready to be sent. */
    String checkedCode() {
        String digits=code.getText().toString().replaceAll("[\\s-]","");
        int length=password.length();
        if (!digits.matches("[0-9]{6}")) { show("Введите 6 цифр из письма.",true); return null; }
        if (length<8 || length>128) { show(LENGTH,true); return null; }
        return digits;
    }

    /** What the server says about the code and the password, null for any other failure. */
    static String explainCode(Exception failure) {
        if (!(failure instanceof ApiFailure)) return null;
        if (((ApiFailure)failure).status==429) return "Слишком много попыток. Запросите новый код.";
        switch (((ApiFailure)failure).code) {
            case "TOO_MANY_ATTEMPTS": return "Слишком много попыток. Запросите новый код.";
            case "INVALID_CODE": return "Код неверный или устарел. Проверьте его или запросите новый.";
            case "PASSWORD_TOO_SHORT": case "PASSWORD_TOO_LONG": return LENGTH;
            case "INVALID_PASSWORD": return "Сервер не принял этот пароль. Придумайте другой.";
            default: return null;
        }
    }

    <T> void send(String progress,Call<T> work,Reply<T> done) {
        if (locked) return;
        CharSequence name=submit.getText();
        busy(true,progress);
        show("",false);
        Work.worker.execute(() -> {
            T value=null;
            Exception failure=null;
            try { value=work.run(); } catch (Exception e) { failure=e; }
            T result=value;
            Exception error=failure;
            context.runOnUiThread(() -> {
                busy(false,name);
                if (showing()) done.run(result,error);
            });
        });
    }

    void busy(boolean on,CharSequence text) {
        locked=on;
        submit.setEnabled(!on);
        submit.setText(text);
        for (EditText field:new EditText[]{mail,code,password}) if (field!=null) field.setEnabled(!on);
    }

    void show(String text,boolean failed) {
        status.setTextColor(failed?RED:MUTED);
        status.setText(text);
    }

    private void countDown() {
        if (resend==null) return;
        resend.removeCallbacks(tick);
        long left=(resendAt-SystemClock.elapsedRealtime()+999)/1000;
        resend.setEnabled(left<=0);
        resend.setText(left>0?"Новый код через "+left+" с":"Отправить код ещё раз");
        if (left>0) resend.postDelayed(tick,1000);
    }
}
