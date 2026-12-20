package com.abdul.localagent;

import java.net.URI;
import java.util.Locale;

/** Pure-Java download policy: the ONLY network destinations this app may
 *  ever contact. the maintainer approved internet solely for user-tapped model
 *  downloads. HTTPS only, GET only (enforced in ModelDownloader),
 *  host allow-list verified against HuggingFace's actual redirect chain
 *  (huggingface.co -> us.aws.cdn.hf.co, 2026-12-20). Android cannot
 *  enforce domains at OS level; this auditable code is the enforcement,
 *  and ModelDownloader is the only HTTP/socket user in the app. */
public final class DownloadPolicy {
    private DownloadPolicy() {}

    public static boolean hostAllowed(String host) {
        if (host == null) return false;
        String h = host.toLowerCase(Locale.ROOT);
        return h.equals("huggingface.co")
                || h.equals("cdn-lfs.huggingface.co")
                || h.equals("cas-bridge.xethub.hf.co")
                || h.endsWith(".cdn.hf.co")      // us.aws.cdn.hf.co etc.
                || h.endsWith(".xethub.hf.co");
    }

    /** Validate a URL (initial or any redirect hop) before connecting. */
    public static boolean urlAllowed(String url) {
        if (url == null) return false;
        try {
            URI u = new URI(url);
            return "https".equalsIgnoreCase(u.getScheme())
                    && hostAllowed(u.getHost())
                    && u.getUserInfo() == null
                    && (u.getPort() == -1 || u.getPort() == 443);
        } catch (Exception e) {
            return false;
        }
    }

    public static String rejectReason(String url) {
        if (url == null) return "empty URL";
        try {
            URI u = new URI(url);
            if (!"https".equalsIgnoreCase(u.getScheme()))
                return "not HTTPS: " + u.getScheme();
            if (!hostAllowed(u.getHost()))
                return "host not allow-listed: " + u.getHost();
            if (u.getUserInfo() != null) return "credentials in URL refused";
            if (u.getPort() != -1 && u.getPort() != 443)
                return "non-standard port refused: " + u.getPort();
            return null;
        } catch (Exception e) {
            return "unparseable URL";
        }
    }

    /** Hash gate: fail closed. Null/empty expected hash never passes. */
    public static boolean hashMatches(String actualSha256,
                                      String expectedSha256) {
        if (actualSha256 == null || expectedSha256 == null) return false;
        if (expectedSha256.length() != 64) return false;
        return actualSha256.equalsIgnoreCase(expectedSha256);
    }
}
