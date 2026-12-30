package app.waevue.demo.updates;

import android.content.Context;
import android.content.pm.ProviderInfo;
import app.waevue.demo.BuildConfig;
import java.io.*;
import java.util.Arrays;
import org.json.JSONObject;

public final class UpdateTest {
    public static void run(Context context) throws Exception {
        JSONObject latest=new JSONObject().put("version",BuildConfig.VERSION_NAME)
                .put("url","http://example.org/update.apk");
        JSONObject reply=new JSONObject().put("latest",latest);
        if (UpdateCheck.release(reply)!=null) throw new AssertionError("Already current");
        reply.put("updateAvailable",true);
        if (!UpdateCheck.release(reply).url.isEmpty()) throw new AssertionError("Plain HTTP accepted");
        latest.put("url","https://example.org/update.apk");
        UpdateCheck.Release release=UpdateCheck.release(reply);
        if (!release.url.equals(latest.getString("url"))) throw new AssertionError("HTTPS rejected");
        File installed=new File(context.getApplicationInfo().sourceDir);
        if (UpdateDownload.valid(context,installed,release)) throw new AssertionError("Same build accepted");
        ProviderInfo provider=context.getPackageManager().resolveContentProvider(UpdateProvider.URI.getAuthority(),0);
        if (provider==null || provider.exported || !provider.grantUriPermissions)
            throw new AssertionError("Unsafe update provider");
        try {
            context.getContentResolver().openFileDescriptor(UpdateProvider.URI,"w");
            throw new AssertionError("Write access");
        } catch (FileNotFoundException expected) {}
        byte[] source=new byte[70000];
        Arrays.fill(source,(byte)7);
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        UpdateDownload.copy(new ByteArrayInputStream(source),out,source.length,n -> {});
        if (!Arrays.equals(source,out.toByteArray())) throw new AssertionError("Damaged download");
        for (int length:new int[]{source.length-1,source.length+1}) {
            try {
                UpdateDownload.copy(new ByteArrayInputStream(source),out,length,n -> {});
                throw new AssertionError("Wrong length accepted");
            } catch (IOException expected) {}
        }
    }
}
