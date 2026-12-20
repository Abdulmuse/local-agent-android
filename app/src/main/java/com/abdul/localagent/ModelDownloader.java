package com.abdul.localagent;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/** THE ONLY network code in the app. the maintainer approved internet solely for
 *  user-tapped model downloads. Hard restrictions, all in this class:
 *  - Started only from an explicit button tap in MainActivity; never
 *    background, never automatic, never on launch.
 *  - HTTPS only; every URL and every redirect hop validated against
 *    DownloadPolicy's host allow-list before connecting.
 *  - GET only. No cookies, no auth, no analytics/telemetry, no request
 *    body, nothing about the user/device is sent (User-Agent is a fixed
 *    app string).
 *  - Downloads to a .part file with Range resume; SHA-256 verified
 *    against the pinned catalog hash before the file is accepted.
 *    Mismatch = file deleted, fail closed.
 *  Grep-verifiable: HttpURLConnection/socket appear nowhere else. */
public final class ModelDownloader {
    public interface Progress {
        void onProgress(long doneBytes, long totalBytes, String fileLabel);
        void onDone(String message);
        void onError(String message);
    }

    private final AtomicBoolean pauseRequested = new AtomicBoolean(false);
    private final AtomicBoolean cancelRequested = new AtomicBoolean(false);
    private volatile boolean running = false;

    public boolean isRunning() { return running; }
    public void pause() { pauseRequested.set(true); }
    public void cancel() { cancelRequested.set(true); }

    /** One file to fetch: direct URL, pinned SHA-256, expected size,
     *  destination (final model file; .part sibling while downloading). */
    public static final class Spec {
        public final String label, url, sha256;
        public final long sizeBytes;
        /** >0: exact size unknown (tool packs); refuse anything larger.
         *  The pinned SHA-256 remains the acceptance gate either way. */
        public final long maxBytes;
        public final File dest;
        public Spec(String label, String url, String sha256,
                    long sizeBytes, File dest) {
            this(label, url, sha256, sizeBytes, 0, dest);
        }
        public Spec(String label, String url, String sha256,
                    long sizeBytes, long maxBytes, File dest) {
            this.label = label; this.url = url; this.sha256 = sha256;
            this.sizeBytes = sizeBytes; this.maxBytes = maxBytes;
            this.dest = dest;
        }
    }

    /** Download all specs sequentially on a background thread. */
    public void start(java.util.List<Spec> specs, Progress cb) {
        if (running) { cb.onError("A download is already running."); return; }
        pauseRequested.set(false);
        cancelRequested.set(false);
        running = true;
        new Thread(() -> {
            try {
                for (Spec sp : specs) {
                    String r = downloadOne(sp, cb);
                    if (r != null) { // paused / cancelled / error message
                        cb.onError(r);
                        return;
                    }
                }
                cb.onDone("Download complete and SHA-256 verified.");
            } catch (Exception e) {
                cb.onError("Download failed: " + e.getMessage());
            } finally {
                running = false;
            }
        }, "model-download").start();
    }

