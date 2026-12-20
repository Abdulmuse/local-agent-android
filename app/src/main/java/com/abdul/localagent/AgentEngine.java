package com.abdul.localagent;

import android.accessibilityservice.AccessibilityService;
import android.provider.AlarmClock;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.hardware.camera2.CameraManager;
import android.media.AudioManager;
import android.net.Uri;
import android.os.BatteryManager;
import android.provider.Settings;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/** Deterministic rules/intent agent — the instant path.
 *  Budgets: max 20 steps, 60s, loop/no-change detection, stop flag.
 *  Every step is logged (Logs tab only) with source + latency + result.
 *  Unknown commands/screens go to the local vision-model loop
 *  (LlamaEngine); if no model/native lib is ready, that is reported
 *  honestly — output is never faked. */
public final class AgentEngine {
    public static final AtomicBoolean stopRequested = new AtomicBoolean(false);
    /** Generation of the newest task. A worker whose generation is no
     *  longer current is cancelled: it must not act, confirm, or
     *  deliver a result. This is what makes Stop/barge-in work even
     *  when the old worker is wedged in native inference — the new
     *  command runs immediately instead of queueing behind it. */
    private static final java.util.concurrent.atomic.AtomicLong
            currentGeneration = new java.util.concurrent.atomic.AtomicLong(0);
    private static volatile Thread currentThread;
    private volatile long myGeneration = -1;

    /** Hard-cancel whatever task is running (Stop / Panic / barge-in).
     *  Immediate: invalidates the worker generation and interrupts
     *  sleeps/latches. Native inference cannot be interrupted, but
     *  the worker checks cancelled() before every action and before
     *  delivering its result, so it can never act after Stop. */
    public static void cancelCurrent() {
        currentGeneration.incrementAndGet();
        stopRequested.set(true);
        Thread t = currentThread;
        if (t != null) t.interrupt();
    }

    public boolean cancelled() {
        return myGeneration != currentGeneration.get()
                || stopRequested.get();
    }
    private static final int MAX_STEPS = 20;
    private static final long MAX_MS = 60_000;

    private final Context ctx;
    private final LogStore logs;
    public AgentEngine(Context ctx) {
        this.ctx = ctx.getApplicationContext();
        this.logs = new LogStore(ctx);
    }

    public interface Callback { void onDone(String shortResult); }

    /** UI confirmation for model actions. Implementations show the exact
     *  action+target+consequence and return how many explicit confirmations
     *  the user gave (0 on cancel/timeout). Called on the agent thread;
     *  UI must marshal dialogs to the main thread and block until answered
     *  or timed out. The model can never confirm its own action. */
    public interface Confirmer {
        int confirm(String summary, int required);
    }
    private Confirmer confirmer;
    public void setConfirmer(Confirmer c) { this.confirmer = c; }

    /** Live progress for narration (visual + optional TTS). Called on
     *  the agent thread; UI marshals. Messages are pre-sanitized by
     *  NarrationLogic (no typed text / numbers / note contents). */
    public interface Progress {
        void onProgress(NarrationLogic.Phase phase, String message);
    }
    private Progress progress;
    private boolean arabicCmd;
    public void setProgress(Progress p) { this.progress = p; }
    private void emit(NarrationLogic.Phase ph, String detail) {
        if (progress == null) return;
        try {
            progress.onProgress(ph,
                    NarrationLogic.message(ph, detail, arabicCmd));
        } catch (Exception ignored) { }
    }

    private PaceLogic.Mode pace() {
        return PaceLogic.modeFromPref(ctx.getSharedPreferences(
                "settings", Context.MODE_PRIVATE)
                .getString(PaceLogic.PREF_PACE, null));
    }

    /** Non-null message if the user grabbed the phone back mid-task
     *  (PaceLogic takeover): stop acting, say so, log the event kind
     *  only. Checked between steps/actions, never mid-gesture. */
    private String takeoverStop(LogStore.Session s) {
        PaceLogic.Event ev = AgentAccessibilityService.takeoverEvent();
        if (ev == null) return null;
        s.flag("User takeover detected (" + PaceLogic.reason(ev)
                + "); agent yielded immediately.");
        return PaceLogic.stoppedMessage(ev, arabicCmd);
    }

    private boolean strictMode() {
        return ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
                .getBoolean("strict_mode", false); // default OFF (the maintainer
                // 2026-12-20): confirm ONLY risky actions (two-step);
                // Strict Mode remains available in Security tab.
    }

    /** Gather the self-diagnosis snapshot. Every field is best-effort:
     *  a failing probe leaves "unknown", it never crashes the check
     *  (the check exists precisely for when things are broken). */
    public HealthLogic.Snapshot healthSnapshot() {
        HealthLogic.Snapshot snap = new HealthLogic.Snapshot();
        try {
            snap.accessibilityOn =
                    AgentAccessibilityService.instance != null;
        } catch (Throwable ignored) { }
        try {
            snap.micGranted = ctx.checkSelfPermission(
                    android.Manifest.permission.RECORD_AUDIO)
                    == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable ignored) { }
        try { snap.nativeOk = LlamaEngine.nativeOk(); }
        catch (Throwable ignored) { }
        try {
            java.util.Set<String> installed = new java.util.HashSet<>();
            for (ModelCatalog.Model m : ModelCatalog.MODELS)
                if (validGgufFile(LocalModelEngine.modelFile(
                            ctx.getFilesDir(), m.id))
                        && validGgufFile(LocalModelEngine.mmprojFile(
                            ctx.getFilesDir(), m.id)))
                    installed.add(m.id);
            String resolved = ModelStateLogic.resolveActive(
                    ctx.getSharedPreferences("settings",
                            Context.MODE_PRIVATE)
                            .getString("active_model", null), installed);
            int exec = 0;
            for (String id : installed)
                if (ModelStateLogic.canBeActive(id, installed)) exec++;
            snap.executorInstalled = exec;
            if (resolved != null) {
                ModelCatalog.Model m = ModelCatalog.byId(resolved);
                snap.executorName = m == null ? resolved : m.name;
            }
        } catch (Throwable ignored) { }
        try {
            SpeechEngine se = SpeechEngine.shared(ctx);
            snap.asrInstalled = se.ggufImported() && se.mmprojImported();
        } catch (Throwable ignored) { }
        try {
            snap.androidRecognizer = android.speech.SpeechRecognizer
                    .isRecognitionAvailable(ctx);
        } catch (Throwable ignored) { }
        try {
            android.content.SharedPreferences p =
                    ctx.getSharedPreferences("settings",
                            Context.MODE_PRIVATE);
            snap.bubbleEnabled = p.getBoolean("bubble_enabled", true);
            snap.wakeMode = WakeLogic.modeFromPref(
                    p.getString(WakeLogic.PREF_MODE, null)).name();
            snap.strictMode = p.getBoolean("strict_mode", false);
        } catch (Throwable ignored) { }
        try {
            BatteryManager bm = (BatteryManager) ctx.getSystemService(
                    Context.BATTERY_SERVICE);
            snap.batteryPct = bm.getIntProperty(
                    BatteryManager.BATTERY_PROPERTY_CAPACITY);
            snap.charging = bm.isCharging();
        } catch (Throwable ignored) { }
        try {
            android.os.PowerManager pm = (android.os.PowerManager)
                    ctx.getSystemService(Context.POWER_SERVICE);
            snap.thermalStatus = pm.getCurrentThermalStatus();
        } catch (Throwable ignored) { }
        try {
            android.app.ActivityManager am =
                    (android.app.ActivityManager) ctx.getSystemService(
                            Context.ACTIVITY_SERVICE);
            android.app.ActivityManager.MemoryInfo mi =
                    new android.app.ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            snap.lowMemory = mi.lowMemory;
            snap.availMemMb = mi.availMem / (1024 * 1024);
        } catch (Throwable ignored) { }
        try {
            snap.freeStorageMb = ctx.getFilesDir().getUsableSpace()
                    / (1024 * 1024);
        } catch (Throwable ignored) { }
        return snap;
    }

    private static boolean validGgufFile(java.io.File f) {
        try {
            if (f == null || !f.exists() || f.length() < 1_000_000)
                return false;
            byte[] head = new byte[4];
            try (java.io.FileInputStream in =
                         new java.io.FileInputStream(f)) {
                if (in.read(head) != 4) return false;
            }
            return ModelStateLogic.isGgufHeader(head);
        } catch (Exception e) { return false; }
    }

    /** Health report for the Setup card (same data as "doctor"). */
    public String healthReport(boolean arabic) {
        return HealthLogic.render(healthSnapshot(), arabic);
    }

    /** Runs on a background thread. Confirmation for gated commands must be
     *  obtained by the UI before calling this (see MainActivity). */
    public void run(String command, boolean userConfirmed, Callback cb) {
        run(command, userConfirmed ? 2 : 0, "typed", cb);
    }
    /** source: "typed" | "voice:qwen3-asr-local" | "voice:android-ondevice"
     *  — recorded in the Logs tab session. */
    public void run(String command, int confirmations, String source, Callback cb) {
        run(command, confirmations, source, -1, cb);
    }
    /** sttMs: measured on-device transcription time for voice commands
     *  (-1 = typed/unknown). Recorded as latency telemetry only. */
    public void run(String command, int confirmations, String source,
                    long sttMs, Callback cb) {
        // New task supersedes any previous worker immediately.
        myGeneration = currentGeneration.incrementAndGet();
        stopRequested.set(false);
        try {
            for (CommandParser.Step st : CommandParser.parse(command))
                if (st.kind == CommandParser.Kind.UNKNOWN
                        || st.kind == CommandParser.Kind.VISION_QA) {
                    LlamaEngine.preloadAsync(ctx);
                    break;
                }
        } catch (Throwable ignored) { }
        Thread worker = new Thread(() -> {
            AgentAccessibilityService.beginTask(ctx.getSharedPreferences(
                    "settings", Context.MODE_PRIVATE)
                    .getBoolean(PaceLogic.PREF_TAKEOVER, true));
            long cmdT0 = System.currentTimeMillis();
            LogStore.Session s = new LogStore.Session();
            String result = "Stopped.";
            if (sttMs >= 0) s.timing("stt", sttMs);
            // Note/reminder content is private user data: the Logs tab
            // records only that a note action ran, never its text.
            s.command = NotesLogic.isPrivateCommand(command)
                    ? NotesLogic.redactedDescription(command)
                    : RoutineLogic.parse(command) != null
                            ? RoutineLogic.redactedDescription(command)
                            : AppSearchLogic.parse(command) != null
                                    ? AppSearchLogic
                                            .redactedDescription(command)
                            : CustomLogic.parse(command) != null
                                    ? CustomLogic
                                            .redactedDescription(command)
                                    : command;
            s.action("Command received via " + source, source, 0, "received");
            arabicCmd = NarrationLogic.isArabic(command);
            try {
                result = execute(command, confirmations, source, s);
            } catch (Throwable e) {
                // Throwable, not just Exception: an Error (OOM, native
                // linkage) must still release the UI via the callback.
                result = cancelled() ? "Stopped."
                        : "Error: " + e.getMessage();
                try { s.flag("Unexpected error: " + e.getMessage()); }
                catch (Throwable ignored) {}
            }
            RoutineLogic.Intent ri = RoutineLogic.parse(command);
            s.outcome = NotesLogic.isPrivateCommand(command)
                    ? "Note/reminder action completed (content not logged)."
                    : AppSearchLogic.parse(command) != null
                            ? "App search completed (app names not logged)."
                    : CustomLogic.parse(command) != null
                            ? "Preference action completed "
                              + "(content not logged)."
                    : ri != null && ri.action != RoutineLogic.Action.RUN
                            ? "Routine action completed (contents not logged)."
                            : result;
            // Conversational memory: in-memory only, 10-min TTL, notes
            // never remembered (see ConversationLogic invariants).
            try {
                ConversationLogic.remember(command, result,
                        System.currentTimeMillis());
                s.timing("command", System.currentTimeMillis() - cmdT0);
            } catch (Throwable ignored) {}
            try { AgentAccessibilityService.endTask(); }
            catch (Throwable ignored) {}
            // Callback FIRST (UI must never wedge on log I/O), logs
            // after; both guarded so every path releases the caller.
            try { if (cb != null) cb.onDone(result); }
            catch (Throwable ignored) {}
            try { logs.append(s); logs.purgeExpired(); }
            catch (Throwable ignored) {}
        }, "agent");
        currentThread = worker;
        worker.start();
    }

    /** Real active executor display name (resolved, never a lying
     *  preference), or null when none installed. */
    private String activeExecutorName() {
        try {
            java.util.Set<String> installed = new java.util.HashSet<>();
            for (ModelCatalog.Model m : ModelCatalog.MODELS)
                if (validGgufFile(LocalModelEngine.modelFile(
                            ctx.getFilesDir(), m.id))
                        && validGgufFile(LocalModelEngine.mmprojFile(
                            ctx.getFilesDir(), m.id)))
                    installed.add(m.id);
            String resolved = ModelStateLogic.resolveActive(
                    ctx.getSharedPreferences("settings",
                            Context.MODE_PRIVATE)
                            .getString("active_model", null), installed);
            if (resolved == null) return null;
            ModelCatalog.Model m = ModelCatalog.byId(resolved);
            return m == null ? resolved : m.name;
        } catch (Throwable ignored) { return null; }
    }

    private boolean asrInstalled() {
        try {
            SpeechEngine se = SpeechEngine.shared(ctx);
            return se.ggufImported() && se.mmprojImported();
        } catch (Throwable ignored) { return false; }
    }

