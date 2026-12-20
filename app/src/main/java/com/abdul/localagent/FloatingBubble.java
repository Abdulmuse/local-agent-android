package com.abdul.localagent;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Floating access bubble + compact command sheet, shown over other apps
 *  via AccessibilityService TYPE_ACCESSIBILITY_OVERLAY windows. This needs
 *  NO SYSTEM_ALERT_WINDOW (or any new) permission: accessibility services
 *  may draw their own overlay windows. The bubble never reads/captures the
 *  screen itself; it only collects a typed/spoken command and hands it to
 *  AgentEngine with the same gates as the Agent tab (two-step confirmation
 *  for risky actions, Strict Mode model confirmations, deny-list).
 *  Auto-hidden over hard-denied apps and inside Local Agent itself.
 *  Long-press hides it until the app is launched again. Toggle: Setup tab
 *  ("bubble_enabled", default ON when accessibility is enabled). */
final class FloatingBubble {
    private final AgentAccessibilityService svc;
    private final WindowManager wm;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final SharedPreferences prefs;

    private TextView bubble;
    private WindowManager.LayoutParams bubbleParams;
    private LinearLayout sheet;
    private EditText sheetInput;
    private TextView sheetStatus;
    private LinearLayout confirmView;
    private LinearLayout resultView;
    private View annotationView;
    private final Runnable annotationTimeout = this::clearAnnotation;
    private boolean hiddenForSession = false;
    private boolean suppressedForScreenshot = false;
    private String underlyingPkg = "";
    private String pendingSource = "typed";
    private SpeechEngine speech;

    // Fixed dark palette: the overlay floats over arbitrary apps.
    private static final int BG = 0xF2161D33, SURFACE2 = 0xFF1E2742,
            BORDER = 0xFF2A3556, TEXT = 0xFFF2F5FF, MUTED = 0xFFA8B3CF,
            ACCENT = 0xFF2DD4BF, ACCENT2 = 0xFF8B7CFF, DANGER = 0xFFFF7A7A;

    FloatingBubble(AgentAccessibilityService svc) {
        this.svc = svc;
        this.wm = (WindowManager) svc.getSystemService(Context.WINDOW_SERVICE);
        this.prefs = svc.getSharedPreferences("settings", Context.MODE_PRIVATE);
        this.underlyingPkg = svc.currentPackage == null ? "" : svc.currentPackage;
    }

    private int dp(float v) {
        return Math.round(v * svc.getResources().getDisplayMetrics().density);
    }

    boolean enabled() { return prefs.getBoolean("bubble_enabled", true); }

    /** Re-evaluate visibility (toggle changed, service connected, app
     *  launched again after long-press hide). */
    void refresh() {
        main.post(() -> {
            if (!enabled() || hiddenForSession) { hideAll(); return; }
            onPackageChanged(svc.currentPackage, true);
        });
    }

    void resetHidden() {
        hiddenForSession = false;
        refresh();
    }

    /** Foreground app changed. Bubble is NEVER shown over a hard-denied
     *  app or inside Local Agent itself. Our own overlay windows report
     *  our package; while the sheet/confirm is open that must not be
     *  mistaken for "user entered Local Agent". */
    void onPackageChanged(String pkg, boolean force) {
        if (pkg == null) pkg = "";
        boolean sheetOpen = sheet != null || confirmView != null;
        if (Safety.isOwnPackage(pkg)) {
            clearAnnotation();
            if (!sheetOpen) hideBubble();
            return;
        }
        if (!pkg.isEmpty()) underlyingPkg = pkg;
        if (Safety.sensitiveReason(pkg) != null) {
            // Hard-denied app in foreground: bubble + sheet vanish.
            clearAnnotation();
            hideAll();
            return;
        }
        if (enabled() && !hiddenForSession && !sheetOpen) showBubble();
    }

    void destroy() {
        main.post(this::hideAll);
    }

