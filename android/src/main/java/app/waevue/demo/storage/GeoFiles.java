package app.waevue.demo.storage;

import android.content.Context;
import java.io.*;
import java.nio.file.*;
import java.security.*;
import javax.crypto.*;

/** The country and site lists of Xray, unpacked from the APK once and checked. */
public final class GeoFiles {
    private GeoFiles() {}

    public static synchronized String directory(Context context) throws Exception {
        File dir = new File(context.getNoBackupFilesDir(), "geo");
        Files.createDirectories(dir.toPath());
        String[] names = {"geoip.dat", "geosite.dat"};
        String[] hashes = {
            "abfb82e23d03573848fd58c2504813a95ad409abec6e2b234f287a69bae54579",
            "422712ea16b3ea2229601edfa58d3f00a2866960e5a9e5132477a22442be03fa"
        };
        for (int i = 0; i < names.length; i++) {
            File dest = new File(dir, names[i]);
            File marker = new File(dir, hashes[i]);
            if (dest.isFile() && marker.isFile() && marker.lastModified() >= dest.lastModified()) continue;
            File temp = new File(dir, names[i] + ".new");
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream input = new DigestInputStream(context.getAssets().open(names[i]), digest)) {
                Files.copy(input, temp.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
            StringBuilder hex = new StringBuilder();
            for (byte b : digest.digest()) hex.append(String.format("%02x", b));
            if (!hashes[i].equals(hex.toString())) throw new IOException();
            Files.move(temp.toPath(), dest.toPath(), StandardCopyOption.ATOMIC_MOVE);
            Files.write(marker.toPath(), new byte[0]);
        }
        return dir.getAbsolutePath();
    }
}
