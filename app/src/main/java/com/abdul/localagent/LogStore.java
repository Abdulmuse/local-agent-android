package com.abdul.localagent;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import org.json.JSONArray;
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

/** Encrypted-at-rest session logs. AES-256-GCM, key in Android Keystore
 *  (hardware-backed where available), app-private file, allowBackup=false.
 *  No screenshots are ever stored. Retention purge rewrites the file
 *  without expired sessions; deleting the app/key crypto-shreds the rest.
 *  Logs are ONLY shown in the Logs tab — never popped up after a command. */
public final class LogStore {
    private static final String KEY_ALIAS = "localagent-logs-v1";
    private final File file;
    private final SharedPreferences prefs;

    public LogStore(Context ctx) {
        file = new File(ctx.getFilesDir(), "logs.enc");
        prefs = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE);
    }

    public int retentionDays() { return prefs.getInt("retention_days", 7); }
    public void setRetentionDays(int d) { prefs.edit().putInt("retention_days", d).apply(); }

    public static final class Session {
        public long startMs = System.currentTimeMillis();
        public String command = "";
        public String outcome = "";
        public final List<String> actions = new ArrayList<>();
        public final List<String> flags = new ArrayList<>();
        public final List<String> apps = new ArrayList<>();
        /** Latency entries "path=ms" (LatencyLogic vocabulary only —
         *  no user text can enter). Shown in the Logs Speed card. */
        public final List<String> timings = new ArrayList<>();
        public void timing(String path, long ms) {
            String e = LatencyLogic.entry(path, ms);
            if (e != null && timings.size() < LatencyLogic.MAX_ENTRIES)
                timings.add(e);
        }
        public void action(String text, String source, long latencyMs, String result) {
            actions.add(Redactor.redact(text) + "  [" + source + ", " + latencyMs
                    + "ms] -> " + Redactor.redact(result));
        }
        public void flag(String reason) { flags.add("⚠ " + Redactor.redact(reason)); }
        public String summary() {
            StringBuilder b = new StringBuilder();
            b.append(new java.util.Date(startMs)).append("\nCommand: ")
             .append(Redactor.redact(command)).append("\nOutcome: ").append(outcome);
            if (!apps.isEmpty()) b.append("\nApps visited: ").append(String.join(", ", apps));
            String tl = LatencyLogic.sessionLine(timings);
            if (!tl.isEmpty()) b.append("\nTiming: ").append(tl);
            b.append("\nActions (").append(actions.size()).append("):");
            for (String a : actions) b.append("\n  • ").append(a);
            if (!flags.isEmpty()) {
                b.append("\nSketchy/unnecessary flags (").append(flags.size()).append("):");
                for (String f : flags) b.append("\n  ").append(f);
            }
            return b.toString();
        }
        JSONObject toJson() throws Exception {
            JSONObject o = new JSONObject();
            o.put("start", startMs); o.put("command", Redactor.redact(command));
            o.put("outcome", outcome);
            o.put("actions", new JSONArray(actions));
            o.put("flags", new JSONArray(flags));
            o.put("apps", new JSONArray(apps));
            o.put("timings", new JSONArray(timings));
            return o;
        }
        static Session fromJson(JSONObject o) throws Exception {
            Session s = new Session();
            s.startMs = o.optLong("start"); s.command = o.optString("command");
            s.outcome = o.optString("outcome");
            JSONArray a = o.optJSONArray("actions");
            if (a != null) for (int i = 0; i < a.length(); i++) s.actions.add(a.optString(i));
            JSONArray f = o.optJSONArray("flags");
            if (f != null) for (int i = 0; i < f.length(); i++) s.flags.add(f.optString(i));
            JSONArray ap = o.optJSONArray("apps");
            if (ap != null) for (int i = 0; i < ap.length(); i++) s.apps.add(ap.optString(i));
            JSONArray tm = o.optJSONArray("timings");
            if (tm != null) for (int i = 0; i < tm.length()
                    && s.timings.size() < LatencyLogic.MAX_ENTRIES; i++) {
                String e = tm.optString(i);
                if (LatencyLogic.parseEntry(e) != null) s.timings.add(e);
            }
            return s;
        }
    }

    private SecretKey key() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (ks.containsAlias(KEY_ALIAS)) {
            return ((KeyStore.SecretKeyEntry) ks.getEntry(KEY_ALIAS, null)).getSecretKey();
        }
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
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, all, 0, 12));
        return new String(c.doFinal(all, 12, all.length - 12), StandardCharsets.UTF_8);
    }

    public synchronized void append(Session s) {
        try (FileOutputStream out = new FileOutputStream(file, true)) {
            out.write((encryptLine(s.toJson().toString()) + "\n")
                    .getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) { /* logging must never crash the agent */ }
    }

    public synchronized List<Session> loadAll() {
        List<Session> out = new ArrayList<>();
        if (!file.exists()) return out;
        try (BufferedReader r = new BufferedReader(new InputStreamReader(
                new FileInputStream(file), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (line.trim().isEmpty()) continue;
                try { out.add(Session.fromJson(new JSONObject(decryptLine(line.trim())))); }
                catch (Exception ignored) { /* skip corrupt/tampered record */ }
            }
        } catch (Exception ignored) {}
        out.sort((a, b) -> Long.compare(b.startMs, a.startMs)); // newest first
        return out;
    }

    /** Auto-delete expired sessions. Called on launch, on log write, and by
     *  a daily alarm. Returns how many were deleted. */
    public synchronized int purgeExpired() {
        long cutoff = System.currentTimeMillis()
                - retentionDays() * 24L * 60 * 60 * 1000;
        List<Session> all = loadAll();
        List<Session> keep = new ArrayList<>();
        for (Session s : all) if (s.startMs >= cutoff) keep.add(s);
        int deleted = all.size() - keep.size();
        if (deleted > 0) rewrite(keep);
        return deleted;
    }

    public synchronized void deleteAll() { rewrite(new ArrayList<>()); }

    private void rewrite(List<Session> sessions) {
        try {
            File tmp = new File(file.getParent(), "logs.enc.tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                for (Session s : sessions) {
                    out.write((encryptLine(s.toJson().toString()) + "\n")
                            .getBytes(StandardCharsets.UTF_8));
                }
            }
            if (!tmp.renameTo(file)) { tmp.delete(); }
        } catch (Exception ignored) {}
    }
}
