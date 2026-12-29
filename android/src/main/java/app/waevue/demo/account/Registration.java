package app.waevue.demo.account;

import app.waevue.demo.MainActivity;
import app.waevue.demo.network.ApiFailure;
import app.waevue.demo.network.WaevueApi;
import app.waevue.demo.storage.Work;
import app.waevue.demo.ui.Submenu;
import android.text.InputType;
import android.widget.*;

public final class Registration extends Submenu {
    public Registration(MainActivity context) {
        super(context,"Создать аккаунт");
        secure=true;
        center();
        heading("Имя");
        EditText name=input("Ваше имя","");
        heading("Почта");
        EditText mail=input("name@example.com","");
        mail.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        heading("Пароль");
        EditText pass=input("Минимум 8 символов","");
        pass.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);
        reveal(pass);
        TextView status=note("");
        TextView submit=action("Зарегистрироваться",() -> {});
        submit.setOnClickListener(v -> {
            String display=name.getText().toString().trim(),email=mail.getText().toString().trim();
            String secret=pass.getText().toString();
            if (display.isEmpty() || !android.util.Patterns.EMAIL_ADDRESS.matcher(email).matches() || secret.length()<8 || secret.length()>128) {
                status.setText("Укажите имя, почту и пароль от 8 до 128 символов.");
                return;
            }
            locked=true;
            submit.setEnabled(false);
            pass.setText("");
            status.setText("Создаём аккаунт…");
            Work.worker.execute(() -> {
                try {
                    new WaevueApi().register(display,email,secret);
                    context.runOnUiThread(() -> {
                        if (!showing()) return;
                        locked=false;
                        close();
                        Toast.makeText(context,"Аккаунт создан. Войдите в Waevue.",Toast.LENGTH_LONG).show();
                        context.account.act();
                    });
                } catch (Exception e) {
                    context.runOnUiThread(() -> {
                        locked=false;
                        submit.setEnabled(true);
                        status.setText(e instanceof ApiFailure && ((ApiFailure)e).status==422?
                                "Эта почта уже используется.":"Регистрация не удалась. Проверьте данные и соединение.");
                    });
                }
            });
        });
    }
}
