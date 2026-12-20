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

/** Encrypted-at-rest standing preferences. AES-256-GCM with its own
 *  Android Keystore key (separate from Logs/notes/routines),
 *  app-private file, allowBackup=false. Whole-file atomic rewrite
 *  per mutation; corrupt/tampered lines are skipped (GCM auth).
 *  Every entry is re-validated by CustomLogic on load and again in
 *  modelBlock(), so this store is never a trust-boundary bypass:
 *  a preference can steer style/choices, never weaken safety. */
public final class PrefStore {
    private static final String KEY_ALIAS = "localagent-prefs-v1";
    private final File file;

    public PrefStore(Context ctx) {
        file = new File(ctx.getFilesDir(), "prefs.enc");
    }

    public static final class Entry {
        public final String text;
        public final long createdMs;
        Entry(String text, long createdMs) {
            this.text = text; this.createdMs = createdMs;
        }
        JSONObject toJson() throws Exception {
            JSONObject o = new JSONObject();
            o.put("t", text); o.put("c", createdMs);
            return o;
        }
        static Entry fromJson(JSONObject o) {
            return new Entry(o.optString("t"), o.optLong("c"));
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

    /** All valid preferences, oldest first (the order the user
     *  numbered them in). Invalid/tampered entries are dropped. */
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
                    if (CustomLogic.validate(e.text) == null)
                        out.add(new Entry(e.text.trim(), e.createdMs));
                } catch (Exception ignored) { /* skip corrupt record */ }
            }
        } catch (Exception ignored) {}
        out.sort((a, b) -> Long.compare(a.createdMs, b.createdMs));
        return out;
    }

    /** Preference texts, oldest first. */
    public synchronized List<String> texts() {
        List<String> out = new ArrayList<>();
        for (Entry e : loadAll()) out.add(e.text);
        return out;
    }

    /** Add one preference. Returns null on success, else a
     *  user-facing error. Caller validates with CustomLogic first;
     *  duplicates (canonical match) are refused, not doubled. */
    public synchronized String add(String text) {
        List<Entry> all = loadAll();
        String k = CustomLogic.key(text);
        for (Entry e : all)
            if (CustomLogic.key(e.text).equals(k))
                return "That preference is already saved.";
        if (all.size() >= CustomLogic.MAX_PREFS)
            return "You already have " + CustomLogic.MAX_PREFS
                    + " preferences (the local cap). Forget one first.";
        all.add(new Entry(text.trim(), System.currentTimeMillis()));
        return rewrite(all) ? null
                : "Couldn't save (encrypted storage error). "
                  + "Nothing was stored.";
    }

    /** Delete the entry at 0-based index; returns it or null. */
    public synchronized Entry deleteAt(int index) {
        List<Entry> all = loadAll();
        if (index < 0 || index >= all.size()) return null;
        Entry e = all.remove(index);
        return rewrite(all) ? e : null;
    }

    /** Delete all; returns how many were removed (-1 on error). */
    public synchronized int clearAll() {
        int n = loadAll().size();
        return rewrite(new ArrayList<>()) ? n : -1;
    }

    private boolean rewrite(List<Entry> entries) {
        try {
            File tmp = new File(file.getParent(), "prefs.enc.tmp");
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
