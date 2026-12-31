package app.waevue.demo.account;

import app.waevue.demo.MainActivity;
import app.waevue.demo.network.ApiFailure;
import app.waevue.demo.network.WaevueApi;
import android.widget.*;

/** «Забыли пароль?»: the server mails a 6-digit code, and the code sets a new password. */
public final class ForgotPassword extends MailCodeForm {
    ForgotPassword(MainActivity context) {
        super(context,"Сброс пароля");
        askMail();
    }

    @Override void askMail() {
        start("Сброс пароля","Укажите почту аккаунта. Мы пришлём код, с которым можно задать новый пароль.");
        mailField();
    }

    @Override void askCode() {
        start("Новый пароль","Если аккаунт с почтой "+email+" существует, мы отправили на неё код из 6 цифр. Он действует 10 минут. В новом пароле должно быть от 8 символов.");
        codeField();
        gap(10);
        passwordField("Новый пароль");
        finish("Сохранить пароль",this::confirm);
        note("После смены пароля вход завершится на всех устройствах.");
    }

    @Override int requestCode(String address) throws Exception { return new WaevueApi().requestPasswordReset(address); }

    @Override String refusal(ApiFailure failure) { return "INVALID_EMAIL".equals(failure.code)?"Проверьте почту.":null; }

    private void confirm() {
        String digits=checkedCode();
        if (digits==null) return;
        String address=email, secret=password.getText().toString();
        send("Подождите…",() -> {
            new WaevueApi().confirmPasswordReset(address,digits,secret);
            return true;
        },(done,failure) -> {
            if (failure!=null) {
                String reason=explainCode(failure);
                show(reason!=null?reason:"Не удалось изменить пароль. Проверьте соединение и повторите попытку.",true);
                return;
            }
            password.setText("");
            Toast.makeText(context,"Пароль изменён. Войдите с новым паролем.",Toast.LENGTH_LONG).show();
            close();
        });
    }
}