    /** Hide every overlay while a model screenshot is taken so the bubble
     *  never appears in (or influences) the captured frame. */
    void setSuppressedForScreenshot(boolean suppressed) {
        suppressedForScreenshot = suppressed;
        int vis = suppressed ? View.INVISIBLE : View.VISIBLE;
        main.post(() -> {
            if (bubble != null) bubble.setVisibility(vis);
            if (sheet != null) sheet.setVisibility(vis);
            if (confirmView != null) confirmView.setVisibility(vis);
            if (resultView != null) resultView.setVisibility(vis);
            if (annotationView != null) annotationView.setVisibility(vis);
        });
    }

    // ---------------- bubble ----------------
    private GradientDrawable rounded(int fill, int stroke, float r) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.RECTANGLE);
        g.setCornerRadius(dp(r));
        g.setColor(fill);
        if (stroke != 0) g.setStroke(Math.max(1, dp(1)), stroke);
        return g;
    }

    private void showBubble() {
        if (bubble != null || wm == null) return;
        if (Safety.sensitiveReason(underlyingPkg) != null
                || Safety.isOwnPackage(underlyingPkg)) return;
        TextView b = new TextView(svc);
        b.setText("✦");
        b.setTextSize(26);
        b.setTextColor(Color.WHITE);
        b.setGravity(Gravity.CENTER);
        b.setContentDescription("Local Agent bubble. Tap for commands, "
                + "drag to move, long-press to hide until next app launch.");
        GradientDrawable g = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{ACCENT, ACCENT2});
        g.setShape(GradientDrawable.OVAL);
        b.setBackground(g);
        b.setElevation(dp(8));
        int size = dp(58);
        int screenW = svc.getResources().getDisplayMetrics().widthPixels;
        int screenH = svc.getResources().getDisplayMetrics().heightPixels;
        bubbleParams = new WindowManager.LayoutParams(size, size,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT);
        bubbleParams.gravity = Gravity.TOP | Gravity.START;
        bubbleParams.x = Math.max(0, prefs.getInt("bubble_x", screenW - size - dp(12)));
        bubbleParams.y = Math.max(0, prefs.getInt("bubble_y", screenH / 3));
        b.setOnTouchListener(new View.OnTouchListener() {
            float downX, downY; int startX, startY; long downAt;
            boolean moved, longPressed;
            final Runnable longPress = () -> {
                if (!moved) {
                    longPressed = true;
                    hiddenForSession = true;
                    hideAll();
                    Toast.makeText(svc, "Local Agent bubble hidden until "
                            + "you open the app again (toggle in Setup).",
                            Toast.LENGTH_LONG).show();
                }
            };
            @Override public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = e.getRawX(); downY = e.getRawY();
                        startX = bubbleParams.x; startY = bubbleParams.y;
                        downAt = System.currentTimeMillis();
                        moved = false; longPressed = false;
                        main.postDelayed(longPress, 600);
                        return true;
                    case MotionEvent.ACTION_MOVE: {
                        int dx = Math.round(e.getRawX() - downX);
                        int dy = Math.round(e.getRawY() - downY);
                        if (Math.abs(dx) > dp(10) || Math.abs(dy) > dp(10)) {
                            moved = true;
                            main.removeCallbacks(longPress);
                        }
                        if (moved && bubble != null) {
                            bubbleParams.x = Math.max(0, startX + dx);
                            bubbleParams.y = Math.max(0, startY + dy);
                            try { wm.updateViewLayout(bubble, bubbleParams); }
                            catch (Exception ignored) {}
                        }
                        return true;
                    }
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        main.removeCallbacks(longPress);
                        if (longPressed) return true;
                        if (moved) {
                            prefs.edit()
                                    .putInt("bubble_x", bubbleParams.x)
                                    .putInt("bubble_y", bubbleParams.y)
                                    .apply();
                        } else if (System.currentTimeMillis() - downAt < 600) {
                            openSheet();
                        }
                        return true;
                    default: return false;
                }
            }
        });
        try {
            wm.addView(b, bubbleParams);
            bubble = b;
            if (suppressedForScreenshot) b.setVisibility(View.INVISIBLE);
        } catch (Exception ignored) { bubble = null; }
    }

    private void hideBubble() {
        if (bubble != null) {
            try { wm.removeView(bubble); } catch (Exception ignored) {}
            bubble = null;
        }
    }

    private void hideAll() {
        clearAnnotation();
        hideBubble();
        closeSheet();
        closeConfirm();
        closeResult();
    }

    // ---------------- command sheet ----------------
    private TextView label(LinearLayout parent, String s, float size,
                           int color, boolean bold) {
        TextView t = new TextView(svc);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.create("sans-serif-medium",
                Typeface.BOLD));
        parent.addView(t, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        return t;
    }

    private Button sheetButton(LinearLayout parent, String text,
                               boolean primary, boolean danger,
                               View.OnClickListener l) {
        Button b = new Button(svc);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(14.5f);
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        b.setMinHeight(dp(52));
        b.setTextColor(danger ? DANGER : primary ? 0xFF06231E : TEXT);
        b.setBackground(primary
                ? rounded(ACCENT, 0, 14)
                : rounded(Color.TRANSPARENT, danger ? DANGER : BORDER, 14));
        b.setOnClickListener(l);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        p.topMargin = dp(10);
        p.rightMargin = dp(8);
        parent.addView(b, p);
        return b;
    }

    private LinearLayout overlayCard(int gravity, int yDp) {
        LinearLayout box = new LinearLayout(svc);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(rounded(BG, BORDER, 22));
        box.setPadding(dp(18), dp(16), dp(18), dp(16));
        box.setElevation(dp(12));
        return box;
    }

    private WindowManager.LayoutParams sheetParams(int gravity, int yDp) {
        int screenW = svc.getResources().getDisplayMetrics().widthPixels;
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(
                Math.min(screenW - dp(24), dp(440)),
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT);
        p.gravity = gravity | Gravity.CENTER_HORIZONTAL;
        p.y = dp(yDp);
        p.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                | WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE;
        return p;
    }

    private void openSheet() {
        if (sheet != null) return;
        if (Safety.sensitiveReason(underlyingPkg) != null) return;
        hideBubble();
        closeResult();
        LinearLayout box = overlayCard(Gravity.BOTTOM, 24);
        label(box, "Local Agent — offline command", 16, TEXT, true);
        label(box, "Runs on this phone over the current app. Risky actions "
                + "still need your two confirmations.", 12.5f, MUTED, false);
        EditText input = new EditText(svc);
        input.setHint("e.g. scroll down · tap Wi-Fi · flashlight on");
        input.setTextSize(16);
        input.setTextColor(TEXT);
        input.setHintTextColor(MUTED);
        input.setBackground(rounded(SURFACE2, BORDER, 14));
        input.setPadding(dp(14), dp(12), dp(14), dp(12));
        input.setMinHeight(dp(56));
        input.setContentDescription("Command input");
        LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        ip.topMargin = dp(12);
        box.addView(input, ip);
        sheetInput = input;
        sheetStatus = label(box, "", 13, MUTED, false);
        sheetStatus.setPadding(0, dp(8), 0, 0);

        LinearLayout row1 = new LinearLayout(svc);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        box.addView(row1);
        sheetButton(row1, "Run", true, false,
                v -> runFromSheet(input.getText().toString()));
        sheetButton(row1, "🎤 Talk", false, false, v -> voiceFromSheet());
        sheetButton(row1, "Stop", false, true, v -> {
            AgentEngine.cancelCurrent();
            setSheetStatus("Stopped. Ready — give me a command.");
        });
        LinearLayout row2 = new LinearLayout(svc);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        box.addView(row2);
        sheetButton(row2, "Open app", false, false, v -> {
            closeSheet();
            Intent i = new Intent(svc, MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    .putExtra("open_tab", "Agent");
            svc.startActivity(i);
        });
        if (speech == null) speech = SpeechEngine.shared(svc);
        if (!speech.isReady())
            sheetButton(row2, "Install voice", false, false, v -> {
                closeSheet();
                Intent i = new Intent(svc, MainActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        .putExtra("open_tab", "Models")
                        .putExtra("install_voice", true);
                svc.startActivity(i);
            });
        sheetButton(row2, "Close", false, false, v -> {
            closeSheet();
            showBubble();
        });
        try {
            wm.addView(box, sheetParams(Gravity.BOTTOM, 24));
            sheet = box;
            if (suppressedForScreenshot) box.setVisibility(View.INVISIBLE);
            input.requestFocus();
            main.postDelayed(() -> {
                try {
                    InputMethodManager imm = (InputMethodManager)
                            svc.getSystemService(Context.INPUT_METHOD_SERVICE);
                    if (imm != null) imm.showSoftInput(input,
                            InputMethodManager.SHOW_IMPLICIT);
                } catch (Exception ignored) {}
            }, 150);
        } catch (Exception e) {
            sheet = null;
            showBubble();
        }
    }

    private void closeSheet() {
        if (sheet != null) {
            try { wm.removeView(sheet); } catch (Exception ignored) {}
            sheet = null; sheetInput = null; sheetStatus = null;
        }
    }

    private void setSheetStatus(String s) {
        main.post(() -> { if (sheetStatus != null) sheetStatus.setText(s); });
    }

    private void saveVoiceError(String msg) {
        prefs.edit().putString("voice_last_error", msg)
                .putLong("voice_last_error_ms", System.currentTimeMillis())
                .apply();
    }

    private void voiceFromSheet() {
        if (svc.checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            setSheetStatus("Microphone permission not granted yet. Opening "
                    + "Setup — grant it there, then use Talk again.");
            saveVoiceError("Microphone permission not granted (bubble).");
            closeSheet();
            Intent i = new Intent(svc, MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    .putExtra("open_tab", "Setup");
            svc.startActivity(i);
            return;
        }
        if (speech == null) speech = SpeechEngine.shared(svc);
        if (speech.isRecording()) { speech.stopRecording(); return; }
        if (speech.isReady()) {
            setSheetStatus("Listening… speak now, tap Talk again to stop.");
            speech.listen(new SpeechEngine.Callback() {
                public void onLevel(double rms, long elapsedMs) {
                    setSheetStatus("Listening… "
                            + SpeechLogic.levelBars(rms) + " "
                            + (elapsedMs / 1000) + "s"
                            + (rms < 0.005
                                ? " (very quiet — speak closer)"
                                : " — tap Talk to stop"));
                }
                public void onText(String text, String source) {
                    main.post(() -> {
                        if (sheetInput != null) sheetInput.setText(text);
                        pendingSource = source;
                        runFromSheet(text);
                    });
                }
                public void onError(String msg) {
                    saveVoiceError(msg);
                    if (Stt.diagnostics(svc).onDeviceAvailable) {
                        setSheetStatus("In-app ASR: " + msg
                                + " Trying Android recognizer — speak again…");
                        new Stt.AndroidOnDevice(svc).listen(
                                new Stt.Callback() {
                            public void onText(String text) {
                                main.post(() -> {
                                    if (sheetInput != null)
                                        sheetInput.setText(text);
                                    pendingSource =
                                        "voice:android-ondevice-fallback";
                                    runFromSheet(text);
                                });
                            }
                            public void onError(String m2) {
                                saveVoiceError("ASR: " + msg
                                        + " | fallback: " + m2);
                                setSheetStatus("Voice error: ASR — " + msg
                                        + " | Android fallback — " + m2);
                            }
                        });
                    } else {
                        setSheetStatus(msg);
                    }
                }
                public void onStatus(String msg) { setSheetStatus(msg); }
            });
        } else {
            Stt.Diagnostics d = Stt.diagnostics(svc);
            if (!d.onDeviceAvailable) {
                String msg = "Voice can't work yet: " + d.describe() + " "
                        + SpeechLogic.ASR_INSTALL_HELP;
                saveVoiceError(msg);
                setSheetStatus(msg);
                return;
            }
            setSheetStatus("Offline voice not installed — using Android "
                    + "on-device recognizer. Listening…");
            new Stt.AndroidOnDevice(svc).listen(new Stt.Callback() {
                public void onText(String text) {
                    main.post(() -> {
                        if (sheetInput != null) sheetInput.setText(text);
                        pendingSource = "voice:android-ondevice";
                        runFromSheet(text);
                    });
                }
                public void onError(String msg) {
                    saveVoiceError(msg);
                    setSheetStatus(msg);
                }
            });
        }
    }

    private void runFromSheet(String command) {
        if (command == null || command.trim().isEmpty()) {
            setSheetStatus("Type or say a command first.");
            return;
        }
        String pkg = underlyingPkg;
        int req = ConfirmGate.requiredForCommand(command, pkg,
                prefs.getBoolean("strict_mode", false));
        if (req < 0) {
            String why = Safety.sensitiveReason(pkg);
            setSheetStatus("Blocked: " + (why == null
                    ? "this would operate a hard-denied app"
                    : why) + ". Nothing executed.");
            return;
        }
        if (req == 0) { execFromSheet(command, 0); return; }
        String summary = "Exact action: \"" + Redactor.redact(command) + "\""
                + "\nTarget app: " + (pkg.isEmpty() ? "(current screen)" : pkg)
                + "\nSource: " + pendingSource + " (bubble)"
                + "\nConsequence: " + ConfirmGate.consequence(command);
        showConfirm(summary, req, given -> {
            if (ConfirmGate.canExecute(req, given))
                execFromSheet(command, given);
            else setSheetStatus("Cancelled — nothing was executed.");
        });
    }

    private void execFromSheet(String command, int confirmations) {
        String src = pendingSource;
        pendingSource = "typed";
        closeSheet();
        showBubble();
        AgentEngine.cancelCurrent(); // replace any wedged task now
        AgentEngine engine = new AgentEngine(svc);
        engine.setConfirmer(this::confirmBlocking);
        // Let the sheet window leave so the underlying app is the active
        // window again before screen-operating steps run.
        main.postDelayed(() -> engine.run(command, confirmations, src,
                r -> main.post(() -> showResult(r))), 600);
    }

    // ---------------- confirmation overlay ----------------
    interface ConfirmCallback { void done(int given); }

    /** Blocking confirmer for model actions (agent thread -> overlay). */
    private int confirmBlocking(String summary, int required) {
        CountDownLatch latch = new CountDownLatch(1);
        int[] given = {0};
        main.post(() -> showConfirm(summary, required, g -> {
            given[0] = g;
            latch.countDown();
        }));
        try {
            if (!latch.await(70, TimeUnit.SECONDS)) return 0;
        } catch (InterruptedException e) { return 0; }
        return given[0];
    }

    private void showConfirm(String summary, int required,
                             ConfirmCallback cb) {
        if (required <= 1) {
            confirmStep("Confirm action", summary, "Confirm once",
                    false, 0, cb, 1, 0);
            return;
        }
        confirmStep("Risky action — step 1 of 2",
                summary + "\n\nThis needs a SECOND confirmation. "
                        + "Nothing executes yet.",
                "I understand — continue", false, 0,
                given -> {
                    if (given == 0) { cb.done(0); return; }
                    confirmStep("Final confirmation — step 2 of 2",
                            summary + "\n\nTap CONFIRM to execute exactly "
                                    + "this, once. Cancel = nothing happens.",
                            "CONFIRM — execute", true, 2, cb, 2, 1);
                }, 1, 0);
    }

    private void confirmStep(String title, String summary,
                             String positiveLabel, boolean danger,
                             int delaySec, ConfirmCallback cb,
                             int givenOnPositive, int givenOnCancel) {
        closeConfirm();
        hideBubble(); // confirm must be the only tappable overlay
        LinearLayout box = overlayCard(Gravity.CENTER, 0);
        label(box, "⚠ " + title, 17, TEXT, true);
        TextView msg = label(box, summary, 14, MUTED, false);
        msg.setPadding(0, dp(12), 0, 0);
        msg.setTextIsSelectable(true);
        boolean[] answered = {false};
        LinearLayout row = new LinearLayout(svc);
        row.setOrientation(LinearLayout.VERTICAL);
        box.addView(row);
        Button pos = sheetButton(row, positiveLabel, !danger, danger, v -> {
            if (answered[0]) return;
            answered[0] = true;
            closeConfirm();
            if (sheet == null) showBubble();
            cb.done(givenOnPositive);
        });
        sheetButton(row, "Cancel — do nothing", false, false, v -> {
            if (answered[0]) return;
            answered[0] = true;
            closeConfirm();
            if (sheet == null) showBubble();
            cb.done(givenOnCancel);
        });
        try {
            wm.addView(box, sheetParams(Gravity.CENTER, 0));
            confirmView = box;
        } catch (Exception e) {
            cb.done(0);
            return;
        }
        if (delaySec > 0) {
            pos.setEnabled(false);
            pos.setAlpha(0.45f);
            for (int i = delaySec; i >= 1; i--) {
                final int left = i;
                main.postDelayed(() -> {
                    if (!answered[0] && confirmView != null)
                        pos.setText(positiveLabel + " (" + left + "s)");
                }, (delaySec - i) * 1000L);
            }
            main.postDelayed(() -> {
                if (!answered[0] && confirmView != null) {
                    pos.setEnabled(true);
                    pos.setAlpha(1f);
                    pos.setText(positiveLabel);
                }
            }, delaySec * 1000L);
        }
        // 30s timeout = cancel, same as in-app dialogs.
        main.postDelayed(() -> {
            if (!answered[0] && confirmView == box) {
                answered[0] = true;
                closeConfirm();
                cb.done(givenOnCancel);
            }
        }, 30_000);
    }

    private void closeConfirm() {
        if (confirmView != null) {
            try { wm.removeView(confirmView); } catch (Exception ignored) {}
            confirmView = null;
        }
    }

    // ---------------- result pill ----------------
    private void showResult(String result) {
        // Never overlay a result card on a hard-denied app; the session is
        // still recorded in the Logs tab.
        if (Safety.sensitiveReason(svc.currentPackage) != null) return;
        closeResult();
        LinearLayout box = overlayCard(Gravity.BOTTOM, 96);
        label(box, "✦ Local Agent result", 13, ACCENT, true);
        TextView t = label(box, result, 14.5f, TEXT, false);
        t.setPadding(0, dp(6), 0, 0);
        t.setMaxLines(6);
        t.setTextIsSelectable(true);
        LinearLayout row = new LinearLayout(svc);
        row.setOrientation(LinearLayout.HORIZONTAL);
        box.addView(row);
        sheetButton(row, "Dismiss", false, false, v -> {
            closeResult();
            showBubble();
        });
        try {
            wm.addView(box, sheetParams(Gravity.BOTTOM, 96));
            resultView = box;
            main.postDelayed(() -> {
                if (resultView == box) {
                    closeResult();
                    showBubble();
                }
            }, 10_000);
        } catch (Exception ignored) { resultView = null; }
    }

    // ---------------- teach-mode annotation ring ----------------
    /** Circle an element without tapping it. Full-screen transparent
     *  overlay, NOT_TOUCHABLE + NOT_FOCUSABLE so the user's own taps
     *  pass straight through. Auto-hides after AnnotationLogic
     *  .DURATION_MS, on app change, and never over hard-denied apps
     *  or Local Agent itself. Toggle: Setup "annotate_enabled". */
    boolean showAnnotation(final android.graphics.Rect bounds,
                           final String label) {
        if (!prefs.getBoolean("annotate_enabled", true)) return false;
        if (Safety.sensitiveReason(svc.currentPackage) != null
                || Safety.isOwnPackage(svc.currentPackage)) return false;
        final boolean[] added = {false};
        final java.util.concurrent.CountDownLatch latch =
                new java.util.concurrent.CountDownLatch(1);
        main.post(() -> {
            try {
                clearAnnotation();
                android.util.DisplayMetrics dm =
                        svc.getResources().getDisplayMetrics();
                int[] r = AnnotationLogic.paddedClamped(bounds.left,
                        bounds.top, bounds.right, bounds.bottom,
                        dm.widthPixels, dm.heightPixels, dp(10), dp(64));
                if (r == null) return;
                final android.graphics.Rect ring =
                        new android.graphics.Rect(r[0], r[1], r[2], r[3]);
                final String text = AnnotationLogic.safeLabel(label);
                View v = new View(svc) {
                    @Override protected void onDraw(
                            android.graphics.Canvas c) {
                        super.onDraw(c);
                        android.graphics.Paint p =
                                new android.graphics.Paint(
                                        android.graphics.Paint
                                                .ANTI_ALIAS_FLAG);
                        p.setStyle(android.graphics.Paint.Style.STROKE);
                        p.setStrokeWidth(dp(4));
                        p.setColor(ACCENT);
                        float rad = Math.min(dp(28),
                                Math.min(ring.width(), ring.height()) / 2f);
                        c.drawRoundRect(new android.graphics.RectF(ring),
                                rad, rad, p);
                        p.setStrokeWidth(dp(2));
                        p.setColor(ACCENT2);
                        android.graphics.RectF outer =
                                new android.graphics.RectF(ring);
                        outer.inset(-dp(6), -dp(6));
                        c.drawRoundRect(outer, rad + dp(6), rad + dp(6), p);
                        if (!text.isEmpty()) {
                            android.graphics.Paint tp =
                                    new android.graphics.Paint(
                                            android.graphics.Paint
                                                    .ANTI_ALIAS_FLAG);
                            tp.setTextSize(dp(15));
                            tp.setTypeface(Typeface.create(
                                    "sans-serif-medium", Typeface.BOLD));
                            float tw = tp.measureText(text);
                            float chipW = tw + dp(24), chipH = dp(34);
                            float cx = Math.max(dp(8), Math.min(
                                    ring.centerX() - chipW / 2f,
                                    getWidth() - chipW - dp(8)));
                            float cy = ring.top - chipH - dp(14);
                            if (cy < dp(8)) cy = ring.bottom + dp(14);
                            cy = Math.min(cy, getHeight() - chipH - dp(8));
                            android.graphics.Paint bg =
                                    new android.graphics.Paint(
                                            android.graphics.Paint
                                                    .ANTI_ALIAS_FLAG);
                            bg.setColor(BG);
                            c.drawRoundRect(new android.graphics.RectF(
                                    cx, cy, cx + chipW, cy + chipH),
                                    dp(17), dp(17), bg);
                            tp.setColor(TEXT);
                            c.drawText(text, cx + dp(12),
                                    cy + chipH / 2f + dp(5), tp);
                        }
                    }
                };
                v.setContentDescription("Highlighting " + text);
                WindowManager.LayoutParams lp =
                        new WindowManager.LayoutParams(
                                WindowManager.LayoutParams.MATCH_PARENT,
                                WindowManager.LayoutParams.MATCH_PARENT,
                                WindowManager.LayoutParams
                                        .TYPE_ACCESSIBILITY_OVERLAY,
                                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                                        | WindowManager.LayoutParams
                                                .FLAG_NOT_TOUCHABLE
                                        | WindowManager.LayoutParams
                                                .FLAG_LAYOUT_IN_SCREEN,
                                PixelFormat.TRANSLUCENT);
                wm.addView(v, lp);
                annotationView = v;
                if (suppressedForScreenshot)
                    v.setVisibility(View.INVISIBLE);
                main.postDelayed(annotationTimeout,
                        AnnotationLogic.DURATION_MS);
                added[0] = true;
            } catch (Exception ignored) {
                annotationView = null;
            } finally { latch.countDown(); }
        });
        try { latch.await(2, TimeUnit.SECONDS); }
        catch (InterruptedException ignored) {}
        return added[0];
    }

    void clearAnnotation() {
        main.removeCallbacks(annotationTimeout);
        if (annotationView != null) {
            final View v = annotationView;
            annotationView = null;
            if (android.os.Looper.myLooper()
                    == android.os.Looper.getMainLooper()) {
                try { wm.removeView(v); } catch (Exception ignored) {}
            } else {
                main.post(() -> {
                    try { wm.removeView(v); } catch (Exception ignored) {}
                });
            }
        }
    }

    private void closeResult() {
        if (resultView != null) {
            try { wm.removeView(resultView); } catch (Exception ignored) {}
            resultView = null;
        }
    }
}
