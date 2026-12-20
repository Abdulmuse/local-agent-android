package com.abdul.localagent;

/**
 * UI detail policy (pure logic, unit-tested).
 *
 * the maintainer's direction (2026-12-20): SIMPLE yet fully customizable — far
 * less text, progressive disclosure, clean home screen, advanced
 * details behind taps. So the default is Simple: essentials only.
 * Detailed restores every explanation. Nothing safety-relevant is
 * ever hidden by Simple: warnings, confirmations, install consent
 * dialogs, hard-deny notices and problem diagnostics always show;
 * only explanatory/verbose text collapses.
 */
public final class UiLogic {
    public static final String PREF_DETAIL = "ui_detail";
    public static final String SIMPLE = "simple";
    public static final String DETAILED = "detailed";

    private UiLogic() {}

    /** Unknown / unset values fail to Simple (the chosen default). */
    public static boolean isDetailed(String pref) {
        return DETAILED.equals(pref);
    }

    public static String prefValue(boolean detailed) {
        return detailed ? DETAILED : SIMPLE;
    }

    /** Example command chips on the Agent tab. */
    public static int exampleCount(boolean detailed) {
        return detailed ? 24 : 6;
    }

    /**
     * Voice diagnostics: always in Detailed; in Simple only when
     * something is actually wrong (mic denied or transcriber not
     * ready) so a broken voice setup is never silently hidden.
     */
    public static boolean showVoiceDiag(boolean detailed,
                                        boolean micGranted,
                                        boolean transcriberReady) {
        return detailed || !micGranted || !transcriberReady;
    }

    /**
     * Model-card secondary actions (Source / Copy link / Import /
     * Delete) live behind the Details tap in Simple; the primary
     * actions (Install, Set active) always show. Detailed shows all.
     */
    public static boolean showSecondaryModelActions(boolean detailed,
                                                    boolean expanded) {
        return detailed || expanded;
    }

    /**
     * Rank badges ("#1 Speed" etc.) are clutter in Simple; warning
     * badges (license-gated / contamination / experimental) are
     * safety-relevant and always show.
     */
    public static boolean showRankBadges(boolean detailed) {
        return detailed;
    }

    public static boolean isWarningBadge(String badge) {
        if (badge == null) return false;
        String b = badge.toLowerCase(java.util.Locale.ROOT);
        return b.contains("license-gated") || b.contains("contamination")
                || b.contains("experimental") || b.contains("unverified")
                || b.contains("non-commercial") || b.contains("research");
    }
}
