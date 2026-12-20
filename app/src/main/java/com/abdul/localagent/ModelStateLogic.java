package com.abdul.localagent;

import java.util.Arrays;
import java.util.List;
import java.util.Set;

/** Honest active-model state (pure, unit-tested).
 *
 *  Bug fixed 2026-12-20 (the maintainer on-device): "Set active" worked on ANY
 *  catalog card — Gemma 4 E4B showed ACTIVE while not installable and
 *  not installed, presets selected uninstalled executors, and the
 *  agent then failed every model task with "not installed yet".
 *
 *  Rules now:
 *  - A model may be the active executor ONLY if it is installed
 *    (both files present and valid), runnable in this app's engine,
 *    and not a speech/grounding helper.
 *  - If the saved active model does not qualify, resolve to the best
 *    INSTALLED executor (preference order below), or null = no
 *    executor installed (quick/rule commands still work; UI offers
 *    one-tap Install inline instead of a dead end).
 *  - Presets never activate an uninstalled executor: they either
 *    apply (installed) or start the one-tap install and apply after
 *    hash verification. */
public final class ModelStateLogic {
    private ModelStateLogic() {}

    /** Best-first executor preference among installed models.
     *  Clean-license GUI agents first; general VLMs last (they can
     *  answer but are not trained GUI agents). */
    public static final List<String> EXECUTOR_PREFERENCE = Arrays.asList(
            "holo31-4b", "guiowl15-4b", "guiowl15-2b",
            "ui-voyager-4b", "gelab-zero-4b", "maiui-2b",
            "guiowl15-8b-think", "uivenus15-8b", "maiui-8b",
            "uitars15-7b", "qwen35-4b", "qwen3vl-4b", "qwen3vl-2b",
            "qwen35-9b", "qwen3vl-8b");

    /** Runnable in this build's llama.cpp engine (catalog label). */
    public static boolean isRunnable(String modelId) {
        ModelCatalog.Model m = ModelCatalog.byId(modelId);
        return m != null && "runnable".equals(m.runnable);
    }

    /** May this model be the active executor right now? */
    public static boolean canBeActive(String modelId,
                                      Set<String> installedIds) {
        return modelId != null
                && installedIds != null
                && installedIds.contains(modelId)
                && isRunnable(modelId)
                && !InstallCatalog.isHelper(modelId);
    }

    /** Why a model cannot be set active, or null if it can. Shown to
     *  the user verbatim — never a silent no-op or a fake ACTIVE. */
    public static String cannotActivateReason(String modelId,
                                              Set<String> installedIds) {
        ModelCatalog.Model m = ModelCatalog.byId(modelId);
        if (m == null) return "Unknown model.";
        if (InstallCatalog.isHelper(modelId))
            return m.name + " is a helper ("
                    + ("qwen3-asr-06b".equals(modelId)
                            ? "voice transcriber — it hears only"
                            : "grounding helper")
                    + "); it never replaces the executor model.";
        if (!isRunnable(modelId)) {
            String r = InstallCatalog.notInstallableReason(modelId);
            return m.name + " cannot run in this app yet. "
                    + (r == null ? m.runnable : r);
        }
        if (installedIds == null || !installedIds.contains(modelId))
            return m.name + " is not installed yet — tap Install "
                    + "(one tap, hash-verified) and it becomes active "
                    + "automatically when ready.";
        return null;
    }

    /** The executor that should actually run: the saved one if it
     *  qualifies, else the best installed, else null. */
    public static String resolveActive(String savedId,
                                       Set<String> installedIds) {
        if (canBeActive(savedId, installedIds)) return savedId;
        if (installedIds == null) return null;
        for (String id : EXECUTOR_PREFERENCE)
            if (canBeActive(id, installedIds)) return id;
        // Any other installed runnable non-helper (future catalog).
        for (String id : installedIds)
            if (canBeActive(id, installedIds)) return id;
        return null;
    }

    /** True when the saved preference is lying (points at a model that
     *  cannot run) and must be repaired to resolveActive(). */
    public static boolean needsRepair(String savedId,
                                      Set<String> installedIds) {
        return savedId != null && !savedId.isEmpty()
                && !canBeActive(savedId, installedIds);
    }

    /** GGUF magic check on the first 4 bytes ("GGUF"). Catches
     *  partial/corrupt/wrong-file imports that existence checks miss. */
    public static boolean isGgufHeader(byte[] head) {
        return head != null && head.length >= 4
                && head[0] == 'G' && head[1] == 'G'
                && head[2] == 'U' && head[3] == 'F';
    }
}
