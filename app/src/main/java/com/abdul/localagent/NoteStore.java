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

/** Encrypted-at-rest local notes + reminders. AES-256-GCM with its own
 *  Android Keystore key (separate from the Logs key, so deleting one
 *  store never affects the other), app-private file, allowBackup=false.
 *  Notes are user data kept until the user deletes them — unlike Logs
 *  they do NOT auto-expire. Every mutation rewrites the whole file
 *  atomically (tmp + rename); counts are capped in NotesLogic.
 *  Failures are reported to the caller, never silently faked. */
public final class NoteStore {
    private static final String KEY_ALIAS = "localagent-notes-v1";
    private final File file;

    public NoteStore(Context ctx) {
        file = new File(ctx.getFilesDir(), "notes.enc");
    }

    public static final class Entry {
        public final boolean reminder;
        public final String text;
        public final long createdMs;
        public final long dueMs; // reminders only, else 0
        Entry(boolean reminder, String text, long createdMs, long dueMs) {
            this.reminder = reminder; this.text = text;
            this.createdMs = createdMs; this.dueMs = dueMs;
        }
        JSONObject toJson() throws Exception {
            JSONObject o = new JSONObject();
            o.put("r", reminder); o.put("t", text);
            o.put("c", createdMs); o.put("d", dueMs);
            return o;
        }
        static Entry fromJson(JSONObject o) {
            return new Entry(o.optBoolean("r"), o.optString("t"),
                    o.optLong("c"), o.optLong("d"));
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

    /** All entries, newest first. Corrupt/tampered lines are skipped
     *  (GCM auth failure) rather than crashing or returning garbage. */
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
                    if (!e.text.isEmpty()) out.add(e);
                } catch (Exception ignored) { /* skip corrupt record */ }
            }
        } catch (Exception ignored) {}
        out.sort((a, b) -> Long.compare(b.createdMs, a.createdMs));
        return out;
    }

    public synchronized List<Entry> notes() { return filter(false); }
    public synchronized List<Entry> reminders() { return filter(true); }

    private List<Entry> filter(boolean reminder) {
        List<Entry> out = new ArrayList<>();
        for (Entry e : loadAll()) if (e.reminder == reminder) out.add(e);
        if (reminder) out.sort((a, b) -> Long.compare(a.dueMs, b.dueMs));
        return out;
    }

    /** Add an entry. Returns null on success, else a user-facing error. */
    public synchronized String add(boolean reminder, String text, long dueMs) {
        List<Entry> all = loadAll();
        long count = all.stream().filter(e -> e.reminder == reminder).count();
        int cap = reminder ? NotesLogic.MAX_REMINDERS : NotesLogic.MAX_NOTES;
        if (count >= cap)
            return "You already have " + cap + (reminder ? " reminders"
                    : " notes") + " (the local cap). Delete some first.";
        all.add(new Entry(reminder, text, System.currentTimeMillis(), dueMs));
        return rewrite(all) ? null
                : "Couldn't save (encrypted storage error). Nothing was stored.";
    }

    /** Delete the entry at 0-based {@code index} within notes() or
     *  reminders() ordering. Returns deleted text, or null on failure. */
    public synchronized String deleteAt(boolean reminder, int index) {
        List<Entry> view = filter(reminder);
        if (index < 0 || index >= view.size()) return null;
        Entry target = view.get(index);
        List<Entry> all = loadAll();
        // Identity by content+timestamps: entries are value objects and
        // the view came from a fresh load, so match on all fields and
        // remove only the first exact match.
        for (int i = 0; i < all.size(); i++) {
            Entry e = all.get(i);
            if (e.reminder == target.reminder && e.text.equals(target.text)
                    && e.createdMs == target.createdMs
                    && e.dueMs == target.dueMs) {
                all.remove(i);
                return rewrite(all) ? target.text : null;
            }
        }
        return null;
    }

    private boolean rewrite(List<Entry> entries) {
        try {
            File tmp = new File(file.getParent(), "notes.enc.tmp");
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
