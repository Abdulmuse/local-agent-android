package com.abdul.localagent;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.List;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Encrypted-at-rest saved routines. AES-256-GCM with its own
 *  Android Keystore key (separate from Logs/notes), app-private
 *  file, allowBackup=false. Whole-file atomic rewrite per mutation;
 *  corrupt/tampered lines are skipped (GCM auth), never executed.
 *  Steps are re-validated by RoutineLogic before every run, so this
 *  store is never a trust boundary bypass. */
public final class RoutineStore {
    private static final String KEY_ALIAS = "localagent-routines-v1";
    private final File file;

    public RoutineStore(Context ctx) {
        file = new File(ctx.getFilesDir(), "routines.enc");
    }

    public static final class Entry {
        public final String name;
        public final String steps;
        public final long createdMs;
        Entry(String name, String steps, long createdMs) {
            this.name = name; this.steps = steps; this.createdMs = createdMs;
        }
        JSONObject toJson() throws Exception {
            JSONObject o = new JSONObject();
            o.put("n", name); o.put("s", steps); o.put("c", createdMs);
            return o;
        }
        static Entry fromJson(JSONObject o) {
            return new Entry(o.optString("n"), o.optString("s"),
                    o.optLong("c"));
        }
    }

    private SecretKey key() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (ks.containsAlias(KEY_ALIAS))
            return ((KeyStore.SecretKeyEntry)
                    ks.getEntry(KEY_ALIAS, null)).getSecretKey();
        KeyGenerator gen = KeyGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        gen.init(new KeyGenParameterSpec.Builder(KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build());
        return gen.generateKey();
    }

    private String encryptLine(String plain) throws Exception {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, key());
        byte[] iv = c.getIV();
        byte[] ct = c.doFinal(plain.getBytes(StandardCharsets.UTF_8));
        byte[] all = new byte[iv.length + ct.length];
        System.arraycopy(iv, 0, all, 0, iv.length);
        System.arraycopy(ct, 0, all, iv.length, ct.length);
        return Base64.encodeToString(all, Base64.NO_WRAP);
    }

    private String decryptLine(String line) throws Exception {
        byte[] all = Base64.decode(line, Base64.NO_WRAP);
        if (all.length <= 12) throw new IllegalArgumentException("short");
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, all, 0, 12));
        return new String(c.doFinal(all, 12, all.length - 12),
                StandardCharsets.UTF_8);
    }

    /** All routines, sorted by name. */
    public synchronized List<Entry> loadAll() {
        List<Entry> out = new ArrayList<>();
        if (!file.exists()) return out;
        try (BufferedReader r = new BufferedReader(new InputStreamReader(
                new FileInputStream(file), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (line.trim().isEmpty()) continue;
                try {
                    Entry e = Entry.fromJson(
                            new JSONObject(decryptLine(line.trim())));
                    if (!e.name.isEmpty() && !e.steps.isEmpty()) out.add(e);
                } catch (Exception ignored) { /* skip corrupt record */ }
            }
        } catch (Exception ignored) {}
        out.sort((a, b) -> RoutineLogic.key(a.name)
                .compareTo(RoutineLogic.key(b.name)));
        return out;
    }

    public synchronized Entry find(String name) {
        String k = RoutineLogic.key(name);
        for (Entry e : loadAll())
            if (RoutineLogic.key(e.name).equals(k)) return e;
        return null;
    }

    /** Create or replace by normalized name. Returns null on success,
     *  else a user-facing error. Caller validates name/steps first. */
    public synchronized String upsert(String name, String steps) {
        List<Entry> all = loadAll();
        String k = RoutineLogic.key(name);
        boolean replacing = false;
        for (int i = 0; i < all.size(); i++)
            if (RoutineLogic.key(all.get(i).name).equals(k)) {
                all.remove(i); replacing = true; break;
            }
        if (!replacing && all.size() >= RoutineLogic.MAX_ROUTINES)
            return "You already have " + RoutineLogic.MAX_ROUTINES
                    + " routines (the local cap). Delete one first.";
        all.add(new Entry(name, steps, System.currentTimeMillis()));
        return rewrite(all) ? null
                : "Couldn't save (encrypted storage error). Nothing was stored.";
    }

    /** Delete by name; returns the deleted entry or null. */
    public synchronized Entry delete(String name) {
        List<Entry> all = loadAll();
        String k = RoutineLogic.key(name);
        for (int i = 0; i < all.size(); i++)
            if (RoutineLogic.key(all.get(i).name).equals(k)) {
                Entry e = all.remove(i);
                return rewrite(all) ? e : null;
            }
        return null;
    }

    private boolean rewrite(List<Entry> entries) {
        try {
            File tmp = new File(file.getParent(), "routines.enc.tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                for (Entry e : entries)
                    out.write((encryptLine(e.toJson().toString()) + "\n")
                            .getBytes(StandardCharsets.UTF_8));
            }
            if (!tmp.renameTo(file)) { tmp.delete(); return false; }
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
