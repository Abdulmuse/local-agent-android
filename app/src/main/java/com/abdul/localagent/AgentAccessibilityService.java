package com.abdul.localagent;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.graphics.Bitmap;
import android.graphics.Path;
import android.graphics.Rect;
import android.hardware.HardwareBuffer;
import android.view.Display;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.ArrayList;
import java.util.List;

/** Screen-structure reader + gesture performer. Screenshots only for the local vision model, deny-list gated,
 *  in-memory only; agent itself never uses the network (internet is only for user-tapped model downloads).
 *  Password fields are never read or typed into. */
public class AgentAccessibilityService extends AccessibilityService {
    public static volatile AgentAccessibilityService instance;
    public volatile String currentPackage = "";
    private FloatingBubble bubble;

    // ---- user-takeover detection (PaceLogic policy) ------------------
    // While a task runs, a user click/long-press/typing/repeated scroll
    // in another app (outside the echo window of our own actions) sets
    // takeoverEvent; AgentEngine checks it between steps and yields.
    // Only event type + package + timestamp are examined — event text
    // is never read, stored or logged.
    private static volatile boolean taskActive;
    private static volatile boolean takeoverEnabled;
    private static volatile long taskStartMs;
    private static volatile long lastAgentActionMs;
    private static volatile PaceLogic.Event takeoverEvent;
    private static final java.util.ArrayDeque<Long> userScrolls =
            new java.util.ArrayDeque<>();

    public static void beginTask(boolean takeoverOn) {
        takeoverEnabled = takeoverOn;
        takeoverEvent = null;
        lastAgentActionMs = 0;
        synchronized (userScrolls) { userScrolls.clear(); }
        taskStartMs = System.currentTimeMillis();
        taskActive = true;
    }
    public static void endTask() { taskActive = false; }
    /** Call around every agent-caused tap/type/scroll/navigation so
     *  its accessibility-event echo is not mistaken for the user. */
    public static void noteAgentAction() {
        lastAgentActionMs = System.currentTimeMillis();
    }
    public static PaceLogic.Event takeoverEvent() { return takeoverEvent; }

    public PaceLogic.Mode pace() {
        return PaceLogic.modeFromPref(getSharedPreferences("settings",
                MODE_PRIVATE).getString(PaceLogic.PREF_PACE, null));
    }

    /** Setup toggle / app-launch hooks for the floating bubble. */
    public static void refreshBubble() {
        AgentAccessibilityService a = instance;
        if (a != null && a.bubble != null) a.bubble.refresh();
    }
    public static void resetBubbleHidden() {
        AgentAccessibilityService a = instance;
        if (a != null && a.bubble != null) a.bubble.resetHidden();
    }

    @Override protected void onServiceConnected() {
        instance = this;
        getSharedPreferences("settings", MODE_PRIVATE).edit()
                .putLong("a11y_last_connect_ms", System.currentTimeMillis())
                .apply();
        logEvent("Accessibility service connected",
                "Agent can read screen structure and tap/type, fully offline.");
        // Floating bubble (accessibility overlay, no extra permission).
        bubble = new FloatingBubble(this);
        bubble.refresh();
    }
    @Override public boolean onUnbind(android.content.Intent i) {
        if (bubble != null) { bubble.destroy(); bubble = null; }
        if (instance == this) instance = null;
        logDisconnect("unbound by system (HyperOS background kill, "
                + "accessibility toggled off, or Panic Stop)");
        return super.onUnbind(i);
    }
    @Override public void onDestroy() {
        if (bubble != null) { bubble.destroy(); bubble = null; }
        if (instance == this) instance = null;
        logDisconnect("service destroyed");
        super.onDestroy();
    }

