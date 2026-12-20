package com.abdul.localagent;

/** Two-step confirmation policy (pure logic, unit-tested).
 *  Risky action => TWO explicit confirmations required; one is never enough.
 *  Strict Mode (default OFF per the maintainer 2026-12-20 - confirm only risky
 *  actions; when ON): every model action needs confirmation except
 *  scroll/swipe, back, wait, read/done/ask. Timeout/cancel = 0 confirmations
 *  = blocked, logged. No confirmation = no execution, ever. */
public final class ConfirmGate {
    private ConfirmGate() {}

    public static int requiredConfirmations(String actionText, String targetPkg,
                                            boolean modelInitiated, String modelActionType,
                                            boolean strictMode) {
        Safety.Verdict v = Safety.verdictFor(actionText, targetPkg);
        if (v == Safety.Verdict.DENY) return -1; // never executable
        if (v == Safety.Verdict.CONFIRM) return 2; // risky: second confirmation
        if (modelInitiated && strictMode && !isBenignModelAction(modelActionType))
            return 1;
        if (modelInitiated && isOutwardModelAction(modelActionType, actionText))
            return 2;
        return 0;
    }

    /** Confirmations required for a whole typed/voice command, evaluated
     *  per parsed step. Foreground-independent steps (flashlight, volume,
     *  battery, time, timer/alarm, open-app, back/home, dial-prep) are NOT
     *  denied because of the foreground app — the user normally types while
     *  Local Agent itself is in the foreground, and device actions must run
     *  from anywhere. Only screen-operating steps inherit a hard-denied
     *  foreground app. Returns -1 if any step is hard-denied. */
    public static int requiredForCommand(String command, String foregroundPkg,
                                         boolean strictMode) {
        int req = 0;
        for (CommandParser.Step step : CommandParser.parse(command)) {
            String effPkg = step.isForegroundIndependent() ? null : foregroundPkg;
            int r = requiredForStep(step, effPkg, strictMode);
            if (r < 0) return -1;
            req = Math.max(req, r);
        }
        return req;
    }

    /** Per-step gate. Tool/note payloads are DATA, not actions: words
     *  inside a note ("note that delete the old files") or a word-count
     *  must not trigger (or be needed to trigger) confirmation. Only
     *  deleting a note/reminder is risky (two-step). Everything else
     *  goes through the normal wording policy. */
    public static int requiredForStep(CommandParser.Step step,
                                      String effPkg, boolean strictMode) {
        if (step.kind == CommandParser.Kind.NOTE) {
            NotesLogic.Intent in = NotesLogic.parse(step.arg);
            return (in != null && in.isDelete()) ? 2 : 0;
        }
        if (step.kind == CommandParser.Kind.TOOL) return 0;
        // Self-diagnosis only reads status; it changes nothing.
        if (step.kind == CommandParser.Kind.HEALTH) return 0;
        // App search only reads the launcher list and never opens
        // what it finds (the follow-up "open X" is gated normally,
        // hard-deny included), so even a banking-app query needs no
        // confirmation.
        if (step.kind == CommandParser.Kind.APP_SEARCH) return 0;
        // Fast paths: intents, settings panels, media keys, in-app
        // search typing, WhatsApp chat OPEN (never send). The risky
        // act itself (send/pay/delete/toggle) is not performed here.
        if (step.kind == CommandParser.Kind.FAST) return 0;
        // Standing preferences: add/list need no confirmation (the
        // text is data, validated by CustomLogic — safety-weakening
        // preferences are refused outright, never confirmable);
        // deleting one or clearing all is two-step.
        if (step.kind == CommandParser.Kind.PREFERENCE) {
            CustomLogic.Intent in = CustomLogic.parse(step.arg);
            return (in != null && in.isDelete()) ? 2 : 0;
        }
        // Tool packs are data only; only deleting one is risky.
        if (step.kind == CommandParser.Kind.TOOLPACK) {
            ToolPackLogic.Intent in = ToolPackLogic.parseCommand(step.arg);
            return (in != null && in.isDelete()) ? 2 : 0;
        }
        // Annotation only draws a ring — it never taps. Asking where
        // "Delete"/"Send" is must not need confirmation; sensitive
        // targets are hard-refused in AgentEngine instead.
        if (step.kind == CommandParser.Kind.ANNOTATE) return 0;
        // Vision Q&A reads/answers and may SEEK (scroll, allow-listed
        // expander/search/subject taps, type the search subject into a
        // search field — SeekLogic). Risky-looking controls are refused
        // in code mid-seek, never tapped; questions bundled with risky
        // actions are not captured as Q&A (VisionQaLogic), and secret
        // questions are hard-refused before any screenshot, so no
        // confirmation here.
        if (step.kind == CommandParser.Kind.VISION_QA) return 0;
        // Routines: only deleting one is risky. Create/list/show/run
        // need no confirmation because RoutineLogic rejects risky,
        // model, typing, dial, note and nested-routine steps at save
        // time and AgentEngine re-validates before every run; each
        // expanded step still passes this gate individually.
        if (step.kind == CommandParser.Kind.ROUTINE) {
            RoutineLogic.Intent in = RoutineLogic.parse(step.arg);
            return (in != null && in.isDelete()) ? 2 : 0;
        }
        return requiredConfirmations(step.raw, effPkg, false, null, strictMode);
    }

    static boolean isBenignModelAction(String t) {
        return t == null || t.equals("swipe") || t.equals("scroll")
            || t.equals("back") || t.equals("wait") || t.equals("done")
            || t.equals("ask") || t.equals("read");
    }

    /** Irreversible/outward-facing model actions always need two-step,
     *  even if the wording slipped past the risky-word list. */
    static boolean isOutwardModelAction(String t, String text) {
        if (t == null) return false;
        if (t.equals("type")) return true; // typing can submit/send in some apps
        return false;
    }

    public static boolean canExecute(int required, int confirmationsGiven) {
        return required >= 0 && confirmationsGiven >= required;
    }

    public static String consequence(String actionText) {
        String c = Safety.riskyCategory(actionText);
        switch (c) {
            case "money": return "Money may leave your account. This cannot be undone by the agent.";
            case "delete": return "Data/app may be permanently deleted or uninstalled.";
            case "send": return "A message/post will be sent to other people in your name.";
            case "call": return "A phone call may be placed.";
            case "share": return "Your data may leave this device / be shared or uploaded.";
            case "install": return "Software may be installed or downloaded onto your phone.";
            case "account": return "Account, password, permission or system settings may change.";
            case "link": return "An external link/app may open (it may use the internet itself).";
            default: return "This action is outward-facing or hard to reverse.";
        }
    }
}