    private String execute(String command, int confirmations, String source,
                           LogStore.Session s)
            throws Exception {
        // Conversational follow-ups ("again", "more", "turn it off",
        // "no, scroll up instead", "what did you do?", "never mind"):
        // answers run nothing; repeats/rewrites become the effective
        // command and pass the same parser/Safety/ConfirmGate checks
        // below as a fresh command. A rewrite to a risky action with
        // no confirmations is blocked by the per-step gate.
        // Identity/capability questions ("what model are u") answer
        // instantly and deterministically — never a model task.
        String identity = ConversationLogic.identityAnswer(command,
                activeExecutorName(), asrInstalled());
        if (identity != null) {
            s.action("Identity question answered instantly (nothing "
                    + "executed)", "rule", 0, "answered");
            return identity;
        }
        ConversationLogic.Resolution conv = ConversationLogic.resolve(
                command, ConversationLogic.recall(
                        System.currentTimeMillis()),
                System.currentTimeMillis());
        if (conv.type == ConversationLogic.Type.ANSWER
                || conv.type == ConversationLogic.Type.CLEAR) {
            s.action("Conversational follow-up answered from session "
                    + "memory (nothing executed)", "rule", 0, "answered");
            return conv.answer;
        }
        String effective = (conv.type == ConversationLogic.Type.REPEAT
                || conv.type == ConversationLogic.Type.REWRITE)
                ? conv.command : command;
        if (!effective.equals(command))
            s.action("Follow-up resolved to: " + effective, "rule", 0,
                    conv.type.name().toLowerCase(Locale.ROOT));
        // Mutable: "open <app> <follow-up>" inserts the follow-up steps
        // right after the open step once the app is resolved.
        long parseT0 = System.currentTimeMillis();
        List<CommandParser.Step> steps =
                new java.util.ArrayList<>(CommandParser.parse(effective));
        s.timing("parse", System.currentTimeMillis() - parseT0);
        if (steps.isEmpty()) return "Empty command.";
        if (steps.size() > MAX_STEPS) {
            s.flag("Step budget exceeded (" + steps.size() + " > " + MAX_STEPS + "); refused.");
            return "Too many steps (max " + MAX_STEPS + "). Split the task.";
        }
        long deadline = System.currentTimeMillis() + MAX_MS;
        String lastHash = null; int noChange = 0;
        String lastResult = "Done.";

        for (int stepIdx = 0; stepIdx < steps.size(); stepIdx++) {
            CommandParser.Step step = steps.get(stepIdx);
            if (cancelled()) {
                s.flag("Stopped by user.");
                return "Stopped.";
            }
            String tookOver = takeoverStop(s);
            if (tookOver != null) return tookOver;
            if (System.currentTimeMillis() > deadline) {
                s.flag("Time budget (60s) exceeded; stopped.");
                return "Timed out after 60s (see Logs tab).";
            }
            AgentAccessibilityService a11y = AgentAccessibilityService.instance;
            String curPkg = a11y == null ? "" : a11y.currentPackage;

            // Hard-deny operating/reading the screen of a sensitive
            // foreground app. Device actions (flashlight/volume/battery/
            // time/timer/alarm), leaving (back/home/recents), opening
            // another app (target checked in openApp) and dial-prep are
            // foreground-independent: they run even while Local Agent
            // itself (or a denied app) is in the foreground. Our own
            // package is never "sensitive" — see Safety.
            String fgReason = step.operatesScreen()
                    ? Safety.sensitiveReason(curPkg) : null;
            if (fgReason != null) {
                s.flag("Refused '" + step.describe() + "': foreground app "
                        + fgReason + ".");
                return "Refused: " + fgReason + ", so the agent won't "
                        + "operate or read its screen. Device actions "
                        + "(flashlight, volume, battery, time) and "
                        + "back/home still work.";
            }
            // Confirmation gate (code-enforced, also for future model actions).
            String effPkg = step.isForegroundIndependent() ? null : curPkg;
            Safety.Verdict v = Safety.verdictFor(step.raw, effPkg);
            if (v == Safety.Verdict.DENY) {
                String why = Safety.sensitiveReason(effPkg);
                s.flag("Denied by safety policy: " + step.describe()
                        + (why == null ? "" : " — " + why));
                return "Denied: " + (why == null
                        ? "safety policy refused '" + step.describe() + "'."
                        : why + ".") + " Nothing was executed.";
            }
            int req = ConfirmGate.requiredForStep(step, effPkg, strictMode());
            if (!ConfirmGate.canExecute(req, confirmations)) {
                s.flag("BLOCKED: risky action needs " + req + " confirmations, got "
                        + confirmations + ": " + step.describe());
                return "Blocked: this risky action needs two explicit "
                        + "confirmations. Nothing was executed.";
            }
            if (req > 0)
                s.action("User gave " + confirmations + " confirmation(s) for gated action: "
                        + step.describe(), "confirmation", 0, "approved");

            // Prompt-injection scan of current screen (untrusted data).
            // Tree walk only for screen-operating steps (hot path).
            if (a11y != null && LatencyLogic.needsInjectionScan(
                    step.kind.name())) {
                String inj = Safety.injectionFlag(a11y.screenSummary());
                if (inj != null) s.flag(inj);
            }

            if (steps.size() > 1)
                emit(NarrationLogic.Phase.STEP, (arabicCmd
                        ? "خطوة " + (stepIdx + 1) + " من " + steps.size()
                          + ": "
                        : "Step " + (stepIdx + 1) + " of " + steps.size()
                          + ": ")
                        + NarrationLogic.safeDetail(
                                step.kind.name(), step.describe()));
            long t0 = System.currentTimeMillis();
            AgentAccessibilityService.noteAgentAction();
            String res = doStep(step, confirmations, s, steps, stepIdx);
            AgentAccessibilityService.noteAgentAction();
            long dt = System.currentTimeMillis() - t0;
            s.timing(LatencyLogic.pathForKind(step.kind.name()), dt);
            s.action(step.describe(), "rule", dt,
                    step.kind == CommandParser.Kind.NOTE
                            ? "completed (content not logged)"
                            : step.kind == CommandParser.Kind.APP_SEARCH
                                    ? "completed (app names not logged)"
                            : step.kind == CommandParser.Kind.PREFERENCE
                                    ? "completed (content not logged)"
                                    : res);
            lastResult = res;
            if (a11y != null && !a11y.currentPackage.isEmpty()
                    && !s.apps.contains(a11y.currentPackage)) s.apps.add(a11y.currentPackage);

            // Loop / no-change detection. Settle+hash ONLY when a later
            // step acts on this screen and this step should have changed
            // it (LatencyLogic.needsSettle) — the old unconditional 350ms
            // sleep after every step, including the last, alone broke
            // the sub-second budget for tools/device/single actions.
            boolean settle = LatencyLogic.needsSettle(step.kind.name(),
                    stepIdx == steps.size() - 1);
            if (settle) Thread.sleep(PaceLogic.settleMs(pace()));
            if (settle && a11y != null) {
                String h = a11y.screenHash();
                if (h.equals(lastHash)) {
                    if (++noChange >= 3) {
                        s.flag("Screen unchanged after 3 actions — possible loop; stopped.");
                        return "Stopped: screen not changing (see Logs tab).";
                    }
                } else noChange = 0;
                lastHash = h;
            }
            if (res.startsWith("REFUSED")) return res;
            if (res.startsWith("NEEDS_MODEL")) {
                // Unknown follow-up ("open Muse, tell it X"): the model
                // goal is X, not the whole original sentence.
                String goal = step.kind == CommandParser.Kind.UNKNOWN
                        && !step.arg.isEmpty() ? step.arg : effective;
                // Pronoun follow-ups ("tap it", "send that…") carry the
                // previous user request as context for the local model.
                String ctxBlock = ConversationLogic.modelContext(goal,
                        ConversationLogic.recall(
                                System.currentTimeMillis()),
                        System.currentTimeMillis());
                if (!ctxBlock.isEmpty())
                    s.action("Follow-up context added for model "
                            + "(previous user request only)", "rule", 0,
                            "context");
                return modelLoop(goal + ctxBlock, confirmations, source, s);
            }
        }
        return lastResult;
    }