    /** Disconnects are recorded in the encrypted Logs tab + a timestamp the
     *  Setup tab shows, so "accessibility keeps turning off" is diagnosable
     *  instead of silent. No screen content is logged here. */
    private void logDisconnect(String why) {
        getSharedPreferences("settings", MODE_PRIVATE).edit()
                .putLong("a11y_last_disconnect_ms", System.currentTimeMillis())
                .apply();
        logEvent("⚠ Accessibility service disconnected",
                "Reason: " + why + ". Re-enable in Setup; on HyperOS also "
                        + "set Battery = No restrictions, Autostart ON, "
                        + "lock the app in Recents, and turn off "
                        + "“Pause app activity if unused”.");
    }
    private void logEvent(String command, String outcome) {
        try {
            LogStore.Session s = new LogStore.Session();
            s.command = command;
            s.outcome = outcome;
            s.action(command, "system", 0, outcome);
            LogStore store = new LogStore(this);
            store.append(s);
            store.purgeExpired();
        } catch (Exception ignored) { /* logging must never crash */ }
    }
    @Override public void onAccessibilityEvent(AccessibilityEvent e) {
        int type = e.getEventType();
        if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                && e.getPackageName() != null) {
            currentPackage = e.getPackageName().toString();
            if (bubble != null) bubble.onPackageChanged(currentPackage, false);
            return;
        }
        if (!taskActive || !takeoverEnabled || takeoverEvent != null)
            return;
        PaceLogic.Event ev;
        switch (type) {
            case AccessibilityEvent.TYPE_VIEW_CLICKED:
                ev = PaceLogic.Event.CLICK; break;
            case AccessibilityEvent.TYPE_VIEW_LONG_CLICKED:
                ev = PaceLogic.Event.LONG_CLICK; break;
            case AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED:
                ev = PaceLogic.Event.TEXT; break;
            case AccessibilityEvent.TYPE_VIEW_SCROLLED:
                ev = PaceLogic.Event.SCROLL; break;
            default: return;
        }
        String pkg = e.getPackageName() == null ? ""
                : e.getPackageName().toString();
        long now = System.currentTimeMillis();
        long sinceAction = lastAgentActionMs == 0 ? Long.MAX_VALUE
                : now - lastAgentActionMs;
        int recentScrolls = 0;
        if (ev == PaceLogic.Event.SCROLL) {
            synchronized (userScrolls) {
                while (!userScrolls.isEmpty()
                        && now - userScrolls.peekFirst()
                                > PaceLogic.SCROLL_WINDOW_MS)
                    userScrolls.pollFirst();
                recentScrolls = userScrolls.size();
            }
        }
        if (PaceLogic.isTakeover(ev, pkg, true, true, sinceAction,
                now - taskStartMs, recentScrolls)) {
            takeoverEvent = ev;
        } else if (ev == PaceLogic.Event.SCROLL
                && sinceAction > PaceLogic.SCROLL_SUPPRESS_MS
                && !pkg.isEmpty() && !Safety.isOwnPackage(pkg)) {
            synchronized (userScrolls) { userScrolls.addLast(now); }
        }
    }
    @Override public void onInterrupt() {}

    public static final class Node {
        public String text = "", desc = "", cls = "", pkg = "";
        public Rect bounds = new Rect();
        public boolean clickable, editable, password;
        public AccessibilityNodeInfo info;
        public String label() { return !text.isEmpty() ? text : desc; }
    }

    public List<Node> flatten() {
        List<Node> out = new ArrayList<>();
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root != null) walk(root, out, 0);
        return out;
    }

    private void walk(AccessibilityNodeInfo n, List<Node> out, int depth) {
        if (n == null || depth > 40 || out.size() > 600) return;
        Node node = new Node();
        node.info = n;
        node.password = n.isPassword();
        node.text = node.password ? "" :
                (n.getText() == null ? "" : n.getText().toString());
        node.desc = n.getContentDescription() == null ? ""
                : n.getContentDescription().toString();
        node.cls = n.getClassName() == null ? "" : n.getClassName().toString();
        node.pkg = n.getPackageName() == null ? "" : n.getPackageName().toString();
        n.getBoundsInScreen(node.bounds);
        node.clickable = n.isClickable();
        node.editable = n.isEditable();
        if (n.isVisibleToUser()) out.add(node);
        for (int i = 0; i < n.getChildCount(); i++) walk(n.getChild(i), out, depth + 1);
    }

    /** Pruned, redacted text summary for READ_SCREEN / future model prompt. */
    public String screenSummary() {
        StringBuilder b = new StringBuilder();
        for (Node n : flatten()) {
            String l = n.label().trim();
            if (!l.isEmpty() && !n.password) b.append(l).append("\n");
            if (b.length() > 4000) break;
        }
        return Redactor.redact(b.toString().trim());
    }

    public String screenHash() {
        return Integer.toHexString(screenSummary().hashCode()) + ":" + currentPackage;
    }

    /** Find best node matching text (exact > starts-with > contains),
     *  preferring clickable. Returns null if ambiguous-none. */
    public Node findByText(String query) {
        // Normalized matching: Arabic alef/ya/ta-marbuta variants and
        // Latin case never block a match ("وين الواي فاي" finds
        // a label written with different letter forms).
        String q = ArabicLogic.normalize(query).trim();
        Node best = null; int bestScore = -1;
        for (Node n : flatten()) {
            String l = ArabicLogic.normalize(n.label()).trim();
            if (l.isEmpty() || n.password) continue;
            int score = l.equals(q) ? 3 : l.startsWith(q) ? 2 : l.contains(q) ? 1 : 0;
            if (score == 0) continue;
            if (n.clickable) score += 1;
            if (score > bestScore) { bestScore = score; best = n; }
        }
        return best;
    }

    /** Draw the teach-mode ring around bounds (no tap). False if the
     *  bubble/overlay is unavailable. Never over hard-denied apps —
     *  FloatingBubble re-checks the foreground package. */
    public boolean showAnnotation(android.graphics.Rect bounds, String label) {
        return bubble != null && bubble.showAnnotation(bounds, label);
    }
    public void clearAnnotation() {
        if (bubble != null) bubble.clearAnnotation();
    }

    public boolean clickNode(Node n) {
        noteAgentAction();
        AccessibilityNodeInfo cur = n.info;
        while (cur != null) {
            if (cur.isClickable()
                    && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                noteAgentAction(); return true;
            }
            cur = cur.getParent();
        }
        return tap(n.bounds.centerX(), n.bounds.centerY());
    }

    public boolean tap(int x, int y) {
        noteAgentAction();
        Path p = new Path(); p.moveTo(x, y);
        GestureDescription g = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(
                        p, 0, PaceLogic.tapMs(pace()))).build();
        boolean ok = dispatchGesture(g, null, null);
        noteAgentAction();
        return ok;
    }

    /** Long-press at pixel coords (model long_press action). */
    public boolean longTap(int x, int y) {
        noteAgentAction();
        Path p = new Path(); p.moveTo(x, y);
        GestureDescription g = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(
                        p, 0, 650)).build();
        boolean ok = dispatchGesture(g, null, null);
        noteAgentAction();
        return ok;
    }
    public boolean longTapNormalized(int x1000, int y1000) {
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        return longTap(Math.round(x1000 / 1000f * dm.widthPixels),
                       Math.round(y1000 / 1000f * dm.heightPixels));
    }

    public boolean swipe(String dir) {
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        int w = dm.widthPixels, h = dm.heightPixels;
        Path p = new Path();
        switch (dir) {
            case "up": p.moveTo(w / 2f, h * 0.35f); p.lineTo(w / 2f, h * 0.75f); break;
            case "left": p.moveTo(w * 0.8f, h / 2f); p.lineTo(w * 0.2f, h / 2f); break;
            case "right": p.moveTo(w * 0.2f, h / 2f); p.lineTo(w * 0.8f, h / 2f); break;
            default: p.moveTo(w / 2f, h * 0.75f); p.lineTo(w / 2f, h * 0.35f);
        }
        GestureDescription g = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(
                        p, 0, PaceLogic.swipeMs(pace()))).build();
        noteAgentAction();
        boolean ok = dispatchGesture(g, null, null);
        noteAgentAction();
        return ok;
    }

    /** Type into focused editable field. Refuses password fields. */
    public String typeIntoFocused(String text) {
        noteAgentAction();
        AccessibilityNodeInfo root = getRootInActiveWindow();
        AccessibilityNodeInfo focus = root == null ? null
                : root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
        if (focus == null || !focus.isEditable()) {
            // fall back: first editable non-password node, click to focus
            for (Node n : flatten()) {
                if (n.editable && !n.password) { clickNode(n); focus = n.info; break; }
            }
        }
        if (focus == null) return "no editable field found";
        if (focus.isPassword()) return "REFUSED: password field";
        android.os.Bundle args = new android.os.Bundle();
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
        boolean ok = focus.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
        noteAgentAction();
        return ok ? "typed" : "set-text failed";
    }

    public boolean global(int action) {
        noteAgentAction();
        boolean ok = performGlobalAction(action);
        noteAgentAction();
        return ok;
    }

    /** Package actually in the foreground now (root window, fresher than
     *  the last window-state event, which HyperOS sometimes drops). */
    public String foregroundPackage() {
        try {
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root != null && root.getPackageName() != null) {
                String p = root.getPackageName().toString();
                if (!p.isEmpty()) { currentPackage = p; return p; }
            }
        } catch (Exception ignored) {}
        return currentPackage;
    }

    private boolean waitLeftOwnPackage(long timeoutMs) {
        long end = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < end) {
            if (!Safety.isOwnPackage(foregroundPackage())) return true;
            try { Thread.sleep(150); } catch (InterruptedException e) { return false; }
        }
        return !Safety.isOwnPackage(foregroundPackage());
    }

    /** Reliably go Home (HyperOS sometimes ignores GLOBAL_ACTION_HOME from
     *  a sideloaded accessibility service). Tries, in order: global action,
     *  launcher Intent (ACTION_MAIN/CATEGORY_HOME), global action again —
     *  verifying the foreground package actually changed after each.
     *  Returns the method that worked ("global-action" / "launcher-intent"
     *  / "already-home"), or null if still in Local Agent. */
    public String goHome() {
        String before = foregroundPackage();
        boolean own = Safety.isOwnPackage(before);
        if (performGlobalAction(GLOBAL_ACTION_HOME)
                && (own ? waitLeftOwnPackage(1500)
                        : waitPackageChanged(before, 1500)))
            return "global-action";
        try {
            android.content.Intent home = new android.content.Intent(
                    android.content.Intent.ACTION_MAIN);
            home.addCategory(android.content.Intent.CATEGORY_HOME);
            home.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK
                    | android.content.Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            startActivity(home);
            if (own ? waitLeftOwnPackage(2500)
                    : waitPackageChanged(before, 2500))
                return "launcher-intent";
        } catch (Exception ignored) {}
        if (performGlobalAction(GLOBAL_ACTION_HOME)
                && (own ? waitLeftOwnPackage(1500)
                        : waitPackageChanged(before, 1500)))
            return "global-action-retry";
        // Already on a launcher/home package counts as home.
        String now = foregroundPackage();
        if (!own && now != null && (now.contains("launcher")
                || now.contains("home"))) return "already-home";
        return null;
    }

    private boolean waitPackageChanged(String before, long timeoutMs) {
        long end = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < end) {
            String now = foregroundPackage();
            if (now != null && !now.equals(before)) return true;
            try { Thread.sleep(150); } catch (InterruptedException e) { return false; }
        }
        return false;
    }

    public boolean hasPasswordField() {
        for (Node n : flatten()) if (n.password) return true;
        return false;
    }

    /** Indexed, pruned tree for the vision model: [i] label (clickable/editable)
     *  @x,y in the SAME 0-1000 normalized space the model must output
     *  (previously pixel centers, which mismatched model coordinates and
     *  hurt grounding). Header notes dialog/keyboard state. Password text
     *  never included; output redacted + capped. */
    public String indexedTree() {
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        StringBuilder b = new StringBuilder();
        b.append("Foreground app: ").append(currentPackage);
        if (dialogPresent()) b.append(" | a dialog is showing");
        if (imeVisible()) b.append(" | keyboard is open (it may cover "
                + "the bottom of the screen; press back to hide it)");
        b.append("\n");
        int i = 0;
        for (Node n : flatten()) {
            String l = n.label().trim();
            if (l.isEmpty() && !n.clickable && !n.editable) continue;
            b.append("[").append(i++).append("] ");
            if (!l.isEmpty()) b.append(l.length() > 80 ? l.substring(0, 80) : l);
            if (n.clickable) b.append(" (clickable)");
            if (n.editable) b.append(" (editable)");
            b.append(" @")
             .append(Math.round(n.bounds.centerX() * 1000f
                     / Math.max(1, dm.widthPixels))).append(",")
             .append(Math.round(n.bounds.centerY() * 1000f
                     / Math.max(1, dm.heightPixels))).append("\n");
            if (b.length() > 3500 || i > 120) break;
        }
        return Redactor.redact(b.toString().trim());
    }

    /** Clickable elements with pixel bounds, for grounding fusion
     *  (snapping model coordinates to real elements). */
    public java.util.List<AgentQuality.Elem> clickableElements() {
        java.util.List<AgentQuality.Elem> out = new ArrayList<>();
        for (Node n : flatten()) {
            if (!n.clickable || n.password) continue;
            out.add(new AgentQuality.Elem(n.label(), n.pkg,
                    n.bounds.left, n.bounds.top, n.bounds.right,
                    n.bounds.bottom, true));
        }
        return out;
    }

    /** Wait until the screen stops changing (window content stable) or
     *  timeout. Returns true if it settled. Prevents acting on a
     *  half-loaded screen — a common cause of wrong taps. */
    public boolean waitForIdle(long timeoutMs) {
        long end = System.currentTimeMillis() + timeoutMs;
        String prev = null;
        int stable = 0;
        while (System.currentTimeMillis() < end) {
            if (AgentEngine.stopRequested.get()
                    || takeoverEvent != null) return false;
            String h = screenHash();
            if (h.equals(prev)) {
                if (++stable >= 2) return true;
            } else { stable = 0; prev = h; }
            try { Thread.sleep(220); }
            catch (InterruptedException e) { return false; }
        }
        return false;
    }

    /** On-screen keyboard currently visible? */
    public boolean imeVisible() {
        try {
            for (android.view.accessibility.AccessibilityWindowInfo w
                    : getWindows()) {
                if (w.getType() == android.view.accessibility
                        .AccessibilityWindowInfo.TYPE_INPUT_METHOD) return true;
            }
        } catch (Exception ignored) {}
        return false;
    }

    /** A dialog window (not the main app window, not keyboard) showing? */
    public boolean dialogPresent() {
        try {
            int appWindows = 0;
            for (android.view.accessibility.AccessibilityWindowInfo w
                    : getWindows()) {
                if (w.getType() == android.view.accessibility
                        .AccessibilityWindowInfo.TYPE_APPLICATION) appWindows++;
            }
            return appWindows > 1;
        } catch (Exception ignored) { return false; }
    }

    /** Tap at 0-1000 normalized coordinates (model output space). */
    public boolean tapNormalized(int x1000, int y1000) {
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        int x = Math.round(x1000 / 1000f * dm.widthPixels);
        int y = Math.round(y1000 / 1000f * dm.heightPixels);
        return tap(x, y);
    }

    public static final class Shot {
        public byte[] rgb; public int w, h;
    }

    /** Screenshot via AccessibilityService.takeScreenshot (API 30+), downscaled
     *  to <=1080px wide, packed RGB in memory only — never written to disk,
     *  never logged. Caller MUST deny-list-check package + password fields
     *  first. Returns null on failure / FLAG_SECURE blank. Rate-limited by
     *  Android (~3/s); the model loop is far slower than that. */
    public Shot screenshotRgb() { return screenshotRgb(1080); }
    public Shot screenshotRgb(int maxWidth) {
        AtomicReference<Shot> out = new AtomicReference<>();
        CountDownLatch latch = new CountDownLatch(1);
        // Bubble/sheet must never appear in the model screenshot.
        if (bubble != null) {
            bubble.setSuppressedForScreenshot(true);
            try { Thread.sleep(150); } catch (InterruptedException ignored) {}
        }
        try {
            takeScreenshot(Display.DEFAULT_DISPLAY, getMainExecutor(),
                new TakeScreenshotCallback() {
                    public void onSuccess(ScreenshotResult r) {
                        try {
                            HardwareBuffer hb = r.getHardwareBuffer();
                            Bitmap bmp = Bitmap.wrapHardwareBuffer(hb, r.getColorSpace());
                            if (bmp != null) {
                                Bitmap sw = bmp.copy(Bitmap.Config.ARGB_8888, false);
                                if (sw != null) {
                                    int w = sw.getWidth(), h = sw.getHeight();
                                    if (w > maxWidth) {
                                        int nh = Math.max(1, h * maxWidth / w);
                                        sw = Bitmap.createScaledBitmap(sw, maxWidth, nh, true);
                                        w = maxWidth; h = nh;
                                    }
                                    int[] px = new int[w * h];
                                    sw.getPixels(px, 0, w, 0, 0, w, h);
                                    byte[] rgb = new byte[w * h * 3];
                                    for (int i = 0; i < px.length; i++) {
                                        rgb[i * 3] = (byte) ((px[i] >> 16) & 0xff);
                                        rgb[i * 3 + 1] = (byte) ((px[i] >> 8) & 0xff);
                                        rgb[i * 3 + 2] = (byte) (px[i] & 0xff);
                                    }
                                    Shot sh = new Shot(); sh.rgb = rgb; sh.w = w; sh.h = h;
                                    out.set(sh);
                                }
                            }
                            if (hb != null) hb.close();
                        } catch (Exception ignored) {
                        } finally { latch.countDown(); }
                    }
                    public void onFailure(int code) { latch.countDown(); }
                });
            latch.await(5, TimeUnit.SECONDS);
        } catch (Exception e) {
            if (bubble != null) bubble.setSuppressedForScreenshot(false);
            return null;
        }
        if (bubble != null) bubble.setSuppressedForScreenshot(false);
        return out.get();
    }
}
