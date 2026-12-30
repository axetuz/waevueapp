package app.waevue.demo.updates;

import android.content.Context;
import android.content.pm.*;
import android.os.Build;
import app.waevue.demo.network.Http;
import java.io.*;
import java.net.URL;
import java.util.Arrays;
import javax.net.ssl.HttpsURLConnection;

final class UpdateDownload {
    private static final long LIMIT=256L*1024*1024;
    interface Progress { void received(long bytes); }

    static void prepare(Context context,UpdateCheck.Release release,Progress progress) throws Exception {
        File apk=UpdateProvider.apk(context);
        if (valid(context,apk,release)) return;
        File part=new File(context.getCacheDir(),"update-part.apk");
        try {
            download(release,part,progress);
            if (!valid(context,part,release)) throw new SecurityException();
            if (!part.renameTo(apk)) throw new IOException();
        } finally {
            part.delete();
        }
    }

    private static void download(UpdateCheck.Release release,File part,Progress progress) throws Exception {
        if (release.size>LIMIT) throw new IOException();
        String url=release.url;
        for (int i=0;i<=5;i++) {
            HttpsURLConnection conn=Http.request(url);
            try {
                conn.setRequestProperty("Accept","*/*");
                conn.setRequestProperty("Accept-Encoding","identity");
                int status=conn.getResponseCode();
                if (status==301 || status==302 || status==303 || status==307 || status==308) {
                    url=new URL(conn.getURL(),conn.getHeaderField("Location")).toString();
                    continue;
                }
                long length=conn.getContentLengthLong();
                if (status!=200 || length>LIMIT || (length>=0 && release.size>0 && release.size!=length))
                    throw new IOException();
                try (InputStream in=conn.getInputStream(); OutputStream out=new FileOutputStream(part)) {
                    copy(in,out,release.size>0?release.size:length,progress);
                }
                return;
            } finally {
                conn.disconnect();
            }
        }
        throw new IOException();
    }

    static void copy(InputStream in,OutputStream out,long expected,Progress progress) throws IOException {
        byte[] buffer=new byte[65536];
        long total=0;
        int n;
        while ((n=in.read(buffer))!=-1) {
            total+=n;
            if (total>LIMIT || (expected>0 && total>expected)) throw new IOException();
            out.write(buffer,0,n);
            progress.received(total);
        }
        if (total==0 || (expected>0 && total!=expected)) throw new IOException();
    }

    @SuppressWarnings("deprecation")
    static boolean valid(Context context,File file,UpdateCheck.Release release) throws Exception {
        if (!file.isFile() || (release.size>0 && file.length()!=release.size)) return false;
        PackageManager pm=context.getPackageManager();
        int flags=Build.VERSION.SDK_INT>=28?PackageManager.GET_SIGNING_CERTIFICATES:PackageManager.GET_SIGNATURES;
        PackageInfo next=pm.getPackageArchiveInfo(file.getPath(),flags);
        if (next==null || !context.getPackageName().equals(next.packageName)
                || !release.version.equals(next.versionName)) return false;
        PackageInfo current=pm.getPackageInfo(context.getPackageName(),flags);
        if (Build.VERSION.SDK_INT>=28) {
            return next.getLongVersionCode()>current.getLongVersionCode()
                    && next.signingInfo!=null && current.signingInfo!=null
                    && sameSigners(current.signingInfo.getApkContentsSigners(),next.signingInfo.getApkContentsSigners());
        }
        return next.versionCode>current.versionCode && sameSigners(current.signatures,next.signatures);
    }

    private static boolean sameSigners(Signature[] current,Signature[] next) {
        return current!=null && current.length>0 && Arrays.equals(current,next);
    }
}
