package app.waevue.demo.account;

import app.waevue.demo.MainActivity;
import app.waevue.demo.R;
import app.waevue.demo.network.ApiFailure;
import app.waevue.demo.network.WaevueApi;
import app.waevue.demo.storage.Work;
import app.waevue.demo.ui.Submenu;
import android.content.*;
import android.graphics.Bitmap;
import android.net.Uri;
import android.view.*;
import android.widget.*;
import java.io.*;
import org.json.*;

public final class AccountSettings extends Submenu {
    static final int PICK=308;
    private final WaevueApi api=new WaevueApi();
    private TextView submit;
    private ImageView image;
    private TextView status,email,pick,remove;
    private EditText name,username;
    private String id,originalName,originalUsername;
    private Bitmap replacement;
    private boolean delete;

    AccountSettings(MainActivity context) {super(context,"Настройки аккаунта");}

    public void show() {
        LinearLayout form=body;
        gap(14);
        image=new ImageView(context);
        image.setBackground(rounded(0xff333333,44));
        image.setClipToOutline(true);
        image.setImageResource(R.drawable.mark);
        image.setContentDescription("Аватар");
        form.addView(image,dp(88),dp(88));
        LinearLayout actions=new LinearLayout(context);
        pick=label("Выбрать фото",15);
        remove=label("Удалить",15);
        actions.addView(pick,new LinearLayout.LayoutParams(0,dp(48),1));
        actions.addView(remove,new LinearLayout.LayoutParams(0,dp(48),1));
        form.addView(actions,FULL,WRAP);
        pick.setOnClickListener(v -> {
            try {
                context.startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                        .addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"),PICK);
            } catch (ActivityNotFoundException e) {status.setText("Нет приложения для выбора фото");}
        });
        remove.setOnClickListener(v -> {
            replacement=null;
            delete=true;
            image.setImageResource(R.drawable.mark);
            status.setText("Аватар будет удалён при сохранении");
        });
        email=label("",14);
        email.setPadding(0,0,0,dp(16));
        form.addView(email,FULL,WRAP);
        heading("Имя");
        name=input("Введите имя","");
        heading("Никнейм");
        username=input("Введите никнейм","");
        status=label("",13);
        status.setMinHeight(dp(44));
        form.addView(status,FULL,WRAP);
        submit=action("Сохранить",this::save);
        secure=true;
        onClose=() -> replacement=null;
        super.show();
        state(true,"Загрузка профиля…");
        Work.worker.execute(this::load);
    }

    void dismiss() { close(); }

    private void state(boolean busy,String message) {
        status.setText(message);
        for (View v:new View[]{pick,remove,name,username,submit})
            v.setEnabled(!busy && id!=null);
    }

    private void post(Runnable action) {
        context.runOnUiThread(() -> {
            if (showing() && !context.isDestroyed()) action.run();
        });
    }

    private void load() {
        try {
            Session session=Session.read(context,Session.SLOT);
            JSONObject user=api.account(session);
            Bitmap avatar=null;
            if (!user.isNull("image")) {
                try {
                    byte[] data=WaevueApi.picture(user.getString("image"));
                    if (data!=null) avatar=Avatar.crop(data);
                } catch (Exception ignored) {}
            }
            Bitmap picture=avatar;
            post(() -> {
                id=session.id;
                originalName=user.optString("name","");
                originalUsername=user.isNull("username")?"":user.optString("username");
                name.setText(originalName);
                username.setText(originalUsername);
                email.setText(user.optString("email","")+(user.optBoolean("emailVerified")?
                        "\nПочта подтверждена":"\nПочта не подтверждена"));
                if (picture!=null) image.setImageBitmap(picture);
                state(false,!user.isNull("image") && picture==null ? "Предпросмотр недоступен" : "");
            });
        } catch (Exception e) {post(() -> state(false,"Не удалось получить профиль. Откройте настройки заново."));}
    }

    void picked(Uri uri) {
        if (!showing() || uri==null || !"content".equals(uri.getScheme())) return;
        state(true,"Обработка фото…");
        Work.worker.execute(() -> {
            try (InputStream input=context.getContentResolver().openInputStream(uri)) {
                Bitmap result=Avatar.crop(Avatar.read(input,16*1024*1024));
                post(() -> {
                    image.setImageBitmap(result);
                    replacement=result;
                    delete=false;
                    state(false,"Фото будет отправлено при сохранении");
                });
            } catch (Exception e) {post(() -> state(false,"Выберите изображение до 16 МБ"));}
        });
    }

    private void save() {
        String display=name.getText().toString().trim();
        String nick=username.getText().toString().trim();
        if (display.isEmpty()) { status.setText("Введите имя"); return; }
        if (!originalUsername.equals(nick) && nick.isEmpty()) { status.setText("Введите никнейм"); return; }
        Bitmap photo=replacement;
        boolean clear=delete;
        state(true,"Сохранение…");
        locked=true;
        Work.worker.execute(() -> {
            boolean changed=false;
            try {
                Session session=Session.read(context,Session.SLOT);
                if (session==null || !session.id.equals(id)) throw new IOException();
                JSONObject updates=new JSONObject();
                if (!originalName.equals(display)) updates.put("name",display);
                if (!originalUsername.equals(nick)) updates.put("username",nick);
                if (updates.length()>0) {
                    api.update(session,updates);
                    changed=true;
                    context.runOnUiThread(() -> {
                        originalName=display;
                        originalUsername=nick;
                        Account.renamed(nick.isEmpty()?display:nick);
                    });
                }
                if (clear || photo!=null) api.avatar(session,clear?null:Avatar.jpeg(photo));
                post(() -> {
                    locked=false;
                    Account.loadDashboard(context);
                    dismiss();
                    Toast.makeText(context,"Профиль сохранён",Toast.LENGTH_SHORT).show();
                });
            } catch (Exception e) {
                String message=changed?"Имя сохранено. Аватар обновить не удалось."
                        : e instanceof ApiFailure && ((ApiFailure)e).status==409
                        ? "Никнейм занят" : "Не удалось сохранить. Проверьте данные и соединение.";
                post(() -> {
                    locked=false;
                    state(false,message);
                });
            }
        });
    }
}