    private String doStep(CommandParser.Step step, int confirmations, LogStore.Session s,
                          List<CommandParser.Step> steps, int stepIdx) throws Exception {
        AgentAccessibilityService a11y = AgentAccessibilityService.instance;
        switch (step.kind) {
            case STOP: cancelCurrent(); return "Stopped.";
            case BACK:
                return needA11y(a11y) != null ? needA11y(a11y)
                    : a11y.global(AccessibilityService.GLOBAL_ACTION_BACK) ? "Went back." : "Back failed.";
            case HOME: {
                if (needA11y(a11y) != null) return needA11y(a11y);
                String how = a11y.goHome();
                if (how != null) s.action("Went Home via " + how, "rule", 0, "home");
                return how != null ? "Went home." : "Home failed (global action and launcher intent both refused).";
            }
            case RECENTS:
                return needA11y(a11y) != null ? needA11y(a11y)
                    : a11y.global(AccessibilityService.GLOBAL_ACTION_RECENTS) ? "Opened recents." : "Recents failed.";
            case OPEN_APP: return openApp(step.arg, s, steps, stepIdx);
            case TAP_TEXT: {
                if (needA11y(a11y) != null) return needA11y(a11y);
                AgentAccessibilityService.Node n = a11y.findByText(step.arg);
                if (n == null) {
                    s.flag("Tap target '" + step.arg + "' not in accessibility tree; "
                            + "handing to local vision model.");
                    return "NEEDS_MODEL";
                }
                if (Safety.isOwnUiTarget(n.pkg)) {
                    s.flag("Refused tap on Local Agent's own control '"
                            + n.label() + "' (agent never operates its own UI).");
                    return "REFUSED: '" + n.label() + "' is a Local Agent "
                            + "control — the agent won't tap its own UI "
                            + "(Stop/Panic are for your finger). Open the "
                            + "target app first, then ask again.";
                }
                String tapWhy = Safety.sensitiveReason(n.pkg);
                if (tapWhy == null) tapWhy = Safety.sensitiveLabelReason(n.label());
                if (tapWhy != null) {
                    s.flag("Refused tap on '" + n.label() + "': " + tapWhy + ".");
                    return "REFUSED: won't tap '" + n.label() + "' — "
                            + tapWhy + ".";
                }
                Safety.Verdict v = Safety.verdictFor("tap " + n.label(), n.pkg);
                // Tapping a "Send"/"Delete"-labelled control is risky even if
                // the command wording wasn't: needs two confirmations.
                if (v == Safety.Verdict.CONFIRM && confirmations < 2) {
                    s.flag("BLOCKED tap on gated-labelled control '" + n.label()
                            + "' (confirmations=" + confirmations + ", need 2).");
                    return "REFUSED: '" + n.label() + "' is a risky control; "
                            + "two confirmations required. Nothing was tapped.";
                }
                return a11y.clickNode(n) ? "Tapped '" + n.label() + "'." : "Tap failed.";
            }
            case SCROLL: case SWIPE: {
                if (needA11y(a11y) != null) return needA11y(a11y);
                if (step.arg.equals("top") || step.arg.equals("bottom")) {
                    // Scroll until the screen stops changing (max 10
                    // swipes, Stop-aware) instead of one blind swipe
                    // in the wrong direction.
                    String dir = step.arg.equals("top") ? "up" : "down";
                    int done = 0;
                    String prev = a11y.screenHash();
                    for (int i = 0; i < 10; i++) {
                        if (cancelled()) return "Stopped.";
                        if (!a11y.swipe(dir)) break;
                        done++;
                        Thread.sleep(450);
                        String h = a11y.screenHash();
                        if (h.equals(prev)) break;
                        prev = h;
                    }
                    return done == 0 ? "Scroll failed."
                            : "Scrolled to the " + step.arg
                              + " (" + done + " swipe"
                              + (done == 1 ? "" : "s") + ").";
                }
                return a11y.swipe(step.arg)
                        ? "Scrolled " + step.arg + "." : "Scroll failed.";
            }
            case TYPE_TEXT: {
                if (needA11y(a11y) != null) return needA11y(a11y);
                if (Safety.isOwnPackage(a11y.currentPackage)) {
                    s.flag("Refused to type into Local Agent's own UI.");
                    return "REFUSED: Local Agent is in the foreground — the "
                            + "agent won't type into its own command box. "
                            + "Open the target app and focus its text field "
                            + "first.";
                }
                String r = a11y.typeIntoFocused(step.arg);
                if (r.startsWith("REFUSED")) s.flag("Refused to type into password field.");
                return r.equals("typed") ? "Typed into focused field." : "Type failed: " + r;
            }
            case WAIT: {
                long sec = step.arg.isEmpty() ? 1 : Math.min(10, Long.parseLong(step.arg));
                Thread.sleep(sec * 1000);
                return "Waited " + sec + "s.";
            }
            case READ_SCREEN: {
                if (needA11y(a11y) != null) return needA11y(a11y);
                // Screen Q&A modes (ConversationLogic.screenQaMode):
                // deterministic answers from the accessibility tree,
                // no model needed; foreground hard-deny already applied.
                if ("where".equals(step.arg)) {
                    String pkg = a11y.currentPackage;
                    String label = pkg;
                    try {
                        PackageManager pm = ctx.getPackageManager();
                        label = pm.getApplicationLabel(
                                pm.getApplicationInfo(pkg, 0)).toString();
                    } catch (Exception ignored) { }
                    String sum = a11y.screenSummary();
                    String head = sum.isEmpty() ? ""
                            : sum.split("\n")[0].trim();
                    return "You're in " + label
                            + (head.isEmpty() ? "."
                               : ". Top of screen: “"
                                 + (head.length() > 90
                                    ? head.substring(0, 90) + "…" : head)
                                 + "”.");
                }
                if ("tappable".equals(step.arg)) {
                    java.util.LinkedHashSet<String> labels =
                            new java.util.LinkedHashSet<>();
                    for (AgentAccessibilityService.Node n : a11y.flatten()) {
                        if (!n.clickable || n.password) continue;
                        String l = n.label().trim();
                        if (l.isEmpty() || l.length() > 60) continue;
                        if (Safety.sensitiveLabelReason(l) != null) continue;
                        labels.add(l);
                        if (labels.size() >= 20) break;
                    }
                    return labels.isEmpty()
                            ? "No labelled tappable controls on this screen."
                            : "You can tap: "
                              + String.join(" · ", labels)
                              + ". Say “tap <name>” and I'll do it.";
                }
                if ("summary".equals(step.arg)) {
                    String sum = a11y.screenSummary();
                    if (sum.isEmpty()) return "Screen has no readable text.";
                    java.util.LinkedHashSet<String> lines =
                            new java.util.LinkedHashSet<>();
                    for (String line : sum.split("\n")) {
                        String t = line.trim();
                        if (t.length() >= 3) lines.add(t);
                        if (lines.size() >= 8) break;
                    }
                    // Honest: extractive, from readable text only.
                    return "On this screen (key text, no model):\n• "
                            + String.join("\n• ", lines);
                }
                String sum = a11y.screenSummary();
                return sum.isEmpty() ? "Screen has no readable text."
                    : "On screen:\n" + (sum.length() > 1200 ? sum.substring(0, 1200) + "…" : sum);
            }
            case VISION_QA: return visionQa(step, s);
            case ANNOTATE: {
                if (needA11y(a11y) != null) return needA11y(a11y);
                if (step.arg.isEmpty()) {
                    a11y.clearAnnotation();
                    return arabicCmd ? "تم مسح التحديد."
                            : "Highlight cleared.";
                }
                // Wait for the target screen to actually load: in a
                // chain ("open Settings then show me where Network
                // is") the annotate step ran ~350ms after launch,
                // before Settings rendered, and honestly-but-wrongly
                // reported "can't see it" (CI run #38). Poll the
                // tree for up to ~4s before declaring a miss.
                AgentAccessibilityService.Node n = null;
                for (int i = 0; i < 16 && n == null; i++) {
                    n = a11y.findByText(step.arg);
                    if (n == null) Thread.sleep(250);
                }
                if (n == null) {
                    // Honest miss + nearest labelled controls, no model
                    // guessing at pixels for a teach request.
                    java.util.LinkedHashSet<String> near =
                            new java.util.LinkedHashSet<>();
                    for (AgentAccessibilityService.Node c : a11y.flatten()) {
                        if (!c.clickable || c.password) continue;
                        String l = c.label().trim();
                        if (l.isEmpty() || l.length() > 40) continue;
                        if (Safety.sensitiveLabelReason(l) != null) continue;
                        near.add(AnnotationLogic.safeLabel(l));
                        if (near.size() >= 6) break;
                    }
                    return (arabicCmd
                            ? "ما لقيت “" + step.arg + "” على هذه الشاشة."
                            : "I can't see “" + step.arg
                                    + "” on this screen.")
                            + (near.isEmpty() ? ""
                               : (arabicCmd ? " عناصر ظاهرة: "
                                            : " Visible controls: ")
                                 + String.join(" · ", near) + ".")
                            + (arabicCmd
                               ? " جرّب التمرير أو اسمًا آخر."
                               : " Try scrolling, or another name.");
                }
                if (n.password || Safety.isOwnUiTarget(n.pkg)) {
                    s.flag("Refused annotation of '"
                            + AnnotationLogic.safeLabel(n.label())
                            + "' (password field or Local Agent control).");
                    return "REFUSED: won't highlight that — it's a "
                            + "password field or a Local Agent control.";
                }
                String annWhy = Safety.sensitiveReason(n.pkg);
                if (annWhy == null)
                    annWhy = Safety.sensitiveLabelReason(n.label());
                if (annWhy != null) {
                    s.flag("Refused annotation of '"
                            + AnnotationLogic.safeLabel(n.label())
                            + "': " + annWhy + ".");
                    return "REFUSED: won't highlight '"
                            + AnnotationLogic.safeLabel(n.label())
                            + "' — " + annWhy + ".";
                }
                android.util.DisplayMetrics dm =
                        ctx.getResources().getDisplayMetrics();
                String where = AnnotationLogic.position(
                        n.bounds.centerX(), n.bounds.centerY(),
                        dm.widthPixels, dm.heightPixels, arabicCmd);
                String label = AnnotationLogic.safeLabel(
                        n.label().isEmpty() ? step.arg : n.label());
                boolean shown = a11y.showAnnotation(n.bounds, label);
                if (!shown)
                    return (arabicCmd
                            ? "“" + label + "” في " + where
                                    + " — التحديد البصري مطفأ في الإعدادات."
                            : "“" + label + "” is at the " + where
                                    + " of the screen. (Visual highlight "
                                    + "is off in Setup, or the overlay "
                                    + "is unavailable.)")
                            + (arabicCmd ? " ما ضغطته."
                                         : " I didn't tap it.");
                return arabicCmd
                        ? "حدّدت “" + label + "” — في " + where
                                + ". ما ضغطته؛ قل «اضغط " + label
                                + "» لو تبغى، أو «امسح التحديد»."
                        : "Circled “" + label + "” — " + where
                                + " of the screen. I didn't tap it; say "
                                + "“tap " + label + "” to press it, or "
                                + "“clear highlight”.";
            }
            case FLASHLIGHT: return flashlight(step.arg.equals("on"));
            case VOLUME: {
                AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
                int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                if (step.arg.startsWith("level:")) {
                    int pct = CommandParser.clampPercent(Integer.parseInt(
                            step.arg.substring(6)));
                    am.setStreamVolume(AudioManager.STREAM_MUSIC,
                            Math.round(max * pct / 100f), 0);
                } else {
                    int dir = step.arg.equals("down")
                            ? AudioManager.ADJUST_LOWER
                            : step.arg.equals("mute")
                            ? AudioManager.ADJUST_MUTE
                            : step.arg.equals("unmute")
                            ? AudioManager.ADJUST_UNMUTE
                            : AudioManager.ADJUST_RAISE;
                    am.adjustStreamVolume(
                            AudioManager.STREAM_MUSIC, dir, 0);
                }
                int now = max == 0 ? 0 : Math.round(100f
                        * am.getStreamVolume(AudioManager.STREAM_MUSIC)
                        / max);
                if (step.arg.equals("mute")) return "Muted.";
                if (step.arg.startsWith("level:")) {
                    // Device volume steps are coarse (e.g. 15 steps:
                    // 50% lands on 53%). Report both the requested
                    // level and the measured step, never fake exact.
                    int want = CommandParser.clampPercent(
                            Integer.parseInt(step.arg.substring(6)));
                    int tol = max == 0 ? 100 : 100 / max + 1;
                    if (Math.abs(now - want) > tol)
                        return "I couldn't set the volume to " + want
                                + "% — device is at " + now + "%"
                                + " (Do Not Disturb or a fixed-volume"
                                + " output may be blocking it).";
                    return now == want
                            ? "Volume set to " + want + "%."
                            : "Volume set to " + want + "% (device step "
                              + now + "%).";
                }
                return "Volume " + now + "%.";
            }
            case BATTERY: {
                BatteryManager bm = (BatteryManager) ctx.getSystemService(Context.BATTERY_SERVICE);
                int pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
                return "Battery " + pct + "%.";
            }
            case TIME:
                if ("date".equals(step.arg))
                    return "Today is " + java.text.DateFormat
                            .getDateInstance(java.text.DateFormat.FULL)
                            .format(new java.util.Date()) + ".";
                return "Time is " + java.text.DateFormat.getTimeInstance(
                        java.text.DateFormat.SHORT).format(new java.util.Date()) + ".";
            case TIMER: {
                int secs = CommandParser.timerSeconds(step.arg);
                if (secs < 0) secs = 5 * 60;
                Intent i = new Intent(AlarmClock.ACTION_SET_TIMER)
                        .putExtra(AlarmClock.EXTRA_LENGTH, secs)
                        .putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(i);
                return "Timer set for " + (secs >= 3600
                        ? (secs / 3600) + "h " + ((secs % 3600) / 60) + "m"
                        : secs >= 60 ? (secs / 60) + " min"
                        + (secs % 60 == 0 ? "" : " " + (secs % 60) + "s")
                        : secs + "s")
                        + " (confirm in Clock app).";
            }
            case ALARM: {
                int[] hm = CommandParser.alarmHourMinute(step.arg);
                int hour = hm == null ? 7 : hm[0];
                int minute = hm == null ? 0 : hm[1];
                Intent i = new Intent(AlarmClock.ACTION_SET_ALARM)
                        .putExtra(AlarmClock.EXTRA_HOUR, hour)
                        .putExtra(AlarmClock.EXTRA_MINUTES, minute)
                        .putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(i);
                return "Alarm prepared for " + hour + ":"
                        + (minute < 10 ? "0" : "") + minute
                        + " (confirm in Clock app).";
            }
            case TOOL: {
                // Built-in offline tool: computed by audited code, logged
                // with its tool name, works in any foreground app and
                // with accessibility off, never touches the network.
                // Pack units first (data-only, hash-verified on load);
                // built-in converter keeps exact behaviour otherwise.
                String r = ToolPackLogic.tryConvert(step.arg,
                        new ToolPackStore(ctx).loadAll().packs);
                if (r == null) r = LocalTools.tryRun(step.arg);
                s.action("Local tool: " + LocalTools.toolName(step.arg),
                        "tool", 0, r == null ? "not recognized" : "computed offline");
                return r == null
                        ? "REFUSED: that local tool command wasn't recognized."
                        : r;
            }
            case NOTE: return noteStep(step, confirmations, s);
            case PREFERENCE: return preferenceStep(step, confirmations, s);
            case TOOLPACK: return toolPackStep(step, confirmations, s);
            case ROUTINE: return routineStep(step, confirmations, s, steps, stepIdx);
            case DIAL: {
                String num = step.arg.replaceAll("[^0-9+]", "");
                if (num.length() < 3) return "Give me a phone number to dial.";
                Intent i = new Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + num))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(i);
                return "Dialer opened for " + Redactor.redact(num)
                    + " — you press call (agent never calls directly).";
            }
            case FAST: return fastPath(step, s);
            case APP_SEARCH: {
                // Read-only app inventory from the cached launcher
                // list; never opens what it finds. Logs: counts only.
                AppSearchLogic.Intent in = AppSearchLogic.parse(step.arg);
                if (in == null)
                    return "REFUSED: that app search wasn't recognized.";
                List<String> labels = appLabels(false);
                String alias = in.action == AppSearchLogic.Action.SEARCH
                        ? ArabicLogic.englishAlias(in.query) : null;
                int found = in.action == AppSearchLogic.Action.SEARCH
                        ? AppSearchLogic.matches(in.query, alias,
                                labels).size() : labels.size();
                if (in.action == AppSearchLogic.Action.SEARCH
                        && found == 0) {
                    // Maybe just installed: one cache refresh, retry.
                    labels = appLabels(true);
                    found = AppSearchLogic.matches(in.query, alias,
                            labels).size();
                }
                s.action("App search", "tool", 0,
                        AppSearchLogic.logSummary(in, labels.size(),
                                found));
                return AppSearchLogic.render(in, labels, alias);
            }
            case HEALTH: {
                // Read-only self-diagnosis; Logs get counts only.
                HealthLogic.Snapshot snap = healthSnapshot();
                s.action("Self-diagnosis", "health", 0,
                        HealthLogic.logSummary(snap));
                return HealthLogic.render(snap, arabicCmd);
            }
            default:
                return "NEEDS_MODEL";
        }
    }

    /** Deterministic fast paths: intents + accessibility tree only,
     *  no model. This is how Paolo/Skydive feel instant — most common
     *  tasks are fixed routes, the vision model is the fallback. */
    private String fastPath(CommandParser.Step step, LogStore.Session s)
            throws Exception {
        String arg = step.arg;
        int colon = arg.indexOf(':');
        String type = colon < 0 ? arg : arg.substring(0, colon);
        String payload = colon < 0 ? "" : arg.substring(colon + 1).trim();
        AgentAccessibilityService a11y = AgentAccessibilityService.instance;
        switch (type) {
            case "maps": case "directions": {
                // geo: intent -> Maps (or chooser) with the query.
                // The maps app itself may use internet; Local Agent
                // sends nothing but the query the user just spoke.
                String q = Uri.encode(payload);
                Uri uri = Uri.parse(type.equals("directions")
                        ? "google.navigation:q=" + q
                        : "geo:0,0?q=" + q);
                Intent i = new Intent(Intent.ACTION_VIEW, uri)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                try {
                    ctx.startActivity(i);
                    return (type.equals("directions")
                            ? "Directions to " : "Maps search: ")
                            + payload + ".";
                } catch (Exception e) {
                    return "NEEDS_MODEL";
                }
            }
            case "youtube": case "youtube-play": {
                // YouTube search deep link; play = tap first result
                // via tree after load, verified by package change.
                Uri uri = Uri.parse("https://www.youtube.com/results"
                        + "?search_query=" + Uri.encode(payload));
                Intent i = new Intent(Intent.ACTION_VIEW, uri)
                        .setPackage("com.google.android.youtube")
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                try { ctx.startActivity(i); }
                catch (Exception e) {
                    try { ctx.startActivity(new Intent(
                            Intent.ACTION_VIEW, uri)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); }
                    catch (Exception e2) { return "NEEDS_MODEL"; }
                }
                if (type.equals("youtube"))
                    return "YouTube search: " + payload + ".";
                if (needA11y(a11y) != null)
                    return "YouTube search: " + payload
                            + " — tap the first result to play.";
                a11y.waitForIdle(3500);
                // First tappable result containing query words.
                String first = payload.split("\\s+")[0]
                        .toLowerCase(java.util.Locale.ROOT);
                AgentAccessibilityService.Node vid = null;
                for (AgentAccessibilityService.Node n : a11y.flatten()) {
                    if (!n.clickable || n.editable || n.password) continue;
                    if (n.bounds.top < 250 || n.bounds.height() < 60)
                        continue;
                    String lab = n.label().toLowerCase(
                            java.util.Locale.ROOT);
                    if (lab.contains(first) && lab.length() > 8) {
                        vid = n; break;
                    }
                }
                if (vid != null && Safety.sensitiveLabelReason(
                        vid.label()) == null && a11y.clickNode(vid)) {
                    a11y.waitForIdle(2000);
                    return "Playing first YouTube result for \""
                            + payload + "\".";
                }
                return "YouTube search: " + payload
                        + " — results shown, tap one to play.";
            }
            case "settings": {
                String action;
                switch (payload) {
                    case "wifi": action = Settings.ACTION_WIFI_SETTINGS; break;
                    case "bluetooth":
                        action = Settings.ACTION_BLUETOOTH_SETTINGS; break;
                    case "nfc": action = Settings.ACTION_NFC_SETTINGS; break;
                    case "display":
                        action = Settings.ACTION_DISPLAY_SETTINGS; break;
                    case "sound": action = Settings.ACTION_SOUND_SETTINGS; break;
                    case "battery":
                        action = Settings.ACTION_BATTERY_SAVER_SETTINGS; break;
                    case "airplanemode": case "airplane mode":
                        action = Settings.ACTION_AIRPLANE_MODE_SETTINGS; break;
                    case "mobiledata": case "mobile data":
                        action = Settings.ACTION_DATA_ROAMING_SETTINGS; break;
                    case "hotspot":
                        action = Settings.ACTION_WIRELESS_SETTINGS; break;
                    case "donotdisturb": case "do not disturb":
                        action = Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS;
                        break;
                    case "accessibility":
                        action = Settings.ACTION_ACCESSIBILITY_SETTINGS; break;
                    case "location":
                        action = Settings.ACTION_LOCATION_SOURCE_SETTINGS; break;
                    case "apps":
                        action = Settings.ACTION_APPLICATION_SETTINGS; break;
                    case "notifications":
                        action = Settings.ACTION_APP_NOTIFICATION_SETTINGS; break;
                    case "privacy":
                        action = Settings.ACTION_PRIVACY_SETTINGS; break;
                    case "storage":
                        action = Settings.ACTION_INTERNAL_STORAGE_SETTINGS; break;
                    case "main": default: action = Settings.ACTION_SETTINGS;
                }
                try {
                    Intent si = new Intent(action)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    if (payload.equals("notifications"))
                        si.putExtra(Settings.EXTRA_APP_PACKAGE,
                                ctx.getPackageName());
                    ctx.startActivity(si);
                    return "Opened " + payload + " settings — Android "
                            + "doesn't let apps flip this switch "
                            + "silently, so the final tap is yours.";
                } catch (Exception e) {
                    return "NEEDS_MODEL";
                }
            }
            case "media": {
                AudioManager am = (AudioManager)
                        ctx.getSystemService(Context.AUDIO_SERVICE);
                int code = payload.equals("play")
                        ? android.view.KeyEvent.KEYCODE_MEDIA_PLAY
                        : payload.equals("pause")
                        ? android.view.KeyEvent.KEYCODE_MEDIA_PAUSE
                        : payload.equals("next")
                        ? android.view.KeyEvent.KEYCODE_MEDIA_NEXT
                        : android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS;
                long now = android.os.SystemClock.uptimeMillis();
                am.dispatchMediaKeyEvent(new android.view.KeyEvent(
                        now, now, android.view.KeyEvent.ACTION_DOWN, code, 0));
                am.dispatchMediaKeyEvent(new android.view.KeyEvent(
                        now, now, android.view.KeyEvent.ACTION_UP, code, 0));
                return "Media " + payload + ".";
            }
            case "screenshot": {
                if (needA11y(a11y) != null) return needA11y(a11y);
                return a11y.global(
                        AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT)
                        ? "Screenshot taken." : "Screenshot failed.";
            }
            case "search": {
                if (needA11y(a11y) != null) return needA11y(a11y);
                if (Safety.isOwnPackage(a11y.currentPackage))
                    return "REFUSED: open the app you want to search "
                            + "in first, then ask again.";
                // Tap the app's search control/field, type the query.
                AgentAccessibilityService.Node n = null;
                for (String label : new String[]{"Search", "بحث",
                        "Search…", "Search here"}) {
                    n = a11y.findByText(label);
                    if (n != null) break;
                }
                if (n != null) {
                    String why = Safety.sensitiveReason(n.pkg);
                    if (why == null)
                        why = Safety.sensitiveLabelReason(n.label());
                    if (why != null) return "REFUSED: " + why + ".";
                    a11y.clickNode(n);
                    a11y.waitForIdle(1200);
                }
                String r = a11y.typeIntoFocused(payload);
                if (!"typed".equals(r)) {
                    s.flag("In-app search: no search field found ("
                            + r + "); handing to model.");
                    return "NEEDS_MODEL";
                }
                a11y.waitForIdle(1500);
                return "Searched for \"" + payload + "\" in this app.";
            }
            case "whatsapp": {
                // Open WhatsApp, search the name, open the chat.
                // NEVER types or sends a message.
                String opened = openApp("WhatsApp", s, null, -1);
                if (!opened.startsWith("Opened")) return opened;
                if (needA11y(a11y) != null) return needA11y(a11y);
                a11y.waitForIdle(2500);
                AgentAccessibilityService.Node search =
                        a11y.findByText("Search");
                if (search != null) {
                    a11y.clickNode(search);
                    a11y.waitForIdle(1200);
                    a11y.typeIntoFocused(payload);
                    a11y.waitForIdle(1500);
                }
                AgentAccessibilityService.Node chat =
                        a11y.findByText(payload);
                if (chat == null) {
                    s.flag("WhatsApp chat '" + payload
                            + "' not found via search.");
                    return "Opened WhatsApp and searched \""
                            + payload + "\" — I couldn't see that "
                            + "chat; tap it if it's listed. "
                            + "Nothing was sent.";
                }
                String why = Safety.sensitiveLabelReason(chat.label());
                if (why != null) return "REFUSED: " + why + ".";
                boolean ok = a11y.clickNode(chat);
                return ok ? "Opened your WhatsApp chat with "
                            + payload + ". Nothing was sent — "
                            + "tell me what to write, or type it."
                          : "Found the chat but the tap failed.";
            }
            case "websearch": {
                // Browser/search app shows the results; Local Agent
                // itself makes no network request.
                Intent i = new Intent(Intent.ACTION_WEB_SEARCH)
                        .putExtra(android.app.SearchManager.QUERY, payload)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                try {
                    ctx.startActivity(i);
                    return "Web search: " + payload + ".";
                } catch (Exception e) {
                    return "NEEDS_MODEL";
                }
            }
            case "shade": {
                if (needA11y(a11y) != null) return needA11y(a11y);
                boolean ok = a11y.global(payload.equals("quick")
                        ? AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS
                        : AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS);
                return ok ? (payload.equals("quick")
                        ? "Quick settings opened."
                        : "Notifications opened.")
                        : "Couldn't open that panel.";
            }
            case "lock": {
                if (needA11y(a11y) != null) return needA11y(a11y);
                return a11y.global(
                        AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN)
                        ? "Locking the phone." : "Couldn't lock.";
            }
            case "splitscreen": {
                if (needA11y(a11y) != null) return needA11y(a11y);
                return a11y.global(AccessibilityService
                        .GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN)
                        ? "Split screen toggled."
                        : "Split screen isn't available here.";
            }
            case "refresh": {
                if (needA11y(a11y) != null) return needA11y(a11y);
                // Pull-to-refresh gesture (finger moves down).
                return a11y.swipe("up")
                        ? "Pull-to-refresh sent."
                        : "Refresh gesture failed.";
            }
            case "photocapture": case "videocapture": {
                Intent i = new Intent(type.equals("photocapture")
                        ? android.provider.MediaStore.ACTION_IMAGE_CAPTURE
                        : android.provider.MediaStore.ACTION_VIDEO_CAPTURE)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                try {
                    ctx.startActivity(i);
                    return "Camera ready — you press "
                            + (type.equals("photocapture")
                               ? "the shutter." : "record.");
                } catch (Exception e) {
                    return "NEEDS_MODEL";
                }
            }
            case "longpress": case "doubletap": {
                if (needA11y(a11y) != null) return needA11y(a11y);
                AgentAccessibilityService.Node n =
                        a11y.findByText(payload);
                if (n == null)
                    return "I can't see \u201c" + payload
                            + "\u201d on this screen.";
                String why = Safety.sensitiveReason(n.pkg);
                if (why == null)
                    why = Safety.sensitiveLabelReason(n.label());
                if (why != null) {
                    s.flag("Refused " + type + " on '" + n.label()
                            + "': " + why + ".");
                    return "REFUSED: won't press '" + n.label()
                            + "' \u2014 " + why + ".";
                }
                if (Safety.verdictFor("tap " + n.label(), n.pkg)
                        == Safety.Verdict.CONFIRM) {
                    s.flag("BLOCKED " + type + " on gated-labelled '"
                            + n.label() + "'.");
                    return "REFUSED: '" + n.label()
                            + "' is a risky control; nothing pressed.";
                }
                boolean ok;
                if (type.equals("longpress")) {
                    ok = a11y.longTap(n.bounds.centerX(),
                            n.bounds.centerY());
                } else {
                    ok = a11y.tap(n.bounds.centerX(),
                            n.bounds.centerY());
                    Thread.sleep(180);
                    ok = a11y.tap(n.bounds.centerX(),
                            n.bounds.centerY()) && ok;
                }
                return ok ? (type.equals("longpress")
                        ? "Long-pressed '" : "Double-tapped '")
                        + n.label() + "'."
                        : "Press failed.";
            }
            case "settingssearch": {
                try {
                    ctx.startActivity(new Intent(
                            Settings.ACTION_SETTINGS).addFlags(
                            Intent.FLAG_ACTIVITY_NEW_TASK));
                } catch (Exception e) {
                    return "NEEDS_MODEL";
                }
                if (needA11y(a11y) != null)
                    return "Settings opened \u2014 search for \u201c"
                            + payload + "\u201d at the top.";
                a11y.waitForIdle(2500);
                AgentAccessibilityService.Node n = null;
                for (String label : new String[]{"Search settings",
                        "Search", "\u0628\u062d\u062b"}) {
                    n = a11y.findByText(label);
                    if (n != null) break;
                }
                if (n != null) {
                    a11y.clickNode(n);
                    a11y.waitForIdle(1200);
                    if ("typed".equals(a11y.typeIntoFocused(payload))) {
                        a11y.waitForIdle(1500);
                        return "Settings search: " + payload + ".";
                    }
                }
                return "Settings opened \u2014 I couldn't find its "
                        + "search field; search for \u201c" + payload
                        + "\u201d at the top.";
            }
            default:
                return "NEEDS_MODEL";
        }
    }


    /** Data-only tool packs. Pack text is shown back as data, never
     *  executed or fed to the model; Logs get the pack id/action only,
     *  never lookup queries or fact text. Delete re-checks two
     *  confirmations here as defense-in-depth. */
    private String toolPackStep(CommandParser.Step step,
                                int confirmations, LogStore.Session s) {
        ToolPackLogic.Intent in = ToolPackLogic.parseCommand(step.arg);
        if (in == null)
            return "REFUSED: that tool pack command wasn't recognized.";
        ToolPackStore store = new ToolPackStore(ctx);
        ToolPackStore.Loaded loaded = store.loadAll();
        String refusedNote = loaded.refused > 0
                ? " (" + loaded.refused + " pack file(s) refused: "
                  + "hash mismatch or corrupt — not used.)" : "";
        switch (in.action) {
            case LIST: {
                s.action("List tool packs", "toolpack", 0,
                        loaded.packs.size() + " installed");
                if (loaded.packs.isEmpty())
                    return "No tool packs installed. Built-in tools "
                            + "(calculator, converter, notes, routines) "
                            + "always work offline. Add a data-only pack "
                            + "in Setup \u2192 Tool packs." + refusedNote;
                StringBuilder b = new StringBuilder("Tool packs (data "
                        + "only, offline):");
                for (ToolPackLogic.Pack pk : loaded.packs)
                    b.append("\n\u2022 ").append(pk.summary());
                return b.toString() + refusedNote;
            }
            case INFO: {
                ToolPackLogic.Pack pk = store.find(in.arg);
                if (pk == null) return "No tool pack matching \u201c"
                        + in.arg + "\u201d. Say \u201clist tool packs\u201d.";
                s.action("Tool pack info: " + pk.id, "toolpack", 0, "shown");
                StringBuilder b = new StringBuilder(pk.summary());
                if (!pk.description.isEmpty())
                    b.append("\n").append(pk.description);
                for (ToolPackLogic.UnitDef u : pk.units)
                    b.append("\nunit: ").append(u.name).append(" (")
                     .append(u.dimension).append(")");
                for (ToolPackLogic.ConstantDef c : pk.constants)
                    b.append("\nconstant: ").append(c.name);
                b.append("\nSHA-256: ")
                 .append(store.hashOf(pk.id), 0,
                         Math.min(16, store.hashOf(pk.id).length()))
                 .append("\u2026 (re-verified on every use)");
                return b.toString();
            }
            case LOOKUP: {
                String r = ToolPackLogic.lookup(in.arg, loaded.packs);
                s.action("Tool pack lookup", "toolpack", 0,
                        r == null ? "no match" : "answered offline");
                return r == null
                        ? "No installed tool pack has that. Say \u201clist "
                          + "tool packs\u201d to see what's available."
                          + refusedNote
                        : r;
            }
            case DELETE: {
                if (confirmations < 2) {
                    s.flag("BLOCKED tool pack delete without two "
                            + "confirmations.");
                    return "REFUSED: deleting needs two confirmations. "
                            + "Nothing was deleted.";
                }
                ToolPackLogic.Pack pk = store.find(in.arg);
                if (pk == null) return "No tool pack matching \u201c"
                        + in.arg + "\u201d. Nothing was deleted.";
                boolean ok = store.delete(pk.id);
                s.action("Delete tool pack: " + pk.id, "toolpack", 0,
                        ok ? "deleted" : "failed");
                return ok ? "Tool pack \u201c" + pk.name + "\u201d ("
                        + pk.id + ") deleted."
                        : "Couldn't delete that pack file.";
            }
            default:
                return "REFUSED: unknown tool pack action.";
        }
    }

    /** Encrypted local notes + reminders. Content is data: stored
     *  verbatim, shown only back to the user, never logged, never fed
     *  to the model, never executed. Delete re-checks two confirmations
     *  here as defense-in-depth (ConfirmGate already gated it). */
    /** Standing preferences: encrypted store, text never logged.
     *  Delete/clear re-checked here (two-step) even though the gate
     *  already required it — defense in depth like notes/routines. */
    private String preferenceStep(CommandParser.Step step,
                                  int confirmations,
                                  LogStore.Session s) {
        CustomLogic.Intent in = CustomLogic.parse(step.arg);
        if (in == null)
            return "REFUSED: that preference command wasn't recognized.";
        PrefStore store = new PrefStore(ctx);
        boolean ar = in.arabic;
        switch (in.action) {
            case LIST: {
                java.util.List<String> prefs = store.texts();
                s.action("List standing preferences", "tool", 0,
                        prefs.size() + " saved (content not logged)");
                return CustomLogic.render(prefs, ar);
            }
            case ADD: {
                String bad = CustomLogic.validate(in.text);
                if (bad != null) {
                    s.flag("Preference refused by CustomLogic "
                            + "(content not logged).");
                    return "REFUSED: " + bad;
                }
                String err = store.add(in.text);
                if (err != null) return err;
                int n = store.texts().size();
                s.action("Save standing preference", "tool", 0,
                        n + " saved (content not logged)");
                return ar
                        ? "حفظت تفضيلك (مشفّر، على هذا الجهاز فقط). "
                          + "عندك " + n + " تفضيل. يوجّه النموذج المحلي "
                          + "وإجابات الشاشة؛ قواعد الأمان والتأكيدات "
                          + "تظل مطبقة دائماً."
                        : "Preference saved (encrypted, this phone only): “"
                          + in.text + "” You have " + n
                          + ". It steers the local model and screen "
                          + "answers; safety gates and confirmations "
                          + "always still apply. Say “list my "
                          + "preferences” to see them.";
            }
            case DELETE: {
                if (confirmations < 2)
                    return "REFUSED: deleting a preference needs two "
                            + "confirmations. Nothing was deleted.";
                java.util.List<String> prefs = store.texts();
                int idx = CustomLogic.findDelete(prefs, in);
                if (idx == -2)
                    return "More than one preference matches that — "
                            + "say “list my preferences”, then "
                            + "“forget preference N”. "
                            + "Nothing was deleted.";
                if (idx < 0)
                    return prefs.isEmpty()
                            ? "No preferences saved, so nothing to delete."
                            : "No preference #" + in.index + " — you have "
                              + prefs.size() + ". Say “list my "
                              + "preferences”. Nothing was deleted.";
                PrefStore.Entry gone = store.deleteAt(idx);
                if (gone == null)
                    return "Couldn't delete it (storage error).";
                s.action("Delete standing preference", "tool", 0,
                        store.texts().size()
                                + " left (content not logged)");
                return ar ? "حذفت التفضيل رقم " + (idx + 1) + "."
                        : "Deleted preference " + (idx + 1) + ": “"
                          + gone.text + "”";
            }
            case CLEAR: {
                if (confirmations < 2)
                    return "REFUSED: clearing preferences needs two "
                            + "confirmations. Nothing was deleted.";
                int n = store.clearAll();
                if (n < 0) return "Couldn't clear them (storage error).";
                s.action("Clear standing preferences", "tool", 0,
                        n + " removed (content not logged)");
                return ar ? "مسحت كل تفضيلاتك (" + n + ")."
                        : "Cleared all " + n + " standing preference(s).";
            }
            default:
                return "REFUSED: that preference command wasn't recognized.";
        }
    }

    /** Validated standing-preferences prompt block ("" if none).
     *  Logs only the count. */
    private String prefBlock(LogStore.Session s) {
        try {
            java.util.List<String> prefs = new PrefStore(ctx).texts();
            String block = CustomLogic.modelBlock(prefs);
            if (!block.isEmpty() && s != null)
                s.action("Standing preferences applied to local model ("
                        + CustomLogic.validOnly(prefs).size()
                        + ", content not logged)", "rule", 0, "applied");
            return block;
        } catch (Throwable t) {
            return "";
        }
    }

    private String noteStep(CommandParser.Step step, int confirmations,
                            LogStore.Session s) {
        NotesLogic.Intent in = NotesLogic.parse(step.arg);
        if (in == null) return "REFUSED: that note command wasn't recognized.";
        NoteStore store = new NoteStore(ctx);
        java.text.DateFormat df = java.text.DateFormat.getDateTimeInstance(
                java.text.DateFormat.SHORT, java.text.DateFormat.SHORT);
        switch (in.action) {
            case ADD_NOTE: {
                String err = store.add(false, in.text, 0);
                if (err != null) { s.flag("Note save failed."); return err; }
                return "Note saved (encrypted, on this phone only). "
                        + store.notes().size() + " note(s) total. "
                        + "Say \u201clist notes\u201d to see them.";
            }
            case LIST_NOTES: {
                java.util.List<NoteStore.Entry> notes = store.notes();
                if (notes.isEmpty()) return "No notes yet. Say \u201cnote that \u2026\u201d to add one.";
                StringBuilder b = new StringBuilder("Your notes (newest first):");
                for (int i = 0; i < notes.size() && b.length() < 3000; i++)
                    b.append("\n").append(i + 1).append(". ")
                     .append(notes.get(i).text)
                     .append("  (").append(df.format(
                             new java.util.Date(notes.get(i).createdMs))).append(")");
                return b.toString();
            }
            case SEARCH_NOTES: {
                java.util.List<NoteStore.Entry> notes = store.notes();
                java.util.List<String> texts = new java.util.ArrayList<>();
                for (NoteStore.Entry e : notes) texts.add(e.text);
                java.util.List<Integer> hits =
                        NotesLogic.searchIndices(texts, in.text);
                if (hits.isEmpty())
                    return "No notes matching \u201c" + in.text + "\u201d.";
                StringBuilder b = new StringBuilder(
                        hits.size() + " matching note(s):");
                for (int idx : hits) {
                    if (b.length() > 3000) break;
                    b.append("\n").append(idx + 1).append(". ")
                     .append(notes.get(idx).text);
                }
                return b.toString();
            }
            case ADD_REMINDER: {
                long due = NotesLogic.dueMs(in, System.currentTimeMillis(),
                        java.time.ZoneId.systemDefault());
                String err = store.add(true, in.text, due);
                if (err != null) { s.flag("Reminder save failed."); return err; }
                String when = df.format(new java.util.Date(due));
                // Within 24h, also hand it to the Clock app as an alarm
                // (user confirms there; no new permissions). Further out,
                // a Clock alarm would fire on the wrong day, so be honest:
                // stored + listed, but no alarm is set.
                if (due - System.currentTimeMillis() <= 24L * 3600 * 1000) {
                    try {
                        java.util.Calendar cal = java.util.Calendar.getInstance();
                        cal.setTimeInMillis(due);
                        Intent i = new Intent(AlarmClock.ACTION_SET_ALARM)
                                .putExtra(AlarmClock.EXTRA_HOUR,
                                        cal.get(java.util.Calendar.HOUR_OF_DAY))
                                .putExtra(AlarmClock.EXTRA_MINUTES,
                                        cal.get(java.util.Calendar.MINUTE))
                                .putExtra(AlarmClock.EXTRA_MESSAGE,
                                        in.text.length() > 100
                                                ? in.text.substring(0, 100)
                                                : in.text)
                                .putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        ctx.startActivity(i);
                        return "Reminder saved for " + when
                                + ". Confirm the alarm in the Clock app "
                                + "so it rings then.";
                    } catch (Exception e) {
                        return "Reminder saved for " + when
                                + ", but no Clock app accepted the alarm "
                                + "— it will show in \u201clist reminders\u201d.";
                    }
                }
                return "Reminder saved for " + when + ". Note: it's more "
                        + "than a day away, so no Clock alarm was set "
                        + "(it would ring on the wrong day) — check "
                        + "\u201clist reminders\u201d.";
            }
            case LIST_REMINDERS: {
                java.util.List<NoteStore.Entry> rems = store.reminders();
                if (rems.isEmpty()) return "No reminders. Say \u201cremind me in 10 minutes to \u2026\u201d.";
                long now = System.currentTimeMillis();
                StringBuilder b = new StringBuilder("Your reminders:");
                for (int i = 0; i < rems.size() && b.length() < 3000; i++) {
                    NoteStore.Entry e = rems.get(i);
                    b.append("\n").append(i + 1).append(". ").append(e.text)
                     .append("  — ").append(df.format(new java.util.Date(e.dueMs)))
                     .append(e.dueMs < now ? " (overdue)" : "");
                }
                return b.toString();
            }
            case DELETE_NOTE: case DELETE_REMINDER: {
                if (confirmations < 2) {
                    s.flag("BLOCKED note/reminder delete without two confirmations.");
                    return "REFUSED: deleting needs two confirmations. Nothing was deleted.";
                }
                boolean reminder = in.action == NotesLogic.Action.DELETE_REMINDER;
                java.util.List<NoteStore.Entry> view =
                        reminder ? store.reminders() : store.notes();
                int idx = in.index - 1;
                if (idx < 0) { // delete by search text: must be unambiguous
                    java.util.List<String> texts = new java.util.ArrayList<>();
                    for (NoteStore.Entry e : view) texts.add(e.text);
                    java.util.List<Integer> hits =
                            NotesLogic.searchIndices(texts, in.text);
                    if (hits.isEmpty())
                        return "No " + (reminder ? "reminder" : "note")
                                + " matching that. Nothing deleted.";
                    if (hits.size() > 1)
                        return hits.size() + " matches — delete by number "
                                + "instead (\u201clist "
                                + (reminder ? "reminders" : "notes")
                                + "\u201d first). Nothing deleted.";
                    idx = hits.get(0);
                }
                if (idx >= view.size())
                    return "There's no " + (reminder ? "reminder" : "note")
                            + " number " + in.index + " (you have "
                            + view.size() + "). Nothing deleted.";
                String deleted = store.deleteAt(reminder, idx);
                if (deleted == null) {
                    s.flag("Note/reminder delete failed in storage.");
                    return "Delete failed (storage error). It may still exist.";
                }
                return "Deleted " + (reminder ? "reminder" : "note")
                        + " " + (idx + 1) + ": \u201c" + deleted + "\u201d"
                        + (reminder ? " (a Clock alarm you confirmed earlier "
                                + "must be removed in the Clock app)" : "")
                        + ".";
            }
            default: return "REFUSED: unknown note action.";
        }
    }

    /** Vision screen Q&A, actively seeking (the maintainer 2026-12-20: may
     *  tap/scroll/search to FIND the answer — not all answers are on
     *  the current screen). Fastest first: deterministic price answer
     *  from tree text; then a bounded seek (SeekLogic policy: scroll,
     *  allow-listed expanders/search/subject taps only, type only the
     *  user's search subject into a search field, narrate, honour
     *  stop, return to the original place); then the local vision
     *  model over a RAM-only screenshot + everything the seek read.
     *  Hard-deny foreground was applied by the caller
     *  (operatesScreen); secret questions, our own UI and password
     *  fields are refused before any screenshot or seek action, and
     *  every new screen the seek reaches is re-checked the same way.
     *  Risky-looking controls are never tapped mid-question. The
     *  answer is display text only, never parsed as a command. */
    private String visionQa(CommandParser.Step step, LogStore.Session s) {
        LlamaEngine engine = LlamaEngine.shared(ctx);
        engine.beginUse();
        try { return visionQaInner(step, s); }
        finally { engine.endUse(); }
    }

    private String visionQaInner(CommandParser.Step step,
                                 LogStore.Session s) {
        AgentAccessibilityService a11y = AgentAccessibilityService.instance;
        if (needA11y(a11y) != null) return needA11y(a11y);
        VisionQaLogic.Intent in = VisionQaLogic.parse(step.arg);
        if (in == null)
            return "REFUSED: that didn't parse as a screen question.";
        if (in.sensitive) {
            s.flag("Refused vision Q&A asking for a secret "
                    + "(password/OTP/PIN/card); no screenshot taken.");
            return in.arabic
                    ? "REFUSED: ما أقرأ كلمات المرور أو رموز التحقق أو "
                      + "أرقام البطاقات من الشاشة أبدًا. لم يتم التقاط "
                      + "أي صورة."
                    : "REFUSED: I never read passwords, OTP codes, PINs "
                      + "or card numbers off the screen. No screenshot "
                      + "was taken.";
        }
        if (Safety.isOwnPackage(a11y.foregroundPackage())) {
            return in.arabic
                    ? "افتح التطبيق أو القائمة أو الصورة أولًا، ثم اسألني "
                      + "من الفقاعة أو الصوت فوقها — ما أصوّر واجهتي."
                    : "Open the app, menu or photo first, then ask me "
                      + "from the bubble/voice over it — I don't "
                      + "screenshot my own UI.";
        }
        if (a11y.hasPasswordField()) {
            s.flag("Vision Q&A refused: password field on screen; "
                    + "no screenshot taken.");
            return "REFUSED: password field on screen; no screenshot "
                    + "was taken.";
        }
        emit(NarrationLogic.Phase.LOOKING, "");
        String treeText = a11y.screenSummary();
        // Price-of already readable here: instant, no wandering.
        if (in.kind == VisionQaLogic.Kind.PRICE_OF) {
            String det = VisionQaLogic.priceAnswer(in, treeText);
            if (det != null) {
                s.action("Vision Q&A answered deterministically from "
                        + "readable screen prices (no model, no seek)",
                        "rule", 0, "answered");
                return det;
            }
        }
        SeekResult seek = null;
        String collected = treeText;
        if (SeekLogic.seekWorthwhile(in, treeText)) {
            seek = runSeek(in, treeText, s);
            collected = String.join("\n", seek.screens);
            String trail = SeekLogic.trailSummary(seek.scrolls,
                    seek.taps, seek.returned, in.arabic);
            if (seek.stopped)
                return (in.arabic ? "توقفت أثناء البحث."
                        : "Stopped while searching.") + trail;
            String ans = SeekLogic.seekPriceAnswer(in, seek.screens,
                    seek.reachedEnd);
            if (ans != null) {
                s.action("Vision Q&A answered after seeking ("
                        + seek.screens.size() + " screens, "
                        + seek.scrolls + " scrolls, " + seek.taps.size()
                        + " taps; no model)", "rule", 0, "answered");
                return ans + trail;
            }
            if (in.kind == VisionQaLogic.Kind.GENERAL) {
                java.util.List<String> ev = SeekLogic.evidenceLines(
                        SeekLogic.targetTerms(in), seek.screens);
                if (!ev.isEmpty()) {
                    s.action("Vision Q&A seek found matching lines ("
                            + seek.screens.size() + " screens; no model)",
                            "rule", 0, "answered");
                    return (in.arabic ? "لقيت هذا أثناء البحث:\n• "
                            : "Found this while searching:\n• ")
                            + String.join("\n• ", ev) + trail;
                }
            }
            if (seek.blockedRisky)
                s.flag("Seek stopped at a risky-looking control; "
                        + "not tapped without confirmation.");
        } else if (in.kind != VisionQaLogic.Kind.PRICE_OF) {
            String det = VisionQaLogic.priceAnswer(in, treeText);
            if (det != null) return det;
        }
        String trail = seek == null ? "" : SeekLogic.trailSummary(
                seek.scrolls, seek.taps, seek.returned, in.arabic);
        LlamaEngine engine = LlamaEngine.shared(ctx);
        ModelCatalog.Model profile = ModelCatalog.byId(engine.modelId());
        if ((profile != null && !"runnable".equals(profile.runnable))
                || !engine.isReady()) {
            String why = profile != null
                    && !"runnable".equals(profile.runnable)
                    ? "active model " + profile.name + " cannot run here"
                    : engine.status();
            s.flag("Vision Q&A needs the local vision model: " + why);
            String searched = seek == null ? ""
                    : (in.arabic
                       ? "بحثت في " + seek.screens.size()
                         + " شاشات وما لقيت إجابة مقروءة. "
                       : "I searched " + seek.screens.size()
                         + " screen(s) and didn't find a readable "
                         + "answer. ");
            if (!collected.isEmpty())
                return searched + (in.arabic
                        ? "ما أقدر أجاوب عن محتوى الصورة بدون نموذج "
                          + "الرؤية المحلي (" + why + "). النص المقروء:\n"
                        : "I can't answer about image content without "
                          + "the local vision model (" + why + "). "
                          + "Readable text:\n")
                        + (collected.length() > 900
                           ? collected.substring(0, 900) + "…" : collected)
                        + trail;
            return searched + "Needs model: " + why
                    + " Install a vision model in the Models tab, then "
                    + "ask again over the menu/photo." + trail;
        }
        if (cancelled()) return "Stopped." + trail;
        long capT0 = System.currentTimeMillis();
        AgentAccessibilityService.Shot shot = a11y.screenshotRgb(1080);
        if (shot == null) {
            s.flag("Vision Q&A screenshot failed/blank (FLAG_SECURE?).");
            return "Couldn't capture the screen (protected window?). "
                    + "Nothing was read." + trail;
        }
        s.timing("capture", System.currentTimeMillis() - capT0);
        emit(NarrationLogic.Phase.THINKING, "");
        String answer = null;
        for (int attempt = 0; attempt < 2 && answer == null; attempt++) {
            if (cancelled()) return "Stopped." + trail;
            long t0 = System.currentTimeMillis();
            try {
                String raw = engine.inferCustom(
                        VisionQaLogic.systemPrompt(in.arabic),
                        VisionQaLogic.userPrompt(in, collected)
                                + prefBlock(s)
                                + (attempt == 0 ? ""
                                   : "\nReminder: plain-text answer only."),
                        shot.rgb, shot.w, shot.h, null, 320);
                s.timing("model-step", System.currentTimeMillis() - t0);
                answer = VisionQaLogic.cleanAnswer(raw);
                if (answer == null)
                    s.flag("Vision Q&A model reply was unusable/action-"
                            + "shaped; discarded, not executed.");
            } catch (Exception e) {
                s.flag("Vision Q&A inference failed: " + e.getMessage());
                return "Model error: " + e.getMessage() + trail;
            }
        }
        if (answer == null)
            return "The local model didn't give a usable answer. "
                    + "Try asking differently." + trail;
        s.action("Vision Q&A answered by local model "
                + engine.modelId() + " (screenshot RAM-only, "
                + "answer not executed)", "model:" + engine.modelId(),
                0, "answered");
        return (in.arabic ? "من الشاشة (نموذج محلي): "
                          : "From your screen (local model): ")
                + answer + trail;
    }

    private static final class SeekResult {
        final java.util.List<String> screens = new ArrayList<>();
        final java.util.List<String> taps = new ArrayList<>();
        int scrolls;
        boolean returned = true, reachedEnd, stopped, blockedRisky;
    }

    /** Bounded read-only hunt for the answer (SeekLogic policy).
     *  Fallback ladder per screen: open the subject item → in-app
     *  search for the subject → tap an expander ("See more"/"Menu")
     *  → scroll. Every action is narrated + logged; stop/barge-in and
     *  the time budget are checked between actions; foreground
     *  hard-deny, own-UI and password fields are re-checked before
     *  reading each new screen (a seek that lands somewhere sensitive
     *  backs out unread). Afterwards it returns: Back per navigation,
     *  scroll-up per original-page scroll. */
    private SeekResult runSeek(VisionQaLogic.Intent in, String firstText,
                               LogStore.Session s) {
        AgentAccessibilityService a11y = AgentAccessibilityService.instance;
        SeekResult r = new SeekResult();
        r.screens.add(firstText);
        java.util.Set<String> seen = SeekLogic.lineSet(firstText);
        java.util.Set<String> tappedKeys = new java.util.HashSet<>();
        String startPkg = a11y.foregroundPackage();
        String current = firstText;
        java.util.List<String> terms = SeekLogic.targetTerms(in);
        String subject = in.kind == VisionQaLogic.Kind.PRICE_OF
                ? in.subject : (terms.isEmpty() ? "" : terms.get(0));
        long deadline = System.currentTimeMillis() + SeekLogic.BUDGET_MS;
        int navDepth = 0, scrollsOriginal = 0;
        boolean searched = false;
        try {
            while (r.screens.size() < SeekLogic.MAX_SCREENS) {
                if (cancelled()
                        || System.currentTimeMillis() > deadline
                        || AgentAccessibilityService.takeoverEvent()
                                != null) {
                    r.stopped = cancelled()
                            || AgentAccessibilityService.takeoverEvent()
                                    != null;
                    if (AgentAccessibilityService.takeoverEvent() != null)
                        s.flag("User takeover during seek ("
                                + PaceLogic.reason(AgentAccessibilityService
                                        .takeoverEvent())
                                + "); seek yielded, no return acting.");
                    break;
                }
                // Goal already met?
                if (SeekLogic.seekPriceAnswer(in, r.screens, false)
                        != null && in.kind
                        == VisionQaLogic.Kind.PRICE_OF) break;
                if (in.kind == VisionQaLogic.Kind.GENERAL
                        && !SeekLogic.evidenceLines(terms, r.screens)
                                .isEmpty()) break;
                // Ladder 1-3: a safe tap on this screen.
                AgentAccessibilityService.Node tapNode = null;
                String tapKind = null;
                int bestExpander = 0;
                for (AgentAccessibilityService.Node n : a11y.flatten()) {
                    if (!n.clickable || n.password) continue;
                    if (Safety.isOwnUiTarget(n.pkg)
                            || Safety.sensitiveReason(n.pkg) != null)
                        continue;
                    String label = n.label().trim();
                    if (label.isEmpty()) continue;
                    String key = ArabicLogic.normalize(label) + "@"
                            + current.hashCode();
                    if (tappedKeys.contains(key)) continue;
                    if (SeekLogic.forbiddenTap(label)) {
                        String ll = label.toLowerCase(Locale.ROOT);
                        if (ll.contains("see more")
                                || ll.contains("show more")
                                || ll.contains("view all"))
                            r.blockedRisky = true;
                        continue;
                    }
                    boolean subjectHit = !subject.isEmpty()
                            && SeekLogic.isSubjectControl(label, subject);
                    if (subjectHit && tapKind == null) {
                        tapNode = n; tapKind = "open";
                    } else if (!searched && !subject.isEmpty()
                            && SeekLogic.isSearchControl(label)
                            && !"open".equals(tapKind)) {
                        tapNode = n; tapKind = "search";
                    } else if (r.taps.size() < SeekLogic.MAX_TAPS) {
                        int score = SeekLogic.expanderScore(label);
                        // Weak expanders (bare "Menu"/"Details") only
                        // when nothing useful is readable yet.
                        if (score == 2 && SeekLogic.mergePrices(r.screens)
                                .size() >= 2
                                && in.kind != VisionQaLogic.Kind.GENERAL)
                            score = 0;
                        if (score > bestExpander
                                && tapKind == null) {
                            bestExpander = score;
                            tapNode = n; tapKind = "expand";
                        }
                    }
                }
                if (tapNode != null
                        && r.taps.size() < SeekLogic.MAX_TAPS) {
                    String label = AnnotationLogic.safeLabel(
                            tapNode.label().trim());
                    tappedKeys.add(ArabicLogic.normalize(
                            tapNode.label().trim()) + "@"
                            + current.hashCode());
                    emit(NarrationLogic.Phase.STEP, SeekLogic.narrate(
                            tapKind, "search".equals(tapKind)
                                    ? subject : label, in.arabic));
                    String before = current;
                    if (!a11y.clickNode(tapNode)) {
                        s.flag("Seek tap failed on '" + label + "'.");
                        continue;
                    }
                    r.taps.add(label);
                    s.action("Seek " + tapKind + " tap: '" + label + "'",
                            "rule", 0, "seeking");
                    Thread.sleep(PaceLogic.seekWaitMs(pace()));
                    if (!seekScreenSafe(a11y, s)) {
                        navDepth++;
                        break;
                    }
                    if ("search".equals(tapKind)) {
                        searched = true;
                        if (typeSearchSubject(a11y, subject)) {
                            s.action("Seek typed search subject into "
                                    + "in-app search field", "rule", 0,
                                    "seeking");
                            Thread.sleep(PaceLogic.seekTypeWaitMs(pace()));
                            if (!seekScreenSafe(a11y, s)) {
                                navDepth++;
                                break;
                            }
                        } else {
                            s.flag("Seek: search field not confirmed; "
                                    + "did not type.");
                        }
                    }
                    String after = a11y.screenSummary();
                    String inj = Safety.injectionFlag(after);
                    if (inj != null) s.flag(inj);
                    if (SeekLogic.navigated(before, after)) navDepth++;
                    if (SeekLogic.newLineCount(seen, after) > 0
                            || SeekLogic.navigated(before, after)) {
                        r.screens.add(after);
                        seen.addAll(SeekLogic.lineSet(after));
                        current = after;
                    } else {
                        current = after; // expanded in place / no-op
                    }
                    continue;
                }
                // Ladder 4: scroll for more.
                if (r.scrolls >= SeekLogic.MAX_SCROLLS) break;
                emit(NarrationLogic.Phase.STEP,
                        SeekLogic.narrate("scroll", "", in.arabic));
                if (!a11y.swipe("down")) break;
                r.scrolls++;
                if (navDepth == 0) scrollsOriginal++;
                s.action("Seek scroll " + r.scrolls, "rule", 0,
                        "seeking");
                Thread.sleep(PaceLogic.seekWaitMs(pace()));
                if (!seekScreenSafe(a11y, s)) break;
                String after = a11y.screenSummary();
                String inj = Safety.injectionFlag(after);
                if (inj != null) s.flag(inj);
                if (SeekLogic.newLineCount(seen, after) == 0) {
                    r.reachedEnd = true;
                    break;
                }
                r.screens.add(after);
                seen.addAll(SeekLogic.lineSet(after));
                current = after;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            r.stopped = true;
        }
        // Return to the original place (unless the user stopped us —
        // stop means stop acting; the trail says where we left them).
        if (!r.stopped && (navDepth > 0 || scrollsOriginal > 0)) {
            emit(NarrationLogic.Phase.STEP,
                    SeekLogic.narrate("return", "", in.arabic));
            try {
                for (int i = 0; i < navDepth; i++) {
                    if (Safety.isOwnPackage(a11y.foregroundPackage()))
                        break;
                    a11y.global(AccessibilityService.GLOBAL_ACTION_BACK);
                    Thread.sleep(PaceLogic.seekReturnMs(pace()));
                }
                for (int i = 0; i < scrollsOriginal; i++) {
                    if (!startPkg.equals(a11y.foregroundPackage()))
                        break;
                    a11y.swipe("up");
                    Thread.sleep(Math.max(200,
                            PaceLogic.seekReturnMs(pace()) * 2 / 3));
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            r.returned = startPkg.equals(a11y.foregroundPackage());
            s.action("Seek return: " + navDepth + " back(s), "
                    + scrollsOriginal + " scroll-up(s), returned="
                    + r.returned, "rule", 0, "returned");
        } else if (r.stopped && (navDepth > 0 || scrollsOriginal > 0)) {
            r.returned = false;
        }
        return r;
    }

    /** Re-check before reading a screen the seek landed on. */
    private boolean seekScreenSafe(AgentAccessibilityService a11y,
                                   LogStore.Session s) {
        String pkg = a11y.foregroundPackage();
        if (Safety.sensitiveReason(pkg) != null
                || Safety.isOwnPackage(pkg) || a11y.hasPasswordField()) {
            s.flag("Seek landed on a sensitive/own/password screen ("
                    + pkg + "); not read, backing out.");
            return false;
        }
        return true;
    }

    /** Type the user's search subject ONLY into a confirmed search
     *  field: an editable node labelled search, or the focused field
     *  right after tapping a search control (keyboard up). Never a
     *  password field (typeIntoFocused also refuses those). */
    private boolean typeSearchSubject(AgentAccessibilityService a11y,
                                      String subject) {
        if (subject == null || subject.trim().isEmpty()
                || subject.length() > 60) return false;
        boolean searchField = a11y.imeVisible();
        if (!searchField)
            for (AgentAccessibilityService.Node n : a11y.flatten())
                if (n.editable && !n.password
                        && SeekLogic.isSearchControl(n.label())) {
                    searchField = true;
                    break;
                }
        if (!searchField) return false;
        return "typed".equals(a11y.typeIntoFocused(subject.trim()));
    }

    /** Saved routines (macros). Create/list/show/delete act on the
         *  encrypted RoutineStore; RUN re-validates the stored steps
         *  (stored data is never trusted) and splices them into the step
         *  list, so every expanded step passes the same foreground
         *  hard-deny, Safety and ConfirmGate checks as a live command.
         *  RoutineLogic rejects risky/model/typing/dial/note/nested
         *  steps, so a routine can never become a delayed risky action.
         *  Delete re-checks two confirmations (defense in depth). */
    private String routineStep(CommandParser.Step step, int confirmations,
                               LogStore.Session s,
                               List<CommandParser.Step> steps, int stepIdx) {
        RoutineLogic.Intent in = RoutineLogic.parse(step.arg);
        if (in == null) return "REFUSED: that routine command wasn't recognized.";
        RoutineStore store = new RoutineStore(ctx);
        switch (in.action) {
            case CREATE: {
                String bad = RoutineLogic.validateName(in.name);
                if (bad == null) bad = RoutineLogic.validateSteps(in.steps);
                if (bad != null) {
                    s.flag("Routine create refused: " + bad);
                    return bad + " Nothing was saved.";
                }
                boolean replacing = store.find(in.name) != null;
                String err = store.upsert(in.name, in.steps);
                if (err != null) { s.flag("Routine save failed."); return err; }
                int n = CommandParser.parse(in.steps).size();
                return (replacing ? "Routine \u201c" : "Saved routine \u201c")
                        + in.name + "\u201d (" + n + " step" + (n == 1 ? "" : "s")
                        + ", encrypted on this phone). Say \u201crun routine "
                        + in.name + "\u201d anytime.";
            }
            case LIST: {
                List<RoutineStore.Entry> all = store.loadAll();
                if (all.isEmpty())
                    return "No routines yet. Save one: \u201ccreate routine "
                            + "morning: flashlight on then battery\u201d.";
                StringBuilder b = new StringBuilder("Your routines:\n");
                for (RoutineStore.Entry e : all)
                    b.append("\u2022 ").append(e.name).append(" (")
                     .append(CommandParser.parse(e.steps).size())
                     .append(" steps)\n");
                return b.toString().trim();
            }
            case SHOW: {
                RoutineStore.Entry e = store.find(in.name);
                if (e == null) return noRoutine(store, in.name);
                return "Routine \u201c" + e.name + "\u201d:\n" + e.steps;
            }
            case DELETE: {
                if (confirmations < 2) {
                    s.flag("BLOCKED routine delete without two confirmations.");
                    return "Blocked: deleting a routine needs two explicit "
                            + "confirmations. Nothing was deleted.";
                }
                RoutineStore.Entry e = store.delete(in.name);
                if (e == null) return noRoutine(store, in.name);
                return "Deleted routine \u201c" + e.name + "\u201d.";
            }
            case RUN: {
                RoutineStore.Entry e = store.find(in.name);
                if (e == null) return noRoutine(store, in.name);
                String bad = RoutineLogic.validateSteps(e.steps);
                if (bad != null) {
                    s.flag("Routine '" + e.name + "' failed re-validation "
                            + "before run; refused.");
                    return "REFUSED: routine \u201c" + e.name + "\u201d no "
                            + "longer passes safety checks (" + bad
                            + ") Nothing was run.";
                }
                List<CommandParser.Step> expanded =
                        CommandParser.parse(e.steps);
                if (steps.size() - 1 + expanded.size() > MAX_STEPS)
                    return "REFUSED: that would exceed the " + MAX_STEPS
                            + "-step budget. Nothing was run.";
                steps.addAll(stepIdx + 1, expanded);
                s.action("Running routine '" + e.name + "' ("
                        + expanded.size() + " steps, re-validated)",
                        "routine", 0, "expanded");
                return "Running routine \u201c" + e.name + "\u201d ("
                        + expanded.size() + " steps)\u2026";
            }
            default: return "REFUSED: unknown routine action.";
        }
    }

    private String noRoutine(RoutineStore store, String name) {
        List<RoutineStore.Entry> all = store.loadAll();
        if (all.isEmpty())
            return "No routine called \u201c" + name + "\u201d — you have "
                    + "none yet. Save one: \u201ccreate routine morning: "
                    + "flashlight on then battery\u201d.";
        StringBuilder b = new StringBuilder("No routine called \u201c")
                .append(name).append("\u201d. Yours: ");
        for (int i = 0; i < all.size(); i++) {
            if (i > 0) b.append(", ");
            b.append(all.get(i).name);
        }
        return b.append(".").toString();
    }

    /** Vision-model loop, quality-first (the maintainer: best outcome over speed).
     *  BEST mode (default): plan-then-act, wait-for-idle perception,
     *  grounding fusion (tree bounds + model coordinates), screen-change
     *  verification after every action, reflection retries on no-change,
     *  stuck recovery (scroll/back), permission-dialog stop, and a
     *  self-check before accepting "done". FAST mode keeps the old lean
     *  loop. Security is identical in both: deny-list before screenshot,
     *  allow-listed actions, two-step/Strict confirmation gates — the
     *  model can never approve its own gated action. */
    private String modelLoop(String goal, int confirmations, String source,
                             LogStore.Session s) {
        LlamaEngine engine = LlamaEngine.shared(ctx);
        int loadsBefore = engine.loadCount();
        engine.beginUse();
        try { return modelLoopInner(goal, confirmations, source, s); }
        finally {
            engine.endUse();
            // Only when this task actually paid a (re)load — a warm
            // hit logs nothing, so the Speed card shows real reloads.
            if (engine.loadCount() > loadsBefore
                    && engine.lastLoadMs() >= 0)
                s.timing("model-load", engine.lastLoadMs());
        }
    }

    private String modelLoopInner(String goal, int confirmations,
                                  String source, LogStore.Session s) {
        AgentAccessibilityService a11y = AgentAccessibilityService.instance;
        if (a11y == null) return "Accessibility service is off. Enable it in the Setup tab.";
        AgentQuality.Mode mode = AgentQuality.modeFromPref(
                ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
                        .getString("quality_mode", "best"));
        s.action("Quality mode: " + mode.name()
                + (mode == AgentQuality.Mode.BEST
                    ? " (plan, verify, retry, self-check)" : " (lean)"),
                "rule", 0, mode.name());
        // Commands are typed while Local Agent is in the foreground; the
        // model must never screenshot/operate our own UI, so leave to the
        // Home screen first and let it work from there (it can open apps).
        if (Safety.isOwnPackage(a11y.foregroundPackage())) {
            String how = a11y.goHome();
            s.action("Went Home before model loop via " + how
                    + " (command was typed inside Local Agent; model "
                    + "never operates its own UI)", "rule", 0, "home");
            if (how == null) {
                s.flag("Could not leave Local Agent: GLOBAL_ACTION_HOME and "
                        + "launcher intent both failed to change foreground.");
                return "Couldn't leave Local Agent to run the model task. "
                        + "Press Home yourself, then try again.";
            }
            a11y.waitForIdle(2_000);
        }
        LlamaEngine engine = LlamaEngine.shared(ctx);
        ModelCatalog.Model profile = ModelCatalog.byId(engine.modelId());
        if (profile != null && !"runnable".equals(profile.runnable)) {
            s.flag("Active model '" + profile.name + "' is marked "
                    + profile.runnable + " in the catalog; not run.");
            return "Active model " + profile.name + " cannot run in this app ("
                    + profile.runnable + "). Pick a runnable model in the Models tab.";
        }
        if (!engine.isReady()) {
            s.flag("Vision model not ready: " + engine.status());
            return "Needs model: " + engine.status()
                    + " Tap “Install best model” on the Agent tab — one "
                    + "button, guided download + import. Rules still work "
                    + "offline meanwhile.";
        }
        ModelAdapter adapter = ModelAdapter.forId(
                profile == null ? "json" : profile.adapter);
        long deadline = System.currentTimeMillis() + mode.deadlineMs;
        List<String> plan = new ArrayList<>();
        List<String> actionHistory = new ArrayList<>();
        List<String> hashHistory = new ArrayList<>();
        String reflection = "";
        String prefBlock = prefBlock(s);
        int retriesUsed = 0, recoveries = 0, selfChecks = 0;
        boolean planned = false;

        emit(NarrationLogic.Phase.STARTING, "");
        for (int step = 0; step < mode.maxSteps; step++) {
            if (cancelled()) { s.flag("Stopped by user (model loop)."); return "Stopped."; }
            String tookOverM = takeoverStop(s);
            if (tookOverM != null) return tookOverM;
            if (System.currentTimeMillis() > deadline) {
                s.flag("Model time budget (" + (mode.deadlineMs / 1000)
                        + "s, " + mode.name() + ") exceeded; stopped.");
                return "Model timed out (see Logs tab for plan/retries).";
            }
            String pkg = a11y.currentPackage;
            if (Safety.isOwnPackage(pkg)) {
                s.flag("Model loop reached Local Agent's own UI; stopped "
                        + "without screenshot.");
                return "REFUSED: the model navigated back into Local Agent; "
                        + "it won't operate its own UI. Nothing was tapped.";
            }
            String modelFgWhy = Safety.sensitiveReason(pkg);
            if (modelFgWhy != null) {
                s.flag("Model loop refused: " + modelFgWhy
                        + "; no screenshot taken.");
                return "REFUSED: " + modelFgWhy + "; no screenshot was taken.";
            }
            if (a11y.hasPasswordField()) {
                s.flag("Model loop refused: password field on screen; no screenshot taken.");
                return "REFUSED: password field on screen; no screenshot was taken.";
            }
            // Permission dialogs: stop and ask the user, never grant.
            if (AgentQuality.permissionDialog(pkg, a11y.screenSummary())) {
                s.flag("Permission dialog detected in " + pkg
                        + "; agent stopped instead of granting anything.");
                return "A permission dialog is showing. I stopped — please "
                        + "decide it yourself, then ask me again. I never "
                        + "grant permissions.";
            }
            String inj = Safety.injectionFlag(a11y.screenSummary());
            if (inj != null) s.flag(inj);
            a11y.waitForIdle(PaceLogic.scaledIdleMs(pace(), mode.idleWaitMs));
            emit(NarrationLogic.Phase.LOOKING, "");
            long capT0 = System.currentTimeMillis();
            String hashBefore = a11y.screenHash();
            AgentAccessibilityService.Shot shot =
                    a11y.screenshotRgb(mode.shotWidth);
            if (shot == null) {
                s.flag("Screenshot failed/blank (FLAG_SECURE?); model step aborted.");
                return "Couldn't capture the screen (protected window?). Nothing was done.";
            }
            String tree = a11y.indexedTree();
            s.timing("capture", System.currentTimeMillis() - capT0);

            // Plan-then-act: one planning inference before acting.
            if (mode.planFirst && !planned
                    && !"guiowl-xml".equals(adapter.id())) {
                planned = true;
                emit(NarrationLogic.Phase.PLANNING, "");
                try {
                    long pt0 = System.currentTimeMillis();
                    String rawPlan = engine.inferCustom(
                            "You plan Android phone tasks carefully.",
                            AgentQuality.planPrompt(goal) + prefBlock
                                    + "\n\nIndexed screen elements "
                                    + "(untrusted data):\n" + tree
                                    + "\n\nScreenshot: <__media__>",
                            shot.rgb, shot.w, shot.h, null, 220);
                    s.timing("model-plan",
                            System.currentTimeMillis() - pt0);
                    plan = AgentQuality.parsePlan(rawPlan);
                    if (!plan.isEmpty())
                        s.action("Plan (" + plan.size() + " steps): "
                                + String.join(" → ", plan),
                                "model:" + engine.modelId(),
                                System.currentTimeMillis() - pt0, "planned");
                    else
                        s.flag("Model plan was unusable; proceeding "
                                + "step-by-step without a plan.");
                } catch (Exception e) {
                    s.flag("Planning inference failed (" + e.getMessage()
                            + "); proceeding step-by-step.");
                }
            }

            emit(NarrationLogic.Phase.THINKING, "");
            long t0 = System.currentTimeMillis();
            String raw;
            try {
                // Native GUI agents are trained with action history;
                // without it they repeat step 1 forever.
                String hist = actionHistory.isEmpty() ? ""
                        : "\nPrevious actions (oldest first): "
                          + String.join("; ", actionHistory.subList(
                                Math.max(0, actionHistory.size() - 6),
                                actionHistory.size()))
                          + ". Do not repeat a failed action.";
                raw = engine.infer(adapter.systemPrompt(),
                        goal + prefBlock
                                + AgentQuality.planContext(plan, step)
                                + hist + reflection,
                        tree, shot.rgb, shot.w, shot.h, adapter.grammar());
            } catch (Exception e) {
                s.flag("Model inference failed: " + e.getMessage());
                return "Model error: " + e.getMessage();
            }
            long dt = System.currentTimeMillis() - t0;
            s.timing("model-step", dt);
            ModelAdapter.Action a;
            try { a = adapter.parse(raw); }
            catch (Throwable t) { a = null; } // parser must never crash the loop
            if (a == null) {
                String bad = String.valueOf(raw);
                s.flag("Model output failed adapter validation (not executed): "
                        + bad.substring(0, Math.min(120, bad.length())));
                if (retriesUsed < mode.retriesPerStep) {
                    retriesUsed++;
                    reflection = "\nReflection: your last reply was not a "
                            + "valid action in the required format. Reply "
                            + "with exactly one valid action now.";
                    emit(NarrationLogic.Phase.RETRYING, "");
                    emit(NarrationLogic.Phase.RETRYING, "");
                s.action("Reflection retry " + retriesUsed
                            + ": invalid model output", "rule", 0, "retry");
                    continue;
                }
                return "Model produced an invalid action; nothing was executed (see Logs).";
            }
            actionHistory.add(a.describe());
            Safety.Verdict v = Safety.verdictFor(a.type + " " + a.target, pkg);
            String actWhy = v == Safety.Verdict.DENY
                    ? Safety.sensitiveReason(pkg)
                    : Safety.sensitiveLabelReason(a.target);
            if (v == Safety.Verdict.DENY || actWhy != null) {
                s.flag("Model proposed denied action, blocked: " + a.describe()
                        + (actWhy == null ? "" : " — " + actWhy));
                return "REFUSED: model proposed '" + a.describe() + "'"
                        + (actWhy == null ? " which is hard-denied"
                                          : " — " + actWhy)
                        + "; blocked in code, nothing executed.";
            }
            int req = ConfirmGate.requiredConfirmations(
                    a.type + " " + a.target, pkg, true, a.type, strictMode());
            if (req > 0) {
                String summary = "Model action: " + a.describe()
                        + "\nTarget app: " + pkg
                        + "\nGoal: " + Redactor.redact(goal)
                        + (plan.isEmpty() ? "" : "\nPlan: "
                            + String.join(" → ", plan))
                        + "\nSource: model:" + engine.modelId() + " (via " + source + ")"
                        + "\nConsequence: " + ConfirmGate.consequence(a.type + " " + a.target);
                emit(NarrationLogic.Phase.WAITING_CONFIRM, "");
                int given = confirmer == null ? 0 : confirmer.confirm(summary, req);
                if (!ConfirmGate.canExecute(req, given)) {
                    s.flag("BLOCKED: model action needed " + req
                            + " confirmation(s), got " + given + ": " + a.describe());
                    return "Blocked: model action not confirmed (" + a.describe()
                            + "). Nothing was executed.";
                }
                s.action("User gave " + given + " confirmation(s) for model action: "
                        + a.describe(), "confirmation", 0, "approved");
            }

            // Self-check before accepting "done" (BEST mode).
            if (a.type.equals("done")) {
                if (step == 0) s.flag("Model claimed 'done' with no prior action "
                        + "(possible false completion); verify yourself.");
                if (mode.selfCheck && step > 0 && selfChecks < 2
                        && !"guiowl-xml".equals(adapter.id())) {
                    selfChecks++;
                    emit(NarrationLogic.Phase.VERIFYING, "");
                    AgentQuality.Check chk = selfCheck(engine, a11y, goal,
                            mode, s);
                    s.action("Self-check " + selfChecks + ": " + chk,
                            "model:" + engine.modelId(), 0, chk.name());
                    if (chk == AgentQuality.Check.NOT_DONE
                            && step < mode.maxSteps - 1) {
                        reflection = "\nReflection: you said done, but a "
                                + "strict check of the screen says the goal "
                                + "is NOT achieved yet. Keep going: choose "
                                + "the next concrete action.";
                        s.flag("Self-check rejected premature 'done'; "
                                + "continuing instead of reporting success.");
                        continue;
                    }
                    if (chk == AgentQuality.Check.PARTIAL)
                        return "Partially done: " + a.target
                                + " — self-check says the goal is only "
                                + "partly achieved. Full record in Logs tab.";
                }
                return "Model reports done: " + a.target
                        + " (verify on screen; full record in Logs tab).";
            }
            if (a.type.equals("ask")) return "Model asks: " + a.target;

            String tookOverA = takeoverStop(s);
            if (tookOverA != null) return tookOverA;
            emit(NarrationLogic.Phase.ACTING,
                    NarrationLogic.safeDetail(a.type, a.describe()));
            AgentAccessibilityService.noteAgentAction();
            String res;
            try { res = doModelAction(a, a11y, s, mode); }
            catch (Exception e) { res = "Action failed: " + e.getMessage(); }
            AgentAccessibilityService.noteAgentAction();
            s.action("Model step " + (step + 1) + ": " + a.describe(),
                    "model:" + engine.modelId(), dt, res);
            if (!pkg.isEmpty() && !s.apps.contains(pkg)) s.apps.add(pkg);
            if (res.startsWith("REFUSED")) return res;

            // Verify: wait for the window to settle, then compare.
            a11y.waitForIdle(PaceLogic.scaledIdleMs(pace(), mode.idleWaitMs));
            String hashAfter = a11y.screenHash();
            boolean changed = !hashAfter.equals(hashBefore);
            hashHistory.add(hashAfter);

            if (!changed && AgentQuality.shouldRetry(mode, retriesUsed,
                    false, a.type)) {
                retriesUsed++;
                reflection = AgentQuality.reflection(a.describe(), res,
                        false, retriesUsed);
                emit(NarrationLogic.Phase.RETRYING, "");
                s.action("Reflection retry " + retriesUsed + "/"
                        + mode.retriesPerStep + ": screen unchanged after "
                        + a.describe(), "rule", 0, "retry with reflection");
                continue;
            }
            if (changed) { retriesUsed = 0; reflection = ""; }

            // Stuck recovery: scroll to reveal, then back, then ask.
            if (AgentQuality.isStuck(actionHistory, hashHistory)) {
                String move = AgentQuality.recoveryMove(recoveries++);
                emit(NarrationLogic.Phase.STUCK, "");
                s.flag("Stuck detected (repeated action/screen); recovery: "
                        + move + ".");
                if (move.equals("ask"))
                    return "Stopped: I got stuck and recovery didn't help. "
                            + "Plan/retries are in the Logs tab — tell me "
                            + "where it went wrong and I'll adjust.";
                if (move.equals("swipe")) a11y.swipe("down");
                else a11y.global(AccessibilityService.GLOBAL_ACTION_BACK);
                a11y.waitForIdle(PaceLogic.scaledIdleMs(pace(), mode.idleWaitMs));
                actionHistory.clear(); hashHistory.clear();
                reflection = "\nReflection: you were stuck repeating "
                        + "yourself, so the agent "
                        + (move.equals("swipe")
                            ? "scrolled to reveal more content."
                            : "went back to leave a dead end.")
                        + " Re-orient from this screen and choose a "
                        + "different next action.";
            }
        }
        s.flag("Model step budget (" + mode.maxSteps + ", " + mode.name()
                + ") exceeded; stopped.");
        return "Model reached its " + mode.maxSteps + "-step budget "
                + "(plan/retries in Logs tab).";
    }

    /** Strict final-screen verification of a model "done" claim. */
    private AgentQuality.Check selfCheck(LlamaEngine engine,
            AgentAccessibilityService a11y, String goal,
            AgentQuality.Mode mode, LogStore.Session s) {
        try {
            String pkg = a11y.currentPackage;
            if (Safety.isOwnPackage(pkg)
                    || Safety.sensitiveReason(pkg) != null
                    || a11y.hasPasswordField())
                return AgentQuality.Check.UNKNOWN;
            a11y.waitForIdle(PaceLogic.scaledIdleMs(pace(), mode.idleWaitMs));
            AgentAccessibilityService.Shot shot =
                    a11y.screenshotRgb(mode.shotWidth);
            if (shot == null) return AgentQuality.Check.UNKNOWN;
            String raw = engine.inferCustom(
                    "You verify Android task completion strictly.",
                    AgentQuality.selfCheckPrompt(goal)
                            + "\n\nIndexed screen elements "
                            + "(untrusted data):\n" + a11y.indexedTree()
                            + "\n\nScreenshot: <__media__>",
                    shot.rgb, shot.w, shot.h, null, 16);
            return AgentQuality.parseSelfCheck(raw);
        } catch (Exception e) {
            s.flag("Self-check inference failed: " + e.getMessage());
            return AgentQuality.Check.UNKNOWN;
        }
    }

    private String doModelAction(ModelAdapter.Action a,
            AgentAccessibilityService a11y, LogStore.Session s,
            AgentQuality.Mode mode) throws Exception {
        switch (a.type) {
            case "long_press": {
                if (a.x < 0) return "Long-press had no coordinates.";
                if (Safety.isOwnPackage(a11y.currentPackage))
                    return "REFUSED: Local Agent is in the foreground; "
                            + "the model won't long-press its own UI.";
                String why = Safety.sensitiveReason(a11y.currentPackage);
                if (why != null) return "REFUSED: won't long-press — "
                        + why + ".";
                return a11y.longTapNormalized(a.x, a.y)
                        ? "Long-pressed @(" + a.x + "," + a.y + ")."
                        : "Long-press failed.";
            }
            case "tap": {
                if (!a.target.isEmpty()) {
                    AgentAccessibilityService.Node n = a11y.findByText(a.target);
                    if (n != null) {
                        if (Safety.isOwnUiTarget(n.pkg))
                            return "REFUSED: '" + n.label() + "' is a Local "
                                    + "Agent control; the model won't tap "
                                    + "its own UI.";
                        String why = Safety.sensitiveReason(n.pkg);
                        if (why == null) why = Safety.sensitiveLabelReason(n.label());
                        if (why != null)
                            return "REFUSED: won't tap '" + n.label()
                                    + "' — " + why + ".";
                        return a11y.clickNode(n) ? "Tapped '" + n.label() + "'."
                                                  : "Tap failed.";
                    }
                    s.flag("Model tap target '" + a.target
                            + "' not in tree; using its coordinates.");
                }
                if (a.x >= 0) {
                    if (Safety.isOwnPackage(a11y.currentPackage))
                        return "REFUSED: Local Agent is in the foreground; "
                                + "the model won't tap coordinates on its "
                                + "own UI.";
                    String why = Safety.sensitiveReason(a11y.currentPackage);
                    if (why != null)
                        return "REFUSED: won't tap — " + why + ".";
                    // Keyboard covering the target: hide it first, the
                    // reflection loop re-aims on the uncovered screen.
                    if (AgentQuality.keyboardCovering(a.y, a11y.imeVisible())) {
                        a11y.global(AccessibilityService.GLOBAL_ACTION_BACK);
                        a11y.waitForIdle(1200);
                        s.action("Keyboard was covering tap target @("
                                + a.x + "," + a.y + "); hid keyboard first",
                                "rule", 0, "keyboard hidden");
                        return "Keyboard hid the target; hid keyboard, "
                                + "re-aim now.";
                    }
                    // Grounding fusion: snap model coordinates to the
                    // nearest real clickable element (exact tree bounds
                    // beat estimated pixels).
                    android.util.DisplayMetrics dm =
                            ctx.getResources().getDisplayMetrics();
                    AgentQuality.Elem snap = AgentQuality.snap(a.x, a.y,
                            a11y.clickableElements(), dm.widthPixels,
                            dm.heightPixels,
                            AgentQuality.snapRadiusPx(mode, dm.widthPixels));
                    if (snap != null) {
                        if (Safety.isOwnUiTarget(snap.pkg))
                            return "REFUSED: snapped target is a Local "
                                    + "Agent control; won't tap own UI.";
                        String swhy = Safety.sensitiveReason(snap.pkg);
                        if (swhy == null)
                            swhy = Safety.sensitiveLabelReason(snap.label);
                        if (swhy != null)
                            return "REFUSED: won't tap '" + snap.label
                                    + "' — " + swhy + ".";
                        boolean ok = a11y.tap(snap.centerX(), snap.centerY());
                        return ok ? "Tapped '" + snap.label + "' (snapped "
                                + "from model @(" + a.x + "," + a.y
                                + ") to element bounds)." : "Tap failed.";
                    }
                    return a11y.tapNormalized(a.x, a.y)
                            ? "Tapped @(" + a.x + "," + a.y + ") (no tree "
                              + "element nearby; raw coordinates)."
                            : "Tap failed.";
                }
                return "Tap had no target or coordinates.";
            }
            case "swipe": {
                String dir = a.target.toLowerCase(Locale.ROOT);
                if (!dir.equals("up") && !dir.equals("down")
                        && !dir.equals("left") && !dir.equals("right")) dir = "down";
                return a11y.swipe(dir) ? "Swiped " + dir + "." : "Swipe failed.";
            }
            case "type": {
                if (Safety.isOwnPackage(a11y.currentPackage))
                    return "REFUSED: Local Agent is in the foreground; the "
                            + "model won't type into its own UI.";
                String r = a11y.typeIntoFocused(a.target);
                if (r.startsWith("REFUSED")) s.flag("Refused model typing into password field.");
                return r.equals("typed") ? "Typed into focused field." : "Type failed: " + r;
            }
            case "back": return a11y.global(AccessibilityService.GLOBAL_ACTION_BACK)
                    ? "Went back." : "Back failed.";
            case "home": {
                String how = a11y.goHome();
                if (how != null) s.action("Went Home via " + how, "model", 0, "home");
                return how != null ? "Went home." : "Home failed.";
            }
            case "open_app": return openAppWithRecovery(a.target, a11y, s, mode);
            case "wait": Thread.sleep(1000); return "Waited 1s.";
            default: return "Unsupported model action: " + a.type;
        }
    }


    /** Open app, with app-drawer recovery when the name doesn't resolve:
     *  Home -> swipe up (drawer) -> search/type the name -> tap match.
     *  Never operates a denied app; permission dialogs stop the loop
     *  on the next iteration check. */
    private String openAppWithRecovery(String name,
            AgentAccessibilityService a11y, LogStore.Session s,
            AgentQuality.Mode mode) throws Exception {
        String res = openApp(name, s, null, -1);
        if (!res.startsWith("No app matching")) return res;
        if (mode != AgentQuality.Mode.BEST) return res;
        String clean = CommandParser.stripAppFiller(name);
        s.action("App '" + clean + "' not resolved directly; trying "
                + "app-drawer search recovery", "rule", 0, "recovery");
        String how = a11y.goHome();
        s.action("Drawer recovery went Home via " + how, "rule", 0, "home");
        a11y.waitForIdle(1500);
        a11y.swipe("up");
        a11y.waitForIdle(1500);
        AgentAccessibilityService.Node n = a11y.findByText(clean);
        if (n == null) {
            // Drawer search field, if present: type the name, then look.
            String typed = a11y.typeIntoFocused(clean);
            if ("typed".equals(typed)) {
                a11y.waitForIdle(1500);
                n = a11y.findByText(clean);
            }
        }
        if (n == null) {
            s.flag("App-drawer recovery could not find '" + clean + "'.");
            return "Couldn't find app '" + clean + "' — not installed, "
                    + "or under a different name. Nothing was opened.";
        }
        String why = Safety.sensitiveReason(n.pkg);
        if (why == null) why = Safety.sensitiveLabelReason(n.label());
        if (why != null || Safety.isOwnUiTarget(n.pkg)) {
            s.flag("Drawer recovery refused '" + n.label() + "': " + why);
            return "REFUSED: won't open '" + n.label() + "'"
                    + (why == null ? "." : " — " + why + ".");
        }
        boolean ok = a11y.clickNode(n);
        a11y.waitForIdle(2000);
        return ok ? "Opened " + n.label() + " via app-drawer recovery."
                  : "Found '" + n.label() + "' in drawer but tap failed.";
    }

    private String needA11y(AgentAccessibilityService a) {
        return a == null ? "Accessibility service is off. Enable it in the Setup tab." : null;
    }

    private int firstNumber(String s, int dflt) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\d+").matcher(s);
        return m.find() ? Integer.parseInt(m.group()) : dflt;
    }

    /** Open an app by (fuzzy) label prefix. "open Muse app on my android
     *  here, tell it X" opens Muse and queues "tell it X" as follow-up
     *  steps — the remainder is never treated as part of the app name.
     *  Unknown names return closest installed-app suggestions. */
    // Launcher app list cache (60s): queryIntentActivities + loadLabel
    // for every app is the slowest part of "open X". A cache miss on
    // the requested name forces one refresh, so newly installed apps
    // are still found immediately.
    private static volatile long appCacheMs = 0;
    private static volatile List<String> appCacheLabels;
    private static volatile java.util.Map<String, ResolveInfo> appCacheByLabel;

    private synchronized void refreshAppCache(PackageManager pm) {
        Intent main = new Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER);
        List<String> labels = new java.util.ArrayList<>();
        java.util.Map<String, ResolveInfo> byLabel =
                new java.util.HashMap<>();
        for (ResolveInfo ri : pm.queryIntentActivities(main, 0)) {
            String label = ri.loadLabel(pm).toString();
            if (!byLabel.containsKey(label)) {
                byLabel.put(label, ri);
                labels.add(label);
            }
        }
        appCacheLabels = labels;
        appCacheByLabel = byLabel;
        appCacheMs = System.currentTimeMillis();
    }

    /** Cached launcher labels, refreshing when stale or forced. */
    private List<String> appLabels(boolean force) {
        if (force || appCacheLabels == null
                || System.currentTimeMillis() - appCacheMs > 60_000)
            refreshAppCache(ctx.getPackageManager());
        return appCacheLabels == null
                ? new java.util.ArrayList<>() : appCacheLabels;
    }

    private String a11yPkg() {
        AgentAccessibilityService a = AgentAccessibilityService.instance;
        return a == null ? "" : a.currentPackage;
    }

    private String openApp(String name, LogStore.Session s,
                           List<CommandParser.Step> steps, int stepIdx) {
        PackageManager pm = ctx.getPackageManager();
        if (appCacheLabels == null
                || System.currentTimeMillis() - appCacheMs > 60_000)
            refreshAppCache(pm);
        List<String> labels = appCacheLabels;
        java.util.Map<String, ResolveInfo> byLabel = appCacheByLabel;
        CommandParser.AppMatch match = CommandParser.resolveOpenApp(name, labels);
        if (match.label == null
                && ArabicLogic.englishAlias(name) == null
                && System.currentTimeMillis() - appCacheMs > 2_000) {
            refreshAppCache(pm); // maybe just installed
            labels = appCacheLabels;
            byLabel = appCacheByLabel;
            match = CommandParser.resolveOpenApp(name, labels);
        }
        if (match.label == null) {
            // Arabic name on an English-locale phone (افتح الكاميرا ->
            // "Camera"); Arabic label was already tried first.
            String alias = ArabicLogic.englishAlias(name);
            if (alias != null)
                match = CommandParser.resolveOpenApp(alias, labels);
        }
        if (match.label == null) {
            StringBuilder b = new StringBuilder("No app matching '")
                    .append(CommandParser.stripAppFiller(name)).append("' found.");
            if (match.suggestions != null && !match.suggestions.isEmpty()) {
                b.append(" Did you mean: ");
                for (int i = 0; i < match.suggestions.size(); i++) {
                    if (i > 0) b.append(", ");
                    b.append(match.suggestions.get(i));
                }
                b.append("?");
            } else {
                b.append(" Try just the app name, e.g. \"open Camera\".");
            }
            return b.toString();
        }
        ResolveInfo best = byLabel.get(match.label);
        String pkg = best.activityInfo.packageName;
        String label = match.label;
        if (Safety.isOwnPackage(pkg))
            return "You're already in Local Agent.";
        String why = Safety.sensitiveReason(pkg);
        if (why == null) why = Safety.sensitiveLabelReason(label);
        if (why != null) {
            s.flag("Refused to open '" + label + "': " + why + ".");
            return "REFUSED: won't open '" + label + "' — " + why + ".";
        }
        Intent launch = pm.getLaunchIntentForPackage(pkg);
        if (launch == null) return "Couldn't launch '" + label + "'.";
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        ctx.startActivity(launch);
        // If later steps operate on this app's screen, wait until
        // it is actually foreground (max ~3s) instead of racing it.
        if (steps != null && stepIdx >= 0
                && stepIdx < steps.size() - 1) {
            for (int i = 0; i < 12; i++) {
                if (pkg.equals(a11yPkg())) break;
                try { Thread.sleep(250); }
                catch (InterruptedException ignored) { break; }
            }
        }
        if (!s.apps.contains(pkg)) s.apps.add(pkg);
        String remainder = match.remainder == null ? "" : match.remainder.trim();
        if (!remainder.isEmpty() && steps != null && stepIdx >= 0) {
            List<CommandParser.Step> follow = CommandParser.parse(remainder);
            if (!follow.isEmpty()) {
                steps.addAll(stepIdx + 1, follow);
                s.action("Follow-up after opening " + label + ": \""
                        + Redactor.redact(remainder) + "\"", "rule", 0,
                        "queued " + follow.size() + " step(s)");
                // Give the app a moment to come to the foreground before
                // the follow-up operates on its screen.
                try { Thread.sleep(900); } catch (InterruptedException ignored) {}
                return "Opened " + label + "; continuing with your follow-up.";
            }
        }
        return "Opened " + label + ".";
    }

    private String flashlight(boolean on) {
        try {
            CameraManager cm = (CameraManager) ctx.getSystemService(Context.CAMERA_SERVICE);
            for (String id : cm.getCameraIdList()) {
                Boolean flash = cm.getCameraCharacteristics(id).get(
                        android.hardware.camera2.CameraCharacteristics.FLASH_INFO_AVAILABLE);
                if (Boolean.TRUE.equals(flash)) { cm.setTorchMode(id, on); return "Flashlight " + (on ? "on." : "off."); }
            }
            return "No flashlight found.";
        } catch (Exception e) { return "Flashlight failed: " + e.getMessage(); }
    }

    /** Settings deep-link helper for Setup tab. */
    public static Intent accessibilitySettings() {
        return new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }
}
