package app.waevue.demo.account;

import app.waevue.demo.MainActivity;
import app.waevue.demo.R;
import app.waevue.demo.network.ApiFailure;
import app.waevue.demo.network.WaevueApi;
import app.waevue.demo.storage.Work;
import app.waevue.demo.ui.Submenu;
import android.os.SystemClock;
import android.text.InputType;
import android.widget.*;

/** «Забыли пароль?»: the server mails a 6-digit code, and the code sets a new password. */
public final class ForgotPassword extends Submenu {
    private static final String LENGTH="Пароль должен быть от 8 до 128 символов.";

    private interface Call<T> { T run() throws Exception; }
    private interface Reply<T> { void run(T value,Exception failure); }

    private final Runnable tick=this::countDown;
    private String email="";
    private EditText mail, code, password;
    private TextView status, submit, resend;
    /** When another code may be requested, by elapsedRealtime. */
    private long resendAt;

    ForgotPassword(MainActivity context) {
        super(context,"Сброс пароля");
        secure=true;
        center();
        askMail();
    }

    // The first step: the address.
    private void askMail() {
        start("Сброс пароля","Укажите почту аккаунта. Мы пришлём код, с которым можно задать новый пароль.");
        code=null;
        password=null;
        resend=null;
        mail=input("name@example.com",email);
        mail.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        status=note("");
        submit=action("Отправить код",() -> {
            email=mail.getText().toString().trim();
            request();
        });
    }

    // The second step: the code from the mail and the new password.
    private void askCode() {
        start("Новый пароль","Если аккаунт с почтой "+email+" существует, мы отправили на неё код из 6 цифр. Он действует 10 минут. В новом пароле должно быть от 8 символов.");
        mail=null;
        code=input("Код из письма","");
        code.setInputType(InputType.TYPE_CLASS_NUMBER);
        gap(10);
        password=input("Новый пароль","");
        password.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);
        reveal(password);
        status=note("");
        submit=action("Сохранить пароль",this::confirm);
        gap(10);
        resend=link(this::request);
        TextView other=link(this::askMail);
        other.setText("Другая почта");
        note("После смены пароля вход завершится на всех устройствах.");
        countDown();
    }

    private void start(String name,String info) {
        body.removeAllViews();
        title.setText(name);
        body.addView(icon(R.drawable.ic_shield,PAPER),dp(48),dp(48));
        note(info);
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
            show("Введите почту, указанную в аккаунте. Имя пользователя здесь не подходит.",true);
            return;
        }
        String address=email;
        send("Отправка…",() -> new WaevueApi().requestPasswordReset(address),(seconds,failure) -> {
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
                show(refused!=null && "INVALID_EMAIL".equals(refused.code)?"Проверьте почту."
                        :"Не удалось отправить код. Проверьте соединение и повторите попытку.",true);
            }
        });
    }

    private void confirm() {
        String digits=code.getText().toString().replaceAll("[\\s-]",""), secret=password.getText().toString();
        if (!digits.matches("[0-9]{6}")) { show("Введите 6 цифр из письма.",true); return; }
        if (secret.length()<8 || secret.length()>128) { show(LENGTH,true); return; }
        String address=email;
        send("Подождите…",() -> {
            new WaevueApi().confirmPasswordReset(address,digits,secret);
            return true;
        },(done,failure) -> {
            if (failure!=null) { show(explain(failure),true); return; }
            password.setText("");
            Toast.makeText(context,"Пароль изменён. Войдите с новым паролем.",Toast.LENGTH_LONG).show();
            close();
        });
    }

    static String explain(Exception failure) {
        if (failure instanceof ApiFailure) {
            if (((ApiFailure)failure).status==429) return "Слишком много попыток. Запросите новый код.";
            switch (((ApiFailure)failure).code) {
                case "INVALID_CODE": return "Код неверный или устарел. Проверьте его или запросите новый.";
                case "PASSWORD_TOO_SHORT": case "PASSWORD_TOO_LONG": return LENGTH;
                case "INVALID_PASSWORD": return "Сервер не принял этот пароль. Придумайте другой.";
            }
        }
        return "Не удалось изменить пароль. Проверьте соединение и повторите попытку.";
    }

    private <T> void send(String progress,Call<T> work,Reply<T> done) {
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

    private void busy(boolean on,CharSequence text) {
        locked=on;
        submit.setEnabled(!on);
        submit.setText(text);
        for (EditText field:new EditText[]{mail,code,password}) if (field!=null) field.setEnabled(!on);
    }

    private void show(String text,boolean failed) {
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
