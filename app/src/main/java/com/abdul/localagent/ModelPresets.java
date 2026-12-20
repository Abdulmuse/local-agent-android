package com.abdul.localagent;

import java.util.Arrays;
import java.util.List;

/** One-tap model presets (the maintainer, 2026-12-20): Best success rate /
 *  Best value / Best efficiency / Best speed (with high success).
 *  A preset only selects the executor model + quality mode — it never
 *  downloads anything by itself (downloads stay a separate explicit
 *  tap on Install, allow-listed + hash-verified) and manual override
 *  is always available (choosing a model by hand = Custom).
 *  The transcriber role is always separate: Qwen3-ASR-0.6B hears and
 *  transcribes only; the executor below runs tasks. Presets use only
 *  clean-license, installable, runnable catalog models — never the
 *  license-gated or benchmark-contaminated ones. Scores are
 *  publisher-reported (see ModelCatalog), not device-measured. */
public final class ModelPresets {
    private ModelPresets() {}

    public static final String TRANSCRIBER_ID = "qwen3-asr-06b";
    public static final String PREF_PRESET = "model_preset";
    public static final String CUSTOM = "custom";

    public static final class Preset {
        public final String id, label, executorId, qualityMode, summary;
        Preset(String id, String label, String executorId,
               String qualityMode, String summary) {
            this.id = id; this.label = label; this.executorId = executorId;
            this.qualityMode = qualityMode; this.summary = summary;
        }
    }

    public static final List<Preset> PRESETS = Arrays.asList(
        new Preset("best-success", "Best success rate", "holo31-4b", "best",
            "Holo3.1-4B (Apache-2.0, AndroidWorld ~71–72 publisher) + "
            + "Best-outcome loop (plan, verify, retry). Slowest, most "
            + "likely to finish the task."),
        new Preset("best-value", "Best value", "guiowl15-4b", "best",
            "GUI-Owl-1.5-4B (MIT, 69.8 publisher) + Best-outcome loop. "
            + "Near-top success for a smaller download/RAM than 8B models."),
        new Preset("best-efficiency", "Best efficiency", "guiowl15-2b", "fast",
            "GUI-Owl-1.5-2B (MIT, 67.9 publisher) + Fast loop. Least "
            + "RAM, heat and battery of the usable executors."),
        new Preset("best-speed", "Best speed (high success)",
            "guiowl15-4b", "fast",
            "GUI-Owl-1.5-4B (MIT, 69.8 publisher) + Fast loop. Quick "
            + "steps while keeping a high reported success rate.")
    );

    public static Preset byId(String id) {
        if (id == null) return null;
        for (Preset p : PRESETS) if (p.id.equals(id)) return p;
        return null;
    }

    /** True when the current executor+quality exactly match the preset;
     *  any manual change makes the setup Custom. */
    public static boolean matches(Preset p, String activeModelId,
                                  String qualityMode) {
        return p != null && p.executorId.equals(activeModelId)
                && p.qualityMode.equals(
                        "fast".equals(qualityMode) ? "fast" : "best");
    }

    /** The preset matching current settings, or null (= Custom). */
    public static Preset matching(String activeModelId, String qualityMode) {
        for (Preset p : PRESETS)
            if (matches(p, activeModelId, qualityMode)) return p;
        return null;
    }
}
