package app.waevue.demo.storage;

import app.waevue.demo.Engine;
import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import java.io.*;
import java.nio.file.*;
import java.security.*;
import java.util.Arrays;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;

public final class Profiles {
    private static final String KEY = "waevue.profiles.v1";

    private static File file(Context context, int slot) {
        return new File(context.getNoBackupFilesDir(), "server-" + slot);
    }

    public static boolean exists(Context context, int slot) {
        return file(context, slot).isFile();
    }

    public static boolean remove(Context context, int slot) {
        return file(context, slot).delete();
    }

    private static synchronized SecretKey key() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (store.containsAlias(KEY)) return (SecretKey) store.getKey(KEY, null);
        KeyGenerator generator = KeyGenerator.getInstance("AES", "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(KEY,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build());
        return generator.generateKey();
    }

    public static boolean save(Context c, int slot, byte[] raw) throws Exception {
        try {
            if (!Engine.run(-1, GeoFiles.directory(c), raw)) return false;
            write(c, slot, raw);
            return true;
        } finally { Arrays.fill(raw, (byte)0); }
    }

    public static synchronized void write(Context c, int slot, byte[] raw) throws Exception {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key());
            cipher.updateAAD(new byte[]{(byte)slot});
            File dest = file(c, slot);
            File temp = new File(dest.getPath() + ".new");
            try (FileOutputStream out = new FileOutputStream(temp)) {
                out.write(cipher.getIV());
                out.write(cipher.doFinal(raw));
                out.getFD().sync();
            }
            Files.move(temp.toPath(), dest.toPath(), StandardCopyOption.ATOMIC_MOVE);
    }

    public static byte[] read(Context c, int slot) throws Exception {
        byte[] encrypted = Files.readAllBytes(file(c, slot).toPath());
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, encrypted, 0, 12));
        cipher.updateAAD(new byte[]{(byte)slot});
        return cipher.doFinal(encrypted, 12, encrypted.length - 12);
    }

    public static boolean start(Context c, int slot, int fd) throws Exception {
        byte[] raw = read(c, slot);
        try { return Engine.run(fd, GeoFiles.directory(c), raw); }
        finally { Arrays.fill(raw, (byte)0); }
    }
}
