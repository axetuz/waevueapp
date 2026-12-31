package app.waevue.demo.account;

import app.waevue.demo.MainActivity;
import app.waevue.demo.network.ApiFailure;
import app.waevue.demo.network.WaevueApi;
import android.widget.*;

/** «Создать аккаунт»: a 6-digit code confirms the address, then the account is created and signed in. */
public final class Registration extends MailCodeForm {
    private static final String TAKEN="Эта почта уже используется. Войдите или сбросьте пароль.";
    private EditText username, invite;

    public Registration(MainActivity context) {
        super(context,"Создать аккаунт");
        askMail();
    }

    @Override void askMail() {
        username=invite=null;
        start("Создать аккаунт","Укажите почту. Мы пришлём код, чтобы подтвердить адрес.");
        mailField();
    }

    @Override void askCode() {
        start("Новый аккаунт","Мы отправили на "+email+" код из 6 цифр. Он действует 10 минут. В пароле должно быть от 8 символов.");
        codeField();
        gap(10);
        username=input("Никнейм","");
        gap(10);
        passwordField("Пароль");
        gap(10);
        invite=input("Код приглашения, если есть","");
        finish("Создать аккаунт",this::confirm);
    }

    @Override int requestCode(String address) throws Exception { return new WaevueApi().requestSignUp(address); }

    @Override String refusal(ApiFailure failure) {
        if (failure.code.equals("INVALID_EMAIL")) return "Проверьте почту.";
        return failure.status==409 || failure.code.startsWith("USER_ALREADY_EXISTS")?TAKEN:null;
    }

    private void confirm() {
        String nick=username.getText().toString().trim();
        String digits=checkedCode();
        if (digits==null) return;
        if (nick.isEmpty()) { show("Введите никнейм.",true); return; }
        CharSequence name=submit.getText();
        boolean sent=SignIn.register(context,email,digits,nick,password.getText().toString(),
                invite.getText().toString().trim(),() -> {
            busy(false,name);
            password.setText("");
            close();
        },failure -> {
            busy(false,name);
            show(explain(failure),true);
        });
        if (!sent) { show("Список серверов обновляется. Повторите через несколько секунд.",true); return; }
        busy(true,"Создаём аккаунт…");
        show("",false);
    }

    @Override void busy(boolean on,CharSequence text) {
        super.busy(on,text);
        for (EditText field:new EditText[]{username,invite}) if (field!=null) field.setEnabled(!on);
    }

    static String explain(Exception failure) {
        String reason=explainCode(failure);
        if (reason!=null) return reason;
        if (failure instanceof ApiFailure) {
            int status=((ApiFailure)failure).status;
            String code=((ApiFailure)failure).code;
            if (code.contains("USERNAME")) return status==409 || code.contains("TAKEN") || code.contains("EXISTS")
                    ?"Этот никнейм занят.":"Сервер не принял этот никнейм. Придумайте другой.";
            if (code.contains("REFER")) return "Код приглашения не подходит. Проверьте его или оставьте поле пустым.";
            if (code.contains("EMAIL") || code.startsWith("USER_ALREADY_EXISTS")) return TAKEN;
            if (status==409) return "Почта или никнейм уже заняты.";
            if (status>=400 && status<500) return "Сервер не принял данные. Проверьте код, никнейм и пароль.";
        }
        return "Не удалось создать аккаунт. Проверьте соединение и повторите попытку.";
    }
}