    /** Returns null on verified success, else a user-facing reason. */
    private String downloadOne(Spec sp, Progress cb) throws Exception {
        String reject = DownloadPolicy.rejectReason(sp.url);
        if (reject != null)
            return "Refused download (" + reject + "): " + sp.label;
        sp.dest.getParentFile().mkdirs();
        File part = new File(sp.dest.getParentFile(),
                sp.dest.getName() + ".part");
        long have = part.exists() ? part.length() : 0;
        long cap = sp.maxBytes > 0 ? sp.maxBytes : sp.sizeBytes;
        if (have > cap) { part.delete(); have = 0; }
        if (sp.maxBytes == 0 && have == sp.sizeBytes && sp.sizeBytes > 0) {
            return verifyAndAccept(sp, part);
        }

        String url = sp.url;
        HttpURLConnection conn = null;
        for (int hop = 0; hop < 6; hop++) {
            String rj = DownloadPolicy.rejectReason(url);
            if (rj != null)
                return "Refused redirect (" + rj + ") for " + sp.label
                        + ". Nothing was downloaded from there.";
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setRequestMethod("GET");
            conn.setInstanceFollowRedirects(false); // validate each hop
            conn.setConnectTimeout(20_000);
            conn.setReadTimeout(60_000);
            conn.setRequestProperty("User-Agent", "LocalAgent/1.0");
            conn.setRequestProperty("Accept", "application/octet-stream");
            if (have > 0)
                conn.setRequestProperty("Range", "bytes=" + have + "-");
            int code = conn.getResponseCode();
            if (code == 301 || code == 302 || code == 303
                    || code == 307 || code == 308) {
                String loc = conn.getHeaderField("Location");
                conn.disconnect();
                if (loc == null) return "Redirect without location for "
                        + sp.label;
                url = new URL(new URL(url), loc).toString();
                continue;
            }
            if (code == 416 && have > 0) { // range unsatisfiable: restart
                conn.disconnect();
                part.delete();
                return downloadOne(sp, cb);
            }
            if (code != 200 && code != 206) {
                conn.disconnect();
                return "Server returned HTTP " + code + " for " + sp.label;
            }
            if (code == 200 && have > 0) have = 0; // server ignored Range
            long declared = conn.getContentLengthLong();
            if (declared > 0 && have + declared > cap) {
                conn.disconnect();
                part.delete();
                return "Refused " + sp.label + ": server declares "
                        + declared + " bytes, over the " + cap
                        + "-byte cap. Nothing was installed.";
            }
            break;
        }
        if (conn == null) return "Too many redirects for " + sp.label;

        long done = have;
        try (InputStream in = conn.getInputStream();
             FileOutputStream out = new FileOutputStream(part, have > 0)) {
            byte[] buf = new byte[1 << 18];
            int n;
            long lastReport = 0;
            while ((n = in.read(buf)) > 0) {
                if (cancelRequested.get()) {
                    part.delete();
                    return "Download cancelled; partial file deleted.";
                }
                if (pauseRequested.get()) {
                    return "Paused at " + mb(done) + " / "
                            + mb(sp.sizeBytes) + " — tap Install again "
                            + "to resume where it left off.";
                }
                out.write(buf, 0, n);
                done += n;
                if (done > cap) {
                    part.delete();
                    return "Refused " + sp.label + ": download exceeded "
                            + "the " + cap + "-byte cap; partial file "
                            + "deleted, nothing installed.";
                }
                long now = System.currentTimeMillis();
                if (now - lastReport > 400) {
                    lastReport = now;
                    cb.onProgress(done, sp.sizeBytes, sp.label);
                }
            }
        } finally {
            conn.disconnect();
        }
        cb.onProgress(done, sp.sizeBytes, sp.label);
        if (sp.maxBytes == 0 && done != sp.sizeBytes) {
            return "Download incomplete (" + mb(done) + " / "
                    + mb(sp.sizeBytes) + ") for " + sp.label
                    + ". Tap Install again to resume.";
        }
        if (done == 0) {
            part.delete();
            return "Download was empty for " + sp.label
                    + ". Nothing was installed.";
        }
        return verifyAndAccept(sp, part);
    }

    /** SHA-256 gate, fail closed: mismatch deletes the file. */
    private String verifyAndAccept(Spec sp, File part) throws Exception {
        String actual = sha256(part);
        if (!DownloadPolicy.hashMatches(actual, sp.sha256)) {
            part.delete();
            return "⚠ SHA-256 mismatch for " + sp.label
                    + " — file deleted, nothing installed. Expected "
                    + sp.sha256.substring(0, 16) + "…, got "
                    + actual.substring(0, 16) + "….";
        }
        if (sp.dest.exists()) sp.dest.delete();
        if (!part.renameTo(sp.dest))
            return "Verified but couldn't move " + sp.label + " into place.";
        return null;
    }

    public static String sha256(File f) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (InputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[1 << 20];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
        }
        StringBuilder hex = new StringBuilder();
        for (byte b : md.digest())
            hex.append(String.format(Locale.ROOT, "%02x", b));
        return hex.toString();
    }

    private static String mb(long bytes) {
        return String.format(Locale.ROOT, "%.0f MB", bytes / 1048576.0);
    }
}
