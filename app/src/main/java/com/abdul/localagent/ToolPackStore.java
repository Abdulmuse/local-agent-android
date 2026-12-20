package com.abdul.localagent;

import android.content.Context;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Installed tool packs on disk: app-private files, one JSON + one
 *  pinned SHA-256 sidecar per pack. Every load re-hashes and
 *  re-validates (ToolPackLogic); a tampered/corrupt pack is skipped
 *  and counted, never used. Packs are data only — see ToolPackLogic. */
public final class ToolPackStore {
    private final File dir;

    public ToolPackStore(Context ctx) {
        dir = new File(ctx.getFilesDir(), "toolpacks");
    }

    public static final class Loaded {
        public final List<ToolPackLogic.Pack> packs = new ArrayList<>();
        public int refused; // tampered/corrupt files skipped
    }

    public synchronized Loaded loadAll() {
        Loaded out = new Loaded();
        File[] files = dir.listFiles((d, n) -> n.endsWith(".json"));
        if (files == null) return out;
        for (File f : files) {
            try {
                if (f.length() > ToolPackLogic.MAX_BYTES) {
                    out.refused++; continue;
                }
                byte[] bytes = readAll(f);
                String expected = readText(new File(dir,
                        f.getName().replace(".json", ".sha256")));
                if (expected == null
                        || !DownloadPolicy.hashMatches(sha256(bytes),
                                expected.trim())) {
                    out.refused++; continue;
                }
                ToolPackLogic.Parsed p = ToolPackLogic.parse(
                        new String(bytes, StandardCharsets.UTF_8));
                if (p.pack == null
                        || !f.getName().equals(p.pack.id + ".json")) {
                    out.refused++; continue;
                }
                out.packs.add(p.pack);
            } catch (Exception e) {
                out.refused++;
            }
        }
        out.packs.sort((a, b) -> a.id.compareTo(b.id));
        return out;
    }

    public synchronized ToolPackLogic.Pack find(String idOrName) {
        String q = ToolPackLogic.key(idOrName);
        for (ToolPackLogic.Pack p : loadAll().packs)
            if (p.id.equals(idOrName == null ? ""
                    : idOrName.trim().toLowerCase(Locale.ROOT))
                    || ToolPackLogic.key(p.name).equals(q))
                return p;
        return null;
    }

    public synchronized String hashOf(String packId) {
        String h = readText(new File(dir, packId + ".sha256"));
        return h == null ? "" : h.trim();
    }

    /** Install already-validated pack bytes. Returns null on success,
     *  else a user-facing error. Same id replaces (after the caller's
     *  confirmation); unit conflicts with other packs are refused. */
    public synchronized String install(byte[] bytes,
                                       ToolPackLogic.Pack pack) {
        if (bytes.length > ToolPackLogic.MAX_BYTES)
            return "Pack is larger than 256 KB — not installed.";
        Loaded cur = loadAll();
        boolean replacing = false;
        for (ToolPackLogic.Pack p : cur.packs)
            if (p.id.equals(pack.id)) replacing = true;
        if (!replacing && cur.packs.size() >= ToolPackLogic.MAX_PACKS)
            return "You already have " + ToolPackLogic.MAX_PACKS
                    + " tool packs (the local cap). Delete one first.";
        String conflict = ToolPackLogic.conflictWith(pack, cur.packs);
        if (conflict != null) return "Not installed: " + conflict + ".";
        try {
            dir.mkdirs();
            File tmp = new File(dir, pack.id + ".json.tmp");
            try (FileOutputStream o = new FileOutputStream(tmp)) {
                o.write(bytes);
            }
            File dest = new File(dir, pack.id + ".json");
            if (dest.exists()) dest.delete();
            if (!tmp.renameTo(dest)) {
                tmp.delete();
                return "Couldn't save the pack. Nothing was installed.";
            }
            try (FileOutputStream o = new FileOutputStream(
                    new File(dir, pack.id + ".sha256"))) {
                o.write(sha256(bytes).getBytes(StandardCharsets.UTF_8));
            }
            return null;
        } catch (Exception e) {
            return "Couldn't save the pack (" + e.getClass()
                    .getSimpleName() + "). Nothing was installed.";
        }
    }

    public synchronized boolean delete(String packId) {
        boolean a = new File(dir, packId + ".json").delete();
        new File(dir, packId + ".sha256").delete();
        return a;
    }

    public static String sha256(byte[] bytes) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        StringBuilder hex = new StringBuilder();
        for (byte b : md.digest(bytes))
            hex.append(String.format(Locale.ROOT, "%02x", b));
        return hex.toString();
    }

    private static byte[] readAll(File f) throws Exception {
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[(int) f.length()];
            int off = 0, n;
            while (off < buf.length
                    && (n = in.read(buf, off, buf.length - off)) > 0)
                off += n;
            if (off != buf.length) throw new java.io.IOException("short");
            return buf;
        }
    }

    private static String readText(File f) {
        try {
            if (!f.exists() || f.length() > 256) return null;
            return new String(readAll(f), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;
        }
    }
}
