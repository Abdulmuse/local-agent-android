package com.abdul.localagent;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.net.Uri;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Handler;
import android.provider.Settings;
import android.speech.tts.TextToSpeech;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Local Agent UI: Agent | Models | Logs | Security | Setup.
 *  Modern framework-Views design (zero third-party dependencies, no
 *  network-loaded assets). Logs appear ONLY in the Logs tab. */
public class MainActivity extends Activity {
    private LinearLayout content;
    private LinearLayout navBar;
    private LinearLayout commandPanel;
    private ScrollView scroll;
    private SharedPreferences prefs;
    private LogStore logs;
    private String tab = "Agent";
    private String sortMode = "Balanced";
    private String category = "Overall balance";
    private boolean showHeavy = false;
    private boolean showModelInfo = false;
    private boolean showRisks = false;
    private boolean showTips = false;
    private boolean showMore = false;
    private boolean showProtections = false;
    private boolean logsUnlocked = false;
    private SpeechEngine speech;
    private TextToSpeech tts;
    // Barge-in state: a command given while a task runs stops it first;
    // the new command then goes through the normal gate (runCommand).
    private final TaskState taskState = new TaskState();
    private String lastExecCommand = "";
    private long lastExecMs = 0;
    private final Handler taskWatchdog = new Handler(
            android.os.Looper.getMainLooper());
    private String pendingSource = "typed";
    private long pendingSttMs = -1; // measured Qwen3-ASR transcribe ms
    /** Voice transcript awaiting edit/run confirmation (unknown or
     *  gated commands only; safe deterministic ones auto-run). */
    private String pendingTranscript = null;
    private String pendingTranscriptSource = "";
    private long pendingTranscriptSttMs = -1;
    private String latencyText = "";
    private final SpeechLogic.LevelSmoother levelSmoother =
            new SpeechLogic.LevelSmoother();
    private boolean pendingVoiceAfterPermission = false;
    private boolean pendingVoiceTestOnly = false;
    private static final int REQ_IMPORT = 42;
    private static final int REQ_TOOLPACK = 43;
    private String pendingImportModelId = null;
    private boolean pendingImportMmproj = false;

    // Preserved UI state across re-renders
    private String commandDraft = "";
    private String resultText = "";
    /** Latest result, process-wide: a command that finishes while
     *  another app is foreground (annotation in Settings) delivers
     *  its callback to this instance; if Android recreated the
     *  activity meanwhile, the new instance restored the stale
     *  saved-instance result ("Working…"/previous) and overwrote
     *  the terminal result. In-process only — never persisted to
     *  disk (results can contain private note content). */
    private static volatile String lastResultText = "";
    private TextView resultView;
    /** Persistent status in the fixed command panel (always on
     *  screen, unlike the result card in the scroll content). */
    private String statusText = "Setup needed \u2014 see Diagnosis.";
    private TextView statusView;
    /** Bumped by exec() and hardStop(): a queued re-assert of the
     *  stopped status only applies if no newer command superseded it. */
    private long statusSeq = 0;
    private boolean rendering = false;
    private EditText inputView;
    private Button micButton;
    private android.widget.ProgressBar micLevelBar;
    private TextView micLevelText;
    private String downloadingModelId = null;
    private String modelQuery = "";
    private final Set<String> expandedModels = new HashSet<>();
    private final Set<Long> expandedLogs = new HashSet<>();

    // Palette (set from system light/dark in onCreate)
    private boolean dark;
    private int cBg, cSurface, cSurface2, cBorder, cText, cMuted;
    private int cAccent, cAccent2, cOnAccent, cDanger, cAmber, cGreen, cChipBg;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        dark = (getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        if (dark) {
            cBg = 0xFF0B1020; cSurface = 0xFF161D33; cSurface2 = 0xFF1E2742;
            cBorder = 0xFF2A3556; cText = 0xFFF2F5FF; cMuted = 0xFFA8B3CF;
            cAccent = 0xFF2DD4BF; cAccent2 = 0xFF8B7CFF; cOnAccent = 0xFF06231E;
            cDanger = 0xFFFF7A7A; cAmber = 0xFFFFB454; cGreen = 0xFF4ADE80;
            cChipBg = 0xFF22304F;
        } else {
            cBg = 0xFFF4F6FB; cSurface = 0xFFFFFFFF; cSurface2 = 0xFFEAF0FA;
            cBorder = 0xFFDCE3F2; cText = 0xFF14213D; cMuted = 0xFF54678A;
            cAccent = 0xFF0F766E; cAccent2 = 0xFF6D5DF6; cOnAccent = 0xFFFFFFFF;
            cDanger = 0xFFC62828; cAmber = 0xFFB45309; cGreen = 0xFF15803D;
            cChipBg = 0xFFE2EAF8;
        }
        if (b != null) {
            String rt = b.getString("resultText");
            if (rt != null) resultText = rt;
            String st = b.getString("statusText");
            if (st != null && !st.trim().isEmpty()) statusText = st;
            String cd = b.getString("commandDraft");
            if (cd != null) commandDraft = cd;
            String tb = b.getString("tab");
            if (tb != null) tab = tb;
        }
        prefs = getSharedPreferences("settings", MODE_PRIVATE);
        repairActiveModel();
        logs = new LogStore(this);
        speech = SpeechEngine.shared(this);
        if (LlamaEngine.warmMode(this) == WarmLogic.Mode.ALWAYS) {
            LlamaEngine.preloadAsync(this);
            speech.preloadAsync();
        }
        logs.purgeExpired();
        LogPurgeReceiver.schedule(this);

        Window w = getWindow();
        w.setDecorFitsSystemWindows(false);
        w.setStatusBarColor(Color.TRANSPARENT);
        w.setNavigationBarColor(Color.TRANSPARENT);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(cBg);
        // Edge-to-edge done right: pad for status + navigation bars so
        // nothing ever overlaps the clock or gesture bar.
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            android.graphics.Insets bars = insets.getInsets(
                    WindowInsets.Type.systemBars());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });

        root.addView(buildHeader());

        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(16), dp(16), dp(16), dp(28));
        scroll.addView(content, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // Command/Talk/Stop live in a FIXED panel above the nav bar,
        // outside the ScrollView. Inside the scroll they could fall
        // below the fold (status card + header + font scale + IME),
        // which is exactly what CI run #5/#6 caught: launch screen
        // without visible Talk/Command/Stop. Fixed panel = always
        // visible and tappable on the Agent tab, any screen size.
        commandPanel = new LinearLayout(this);
        commandPanel.setOrientation(LinearLayout.VERTICAL);
        commandPanel.setBackgroundColor(dark ? 0xFF10172B : 0xFFFFFFFF);
        commandPanel.setPadding(dp(12), dp(10), dp(12), dp(10));
        commandPanel.setElevation(dp(12));
        root.addView(commandPanel, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        navBar = new LinearLayout(this);
        navBar.setOrientation(LinearLayout.HORIZONTAL);
        navBar.setBackgroundColor(dark ? 0xFF10172B : 0xFFFFFFFF);
        navBar.setPadding(dp(6), dp(6), dp(6), dp(6));
        navBar.setElevation(dp(12));
        root.addView(navBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        setContentView(root);
        // Launching the app again un-hides a long-press-hidden bubble.
        AgentAccessibilityService.resetBubbleHidden();
        handleLaunchIntent(getIntent());
        render();
        maybeStartVoiceFromIntent(getIntent());
        maybeInstallVoiceFromIntent(getIntent());
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        AgentAccessibilityService.resetBubbleHidden();
        handleLaunchIntent(intent);
        render();
        maybeStartVoiceFromIntent(intent);
        maybeInstallVoiceFromIntent(intent);
    }

    /** Tile / widget / shortcut entry points. */
    private void handleLaunchIntent(Intent i) {
        if (i == null) return;
        // Shared text (ACTION_SEND): fill the draft for review.
        // Never auto-run — shared text is untrusted input, exactly
        // like screen text; the user taps Run command themselves.
        if (Intent.ACTION_SEND.equals(i.getAction())
                && "text/plain".equals(i.getType())) {
            String shared = i.getStringExtra(Intent.EXTRA_TEXT);
            if (shared != null && !shared.trim().isEmpty()) {
                String text = shared.trim();
                if (text.length() > 1000) text = text.substring(0, 1000);
                commandDraft = text;
                tab = "Agent";
                resultText = "Shared text ready — review it, then tap "
                        + "Run command. Nothing runs automatically.";
                lastResultText = resultText;
                i.removeExtra(Intent.EXTRA_TEXT);
            }
        }
        String t = i.getStringExtra("open_tab");
        if (t != null && (t.equals("Agent") || t.equals("Models")
                || t.equals("Logs") || t.equals("Security")
                || t.equals("Setup")))
            tab = t;
    }

    /** Bubble "Install voice" button: land on Models and open the
     *  one-tap download confirmation for the speech model. */
    private void maybeInstallVoiceFromIntent(Intent i) {
        Object iv = i == null || i.getExtras() == null ? null
                : i.getExtras().get("install_voice");
        if (i != null && (Boolean.TRUE.equals(iv)
                || "true".equals(String.valueOf(iv)))) {
            i.removeExtra("install_voice");
            tab = "Models";
            render();
            if (!modelInstalled("whisper-small-asr"))
                content.post(() -> confirmInstall("whisper-small-asr", false));
        }
    }

    private void maybeStartVoiceFromIntent(Intent i) {
        // Shortcut XML extras arrive as strings; widget/tile as booleans.
        Object sv = i == null ? null : i.getExtras() == null ? null
                : i.getExtras().get("start_voice");
        boolean startVoice = Boolean.TRUE.equals(sv)
                || "true".equals(String.valueOf(sv));
        if (i != null && startVoice) {
            i.removeExtra("start_voice");
            tab = "Agent";
            render();
            // Post so the Agent tab (and result card) exists first.
            content.post(() -> startVoice(false));
        }
    }

    @Override protected void onResume() {
        super.onResume();
        // Adopt a terminal result delivered to a previous instance
        // while another app was foreground (annotation): never let
        // a recreated activity repaint its stale saved result over
        // it. Progress lines do not replace a terminal result.
        String last = lastResultText;
        if (last != null && !last.trim().isEmpty()
                && !last.equals(resultText)
                && UiLogic.shouldRevealResult(last))
            resultText = last;
        render(); // refresh accessibility/model status chips
    }

    /** Stopped/result status survives activity recreation (config
     *  change, IME resize, process restore) until the next command;
     *  a recreated activity must not repaint the initial
     *  "Ready. Give me a command." over "Stopped. Ready." */
    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("resultText", resultText);
        out.putString("statusText", statusText);
        out.putString("commandDraft", commandDraft);
        out.putString("tab", tab);
    }

    // ---------------- design helpers ----------------
    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private GradientDrawable rounded(int fill, int stroke, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.RECTANGLE);
        g.setCornerRadius(dp(radiusDp));
        g.setColor(fill);
        if (stroke != 0) g.setStroke(Math.max(1, dp(1)), stroke);
        return g;
    }

    private GradientDrawable gradient(float radiusDp) {
        GradientDrawable g = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{cAccent, cAccent2});
        g.setCornerRadius(dp(radiusDp));
        return g;
    }

    private Drawable ripple(Drawable bg) {
        return new RippleDrawable(ColorStateList.valueOf(
                dark ? 0x33FFFFFF : 0x1F000000), bg, null);
    }

    private LinearLayout.LayoutParams matchWrap(int topMarginDp) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = dp(topMarginDp);
        return p;
    }

    private LinearLayout card(LinearLayout parent) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(rounded(cSurface, cBorder, 20));
        c.setPadding(dp(18), dp(16), dp(18), dp(16));
        c.setElevation(dp(1));
        parent.addView(c, matchWrap(12));
        return c;
    }

    private LinearLayout row(LinearLayout parent, int topMarginDp) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        parent.addView(r, matchWrap(topMarginDp));
        return r;
    }

    private TextView text(LinearLayout parent, String s, float size,
                          int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(color);
        t.setLineSpacing(0, 1.15f);
        if (bold) t.setTypeface(Typeface.create("sans-serif-medium",
                Typeface.BOLD));
        parent.addView(t, matchWrap(0));
        return t;
    }

    private TextView sectionTitle(LinearLayout parent, String s) {
        TextView t = text(parent, s, 20, cText, true);
        ((LinearLayout.LayoutParams) t.getLayoutParams()).topMargin = dp(4);
        return t;
    }

    private ImageView icon(int res, int color, int sizeDp) {
        ImageView iv = new ImageView(this);
        Drawable d = getDrawable(res);
        if (d != null) { d = d.mutate(); d.setTint(color); iv.setImageDrawable(d); }
        iv.setLayoutParams(new LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)));
        return iv;
    }

    private TextView chip(LinearLayout parent, String s, int fill, int fg,
                          int iconRes) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(12.5f);
        t.setTextColor(fg);
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        t.setBackground(rounded(fill, 0, 999));
        t.setPadding(dp(10), dp(6), dp(10), dp(6));
        t.setGravity(Gravity.CENTER);
        t.setSingleLine(true);
        if (iconRes != 0) {
            Drawable d = getDrawable(iconRes);
            if (d != null) {
                d = d.mutate(); d.setTint(fg);
                d.setBounds(0, 0, dp(14), dp(14));
                t.setCompoundDrawables(d, null, null, null);
                t.setCompoundDrawablePadding(dp(5));
            }
        }
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        p.rightMargin = dp(8);
        p.topMargin = dp(6);
        parent.addView(t, p);
        return t;
    }

    private HorizontalScrollView chipScroller(LinearLayout parent) {
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setClipToPadding(false);
        parent.addView(hs, matchWrap(2));
        return hs;
    }

    private LinearLayout chipRow(LinearLayout parent) {
        HorizontalScrollView hs = chipScroller(parent);
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        hs.addView(r);
        return r;
    }

    private static final int BTN_PRIMARY = 0, BTN_SECONDARY = 1,
            BTN_DANGER = 2, BTN_GHOST = 3;

    private Button button(LinearLayout parent, String label, int style,
                          int iconRes, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(15);
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        b.setMinHeight(dp(52));
        b.setPadding(dp(16), dp(10), dp(16), dp(10));
        b.setStateListAnimator(null);
        int fg;
        switch (style) {
            case BTN_PRIMARY:
                b.setBackground(ripple(gradient(16)));
                fg = cOnAccent;
                b.setElevation(dp(3));
                break;
            case BTN_DANGER:
                b.setBackground(ripple(rounded(Color.TRANSPARENT, cDanger, 16)));
                fg = cDanger;
                break;
            case BTN_GHOST:
                b.setBackground(ripple(rounded(Color.TRANSPARENT, 0, 16)));
                fg = cAccent;
                break;
            default:
                b.setBackground(ripple(rounded(cSurface2, cBorder, 16)));
                fg = cText;
        }
        b.setTextColor(fg);
        if (iconRes != 0) {
            Drawable d = getDrawable(iconRes);
            if (d != null) {
                d = d.mutate(); d.setTint(fg);
                d.setBounds(0, 0, dp(20), dp(20));
                b.setCompoundDrawables(d, null, null, null);
                b.setCompoundDrawablePadding(dp(8));
            }
        }
        b.setOnClickListener(l);
        parent.addView(b, matchWrap(10));
        return b;
    }

    /** Small secondary button for card action rows (still 48dp tall). */
    private Button smallButton(LinearLayout parent, String label, int style,
                               int iconRes, View.OnClickListener l) {
        Button b = button(parent, label, style, iconRes, l);
        b.setTextSize(13.5f);
        b.setMinHeight(dp(48));
        b.setPadding(dp(10), dp(6), dp(10), dp(6));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        p.topMargin = dp(8);
        p.rightMargin = dp(8);
        b.setLayoutParams(p);
        return b;
    }

    private void divider(LinearLayout parent) {
        View v = new View(this);
        v.setBackgroundColor(cBorder);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1)));
        p.topMargin = dp(12);
        p.bottomMargin = dp(4);
        parent.addView(v, p);
    }

    private Switch switchRow(LinearLayout parent, String title, String sub,
                             boolean checked,
                             android.widget.CompoundButton.OnCheckedChangeListener l) {
        LinearLayout r = row(parent, 4);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        r.addView(col, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        text(col, title, 15.5f, cText, true);
        if (sub != null) text(col, sub, 13, cMuted, false);
        Switch sw = new Switch(this);
        sw.setChecked(checked);
        sw.setShowText(false);
        sw.setContentDescription(title);
        sw.setThumbTintList(new ColorStateList(
                new int[][]{{android.R.attr.state_checked}, {}},
                new int[]{cOnAccent, dark ? 0xFF8A97B5 : 0xFF9AA8C2}));
        sw.setTrackTintList(new ColorStateList(
                new int[][]{{android.R.attr.state_checked}, {}},
                new int[]{cAccent, cBorder}));
        sw.setMinHeight(dp(48));
        sw.setOnCheckedChangeListener(l);
        r.addView(sw);
        return sw;
    }

    private void segmented(LinearLayout parent, String[] options,
                           String selected, java.util.function.Consumer<String> onPick) {
        LinearLayout r = chipRow(parent);
        for (String o : options) {
            boolean sel = o.equals(selected);
            TextView c = chip(r, o, sel ? cAccent : cChipBg,
                    sel ? cOnAccent : cText, 0);
            c.setMinHeight(dp(48));
            c.setOnClickListener(v -> onPick.accept(o));
            c.setContentDescription(o + (sel ? ", selected" : ""));
        }
    }

    // ---------------- header + bottom navigation ----------------
    private View buildHeader() {
        LinearLayout h = new LinearLayout(this);
        h.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable g = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                dark ? new int[]{0xFF0E3B3A, 0xFF1B2450}
                     : new int[]{0xFF0F766E, 0xFF6D5DF6});
        h.setBackground(g);
        h.setPadding(dp(20), dp(18), dp(20), dp(18));
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        h.addView(r);
        FrameLayout badge = new FrameLayout(this);
        badge.setBackground(rounded(0x33FFFFFF, 0, 14));
        ImageView iv = icon(R.drawable.ic_agent, Color.WHITE, 26);
        FrameLayout.LayoutParams ip = new FrameLayout.LayoutParams(dp(26), dp(26));
        ip.gravity = Gravity.CENTER;
        badge.addView(iv, ip);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(dp(48), dp(48));
        bp.rightMargin = dp(14);
        r.addView(badge, bp);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        r.addView(col, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        text(col, "Local Agent", 24, Color.WHITE, true);
        text(col, "Your phone, controlled locally", 13.5f, 0xD9FFFFFF, false);
        chip(r, "LOCAL", 0x33FFFFFF, Color.WHITE, R.drawable.ic_lock);
        return h;
    }

    private void buildNav() {
        navBar.removeAllViews();
        String[][] items = {
                {"Agent", String.valueOf(R.drawable.ic_agent)},
                {"Models", String.valueOf(R.drawable.ic_models)},
                {"Logs", String.valueOf(R.drawable.ic_logs)},
                {"Security", String.valueOf(R.drawable.ic_shield)},
                {"Setup", String.valueOf(R.drawable.ic_setup)},
        };
        for (String[] it : items) {
            String name = it[0];
            boolean sel = name.equals(tab);
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER);
            item.setPadding(dp(2), dp(7), dp(2), dp(7));
            item.setMinimumHeight(dp(60));
            item.setBackground(ripple(sel
                    ? rounded(cChipBg, 0, 18)
                    : rounded(Color.TRANSPARENT, 0, 18)));
            item.setContentDescription(name + " tab" + (sel ? ", selected" : ""));
            item.setFocusable(true);
            ImageView iv = icon(Integer.parseInt(it[1]),
                    sel ? cAccent : cMuted, 24);
            item.addView(iv);
            TextView label = new TextView(this);
            label.setText(name);
            label.setTextSize(12);
            label.setSingleLine(true);
            label.setTextColor(sel ? cText : cMuted);
            if (sel) label.setTypeface(Typeface.create(
                    "sans-serif-medium", Typeface.BOLD));
            item.addView(label);
            item.setOnClickListener(v -> { tab = name; render(); });
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            p.leftMargin = dp(2);
            p.rightMargin = dp(2);
            navBar.addView(item, p);
        }
    }

    private void render() { render(false); }

    private void render(boolean keepScroll) {
        if (content == null) return;
        rendering = true;
        try {
            final int y = keepScroll && scroll != null
                    ? scroll.getScrollY() : 0;
            content.removeAllViews();
            buildNav();
            buildCommandPanel();
            switch (tab) {
                case "Models": renderModels(); break;
                case "Logs": renderLogs(); break;
                case "Security": renderSecurity(); break;
                case "Setup": renderSetup(); break;
                default: renderAgent();
            }
            scroll.post(() -> scroll.scrollTo(0, y));
        } finally {
            rendering = false;
        }
    }

    private void setResult(String s) {
        // Empty/null result never clears the last real result or a
        // stopped status (run #20); only a real next command does.
        if (s == null || s.trim().isEmpty()) return;
        resultText = s;
        lastResultText = s;
        // Fixed-panel status updates on EVERY result path (exec
        // Working…, progress, completion, hardStop Stopped. Ready.)
        // so the state is visible even when the result card is
        // below the fold. If setResult re-renders below, the panel
        // is rebuilt from statusText.
        statusText = UiLogic.nextStatus(statusText, s);
        boolean statusVisible = statusView != null
                && statusView.getParent() != null;
        if (statusVisible) statusView.setText(statusText);
        if (resultView != null && resultView.getParent() != null
                && statusVisible) {
            resultView.setText(s);
        } else if (!rendering && content != null
                && "Agent".equals(tab)) {
            // Also rebuild when the status view is detached/stale
            // even if the result card is attached: otherwise the
            // card can read "Stopped. Ready. …" while the visible
            // status node keeps generic "Ready." (CI run #17).
            // No result card on screen yet (fresh launch: the card is
            // only built when resultText is non-empty at render time,
            // and a stale resultView can point at a detached view
            // after a re-render). Writing only the field left the
            // visible screen stuck on the previous status ("Working…"
            // after Stop in CI run #10). Rebuild so the new status is
            // actually visible immediately.
            render(true);
        }
        // Terminal result: reveal the Result card at the top.
        // Posted last so it wins over render(true)'s scroll
        // restore; otherwise an async result (list notes) can
        // land above the fold while the screen stays scrolled
        // down and the user/CI never sees it (run #43).
        if (UiLogic.shouldRevealResult(s) && scroll != null
                && "Agent".equals(tab))
            scroll.post(() -> scroll.scrollTo(0, 0));
    }


    // ---------------- One-tap model install ----------------
    private final ModelDownloader downloader = new ModelDownloader();
    private String downloadStatus = "";
    private TextView downloadStatusView;
    private android.widget.ProgressBar downloadBar;

    /** Installed = both files present, non-trivial size, GGUF magic.
     *  Existence alone lied: a partial/corrupt import counted as
     *  installed, showed ACTIVE/ready, then failed every task. */
    private boolean modelInstalled(String id) {
        if ("whisper-small-asr".equals(id))
            return LocalModelEngine.modelFile(getFilesDir(), id)
                           .length() > 10_000_000
                    && LocalModelEngine.mmprojFile(getFilesDir(), id)
                           .length() > 10_000_000;
        return validGguf(LocalModelEngine.modelFile(getFilesDir(), id))
                && validGguf(LocalModelEngine.mmprojFile(getFilesDir(), id));
    }

    private boolean validGguf(File f) {
        try {
            if (!f.exists() || f.length() < 1_000_000) return false;
            byte[] head = new byte[4];
            try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
                if (in.read(head) != 4) return false;
            }
            return ModelStateLogic.isGgufHeader(head);
        } catch (Exception e) { return false; }
    }

    private java.util.Set<String> installedModelIds() {
        java.util.Set<String> out = new HashSet<>();
        for (ModelCatalog.Model m : ModelCatalog.MODELS)
            if (modelInstalled(m.id)) out.add(m.id);
        return out;
    }

    /** Repair a lying active_model preference (not installed / not
     *  runnable / helper) to the best installed executor. Returns a
     *  user-facing note when it changed something, else null. */
    private String repairActiveModel() {
        String saved = prefs.getString("active_model", null);
        java.util.Set<String> installed = installedModelIds();
        if (!ModelStateLogic.needsRepair(saved, installed)) return null;
        String resolved = ModelStateLogic.resolveActive(saved, installed);
        ModelCatalog.Model bad = ModelCatalog.byId(saved);
        String badName = bad == null ? saved : bad.name;
        if (resolved == null) {
            prefs.edit().remove("active_model").apply();
            return badName + " was set active but cannot run here, and "
                    + "no executor model is installed yet. Quick "
                    + "commands (scroll, open app, flashlight, tools) "
                    + "work now; tap Install best model for full tasks.";
        }
        prefs.edit().putString("active_model", resolved)
                .putString(ModelPresets.PREF_PRESET, ModelPresets.CUSTOM)
                .apply();
        ModelCatalog.Model good = ModelCatalog.byId(resolved);
        return badName + " was set active but cannot run here — "
                + "switched to installed "
                + (good == null ? resolved : good.name) + ".";
    }

    /** The executor that will actually run, or null if none installed. */
    private String activeExecutorId() {
        return ModelStateLogic.resolveActive(
                prefs.getString("active_model", null),
                installedModelIds());
    }

    /** Prominent single install button + progress. Internet is used ONLY
     *  here, only on tap, only to allow-listed HuggingFace hosts. */
    private void installCard(LinearLayout parent, String modelId,
                             String title) {
        AgentQuality.InstallSpec sp = AgentQuality.installSpec(modelId);
        if (sp == null) return;
        ModelCatalog.Model m = ModelCatalog.byId(modelId);
        boolean installed = modelInstalled(modelId);
        LinearLayout c = card(parent);
        text(c, title, 16, cText, true);
        String sizeGb = String.format(Locale.ROOT, "%.2f GB",
                sp.totalBytes() / 1073741824.0);
        // Full consent details always appear in the confirm dialog
        // before any download; Simple keeps the card to one line.
        text(c, detailed()
                ? (m == null ? modelId : m.name) + " · " + sizeGb
                  + " total (" + sp.ggufFile + " + vision file). "
                  + "One tap downloads, verifies SHA-256 against pinned "
                  + "hashes, installs and activates it. This is the ONLY "
                  + "use of internet in this app — HTTPS to HuggingFace "
                  + "only, started by your tap, nothing sent about you. "
                  + "Afterwards everything works in airplane mode. "
                  + "Manual import remains available in Models."
                : (m == null ? modelId : m.name) + " · " + sizeGb
                  + " · verified download, then fully offline.",
                13.5f, cMuted, false).setPadding(0, dp(8), 0, 0);
        if (installed) {
            text(c, "✓ Installed and hash-verified.", 14, cGreen, true)
                    .setPadding(0, dp(10), 0, 0);
            return;
        }
        downloadBar = new android.widget.ProgressBar(this, null,
                android.R.attr.progressBarStyleHorizontal);
        downloadBar.setMax(1000);
        downloadBar.setVisibility(downloader.isRunning()
                || !downloadStatus.isEmpty() ? View.VISIBLE : View.GONE);
        c.addView(downloadBar, matchWrap(10));
        downloadStatusView = text(c, downloadStatus, 13.5f, cMuted, false);
        downloadStatusView.setPadding(0, dp(8), 0, 0);
        if (downloader.isRunning()) {
            LinearLayout r = row(c, 2);
            smallButton(r, "Pause", BTN_SECONDARY, R.drawable.ic_stop,
                    v -> { downloader.pause();
                           toast("Pausing — progress is kept for resume."); });
            Button cx = smallButton(r, "Cancel", BTN_DANGER,
                    R.drawable.ic_delete,
                    v -> { downloader.cancel();
                           toast("Cancelling — partial file will be deleted."); });
            ((LinearLayout.LayoutParams) cx.getLayoutParams()).rightMargin = 0;
        } else {
            button(c, AgentQuality.BEST_MODEL_ID.equals(modelId)
                            ? "Install best model — one tap"
                            : "Install — one tap",
                    BTN_PRIMARY, R.drawable.ic_download,
                    v -> confirmInstall(modelId,
                            AgentQuality.BEST_MODEL_ID.equals(modelId)));
        }
    }

    private void confirmInstall(String modelId, boolean setActiveAfter) {
        AgentQuality.InstallSpec sp = AgentQuality.installSpec(modelId);
        ModelCatalog.Model m = ModelCatalog.byId(modelId);
        if (sp == null) return;
        String size = String.format(Locale.ROOT, "%.2f GB",
                sp.totalBytes() / 1073741824.0);
        String net = networkKind();
        String warn = "cellular".equals(net)
                ? "\n\n⚠ You appear to be on MOBILE DATA. This is " + size
                  + " — Wi-Fi is strongly recommended."
                : "none".equals(net)
                  ? "\n\n⚠ No network connection detected."
                  : "";
        new AlertDialog.Builder(this)
                .setTitle("Download " + (m == null ? modelId : m.name) + "?")
                .setMessage(size + " from huggingface.co (HTTPS, "
                        + "allow-listed hosts only). SHA-256 verified "
                        + "before install; a mismatch deletes the file. "
                        + "Nothing about you is sent. You can pause and "
                        + "resume."
                        + (InstallCatalog.isHelper(modelId)
                            ? " This is a speech/grounding helper — it "
                              + "will not replace your active GUI model."
                            : setActiveAfter
                              ? " It will become the active model."
                              : " It will NOT become active until you tap "
                                + "Set active on its card.")
                        + warn)
                .setPositiveButton("Download",
                        (d, w) -> startInstall(modelId, setActiveAfter))
                .setNegativeButton("Cancel", null)
                .show();
    }

    /** wifi | cellular | none | unknown — ACCESS_NETWORK_STATE is held
     *  only for this mobile-data warning. */
    private String networkKind() {
        try {
            android.net.ConnectivityManager cm = (android.net.ConnectivityManager)
                    getSystemService(Context.CONNECTIVITY_SERVICE);
            android.net.Network n = cm.getActiveNetwork();
            if (n == null) return "none";
            android.net.NetworkCapabilities cap =
                    cm.getNetworkCapabilities(n);
            if (cap == null) return "unknown";
            if (cap.hasTransport(
                    android.net.NetworkCapabilities.TRANSPORT_WIFI))
                return "wifi";
            if (cap.hasTransport(
                    android.net.NetworkCapabilities.TRANSPORT_CELLULAR))
                return "cellular";
            return "unknown";
        } catch (Exception e) { return "unknown"; }
    }

    private void startInstall(String modelId, boolean setActiveAfter) {
        AgentQuality.InstallSpec sp = AgentQuality.installSpec(modelId);
        ModelCatalog.Model m = ModelCatalog.byId(modelId);
        if (sp == null) return;
        java.util.List<ModelDownloader.Spec> specs = new ArrayList<>();
        File ggufDest = LocalModelEngine.modelFile(getFilesDir(), modelId);
        File mmDest = LocalModelEngine.mmprojFile(getFilesDir(), modelId);
        // Skip files already present at the exact pinned size (e.g.
        // completing a half-imported model downloads only what's missing).
        if (!(ggufDest.exists() && ggufDest.length() == sp.ggufBytes))
            specs.add(new ModelDownloader.Spec(sp.ggufFile, sp.ggufUrl,
                    sp.ggufSha256, sp.ggufBytes, ggufDest));
        if (!(mmDest.exists() && mmDest.length() == sp.mmprojBytes))
            specs.add(new ModelDownloader.Spec(sp.mmprojFile, sp.mmprojUrl,
                    sp.mmprojSha256, sp.mmprojBytes, mmDest));
        if (specs.isEmpty()) {
            downloadStatus = "✓ Already installed (files at pinned size).";
            render(true);
            return;
        }
        downloadingModelId = modelId;
        downloadStatus = "Starting download…";
        render(true);
        final long totalAll = sp.totalBytes();
        final long[] base = {0};
        downloader.start(specs, new ModelDownloader.Progress() {
            public void onProgress(long done, long total, String label) {
                long overall = (label.equals(sp.mmprojFile)
                        ? sp.ggufBytes : 0) + done;
                int pct = (int) (overall * 100 / Math.max(1, totalAll));
                downloadStatus = "Downloading " + label + " — " + pct
                        + "% (" + (overall / 1048576) + " / "
                        + (totalAll / 1048576) + " MB). Keep the app open; "
                        + "Pause keeps progress for resume.";
                runOnUiThread(() -> {
                    if (downloadStatusView != null)
                        downloadStatusView.setText(downloadStatus);
                    if (downloadBar != null) {
                        downloadBar.setVisibility(View.VISIBLE);
                        downloadBar.setProgress(pct * 10);
                    }
                });
            }
            public void onDone(String message) {
                prefs.edit()
                        .putString("hash_" + modelId, sp.ggufSha256)
                        .putString("hash_mmproj_" + modelId, sp.mmprojSha256)
                        .putString("last_download",
                                (m == null ? modelId : m.name) + " — "
                                + new SimpleDateFormat("MMM d, HH:mm",
                                        Locale.getDefault())
                                        .format(new Date())
                                + " — SHA-256 verified")
                        .apply();
                boolean activate = setActiveAfter
                        && !InstallCatalog.isHelper(modelId)
                        && modelInstalled(modelId)
                        && ModelStateLogic.isRunnable(modelId);
                if (activate) {
                    String pendingPreset = prefs.getString(
                            "pending_preset", null);
                    ModelPresets.Preset pp =
                            ModelPresets.byId(pendingPreset);
                    if (pp != null && pp.executorId.equals(modelId)) {
                        prefs.edit()
                                .putString("active_model", modelId)
                                .putString("quality_mode", pp.qualityMode)
                                .putString(ModelPresets.PREF_PRESET, pp.id)
                                .remove("pending_preset").apply();
                    } else {
                        prefs.edit().putString("active_model", modelId)
                                .putString(ModelPresets.PREF_PRESET,
                                        ModelPresets.CUSTOM).apply();
                    }
                }
                downloadingModelId = null;
                logDownload(modelId, "Downloaded + SHA-256 verified + "
                        + "installed" + (InstallCatalog.isHelper(modelId)
                                ? " (helper model, GUI model unchanged)"
                                : activate ? " and set active"
                                : " (not set active; user can Set active)"));
                downloadStatus = "✓ " + message + " "
                        + (m == null ? modelId : m.name)
                        + " installed and SHA-256 verified. It runs "
                        + "offline; other setup steps may still be "
                        + "needed (see Diagnosis).";
                runOnUiThread(() -> { toast(downloadStatus); render(true); });
            }
            public void onError(String message) {
                downloadingModelId = null;
                logDownload(modelId, message);
                downloadStatus = message;
                runOnUiThread(() -> { toast(message); render(true); });
            }
        });
    }

    private void logDownload(String modelId, String outcome) {
        try {
            LogStore.Session s = new LogStore.Session();
            s.command = "Model download (user-tapped): " + modelId;
            s.outcome = outcome;
            s.action("HTTPS download from allow-listed HuggingFace hosts",
                    "download", 0, outcome);
            if (outcome.contains("mismatch") || outcome.contains("Refused"))
                s.flag(outcome);
            logs.append(s);
            logs.purgeExpired();
        } catch (Exception ignored) {}
    }

    /** Simple (default) vs Detailed UI — see UiLogic. */
    private boolean detailed() {
        return UiLogic.isDetailed(prefs.getString(UiLogic.PREF_DETAIL, null));
    }

    /** Tappable collapsible card header (progressive disclosure). */
    private void collapsibleHeader(LinearLayout card, String title,
                                   boolean expanded, Runnable onToggle) {
        LinearLayout r = row(card, 0);
        TextView t = text(r, title, 15.5f, cText, true);
        t.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        ImageView chev = icon(R.drawable.ic_chevron, cMuted, 22);
        chev.setRotation(expanded ? 180 : 0);
        r.addView(chev);
        r.setMinimumHeight(dp(48));
        r.setContentDescription(title + (expanded ? ", expanded" : ", collapsed"));
        r.setOnClickListener(v -> onToggle.run());
    }

    /** Fixed Command/Talk/Stop panel above the nav bar (Agent tab
     *  only). Rebuilt every render so Talk label / mic level stay
     *  truthful; draft text survives via commandDraft. */
    private void buildCommandPanel() {
        if (commandPanel == null) return;
        commandPanel.removeAllViews();
        statusView = null; // rebuilt below on the Agent tab
        if (!"Agent".equals(tab) || speech == null) {
            commandPanel.setVisibility(View.GONE);
            return;
        }
        commandPanel.setVisibility(View.VISIBLE);

        // Persistent status line: first row of the fixed panel,
        // always visible (Ready / Working… / Stopped. Ready.).
        // Re-derive from the last result on every rebuild so the
        // status node can never disagree with the result card
        // (run #17: card "Stopped. Ready.", status "Ready.").
        if (resultText != null && !resultText.trim().isEmpty())
            statusText = UiLogic.statusLine(resultText);
        else
            // Fresh launch: status must reflect real setup state,
            // never a blanket "Ready" (run #34 fake OFFLINE READY).
            statusText = UiLogic.initialStatus(
                    AgentAccessibilityService.instance != null,
                    checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                            == PackageManager.PERMISSION_GRANTED,
                    modelInstalled("whisper-small-asr"),
                    activeExecutorId() != null);
        statusView = text(commandPanel, statusText, 14, cMuted, true);
        statusView.setContentDescription("Agent status");
        statusView.setSingleLine(true);
        statusView.setPadding(dp(2), 0, dp(2), dp(6));

        EditText input = new EditText(this);
        input.setHint("e.g. open Camera then tap Photo");
        input.setText(commandDraft);
        input.setSelection(input.getText().length());
        input.setTextSize(17);
        input.setTextColor(cText);
        input.setHintTextColor(cMuted);
        input.setBackground(rounded(cSurface2, cBorder, 16));
        input.setPadding(dp(14), dp(10), dp(14), dp(10));
        input.setMinHeight(dp(56));
        input.setSingleLine(true);
        // No Gboard autocorrect/suggestions mangling commands
        // (run #51 trailing stray char broke exact parsers).
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setContentDescription("Command input");
        input.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            public void onTextChanged(CharSequence s, int a, int b, int c) {
                commandDraft = s.toString();
            }
            public void afterTextChanged(Editable s) {}
        });
        commandPanel.addView(input, matchWrap(0));
        inputView = input;

        LinearLayout voiceRow = row(commandPanel, 8);
        Button mic = button(voiceRow,
                speech.isRecording() ? "Listening… tap to stop" : "🎙  Talk",
                BTN_PRIMARY, R.drawable.ic_mic, v -> startVoice(false));
        mic.setContentDescription("Talk");
        mic.setMinHeight(dp(84));
        mic.setTextSize(22);
        micButton = mic;
        LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        mp.rightMargin = dp(8);
        mic.setLayoutParams(mp);

        Button runBtn = button(voiceRow, "Run command", BTN_SECONDARY,
                R.drawable.ic_play,
                v -> runCommand(input.getText().toString()));
        runBtn.setContentDescription("Run command");
        runBtn.setMinHeight(dp(64));
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        rp.rightMargin = dp(8);
        runBtn.setLayoutParams(rp);

        Button stop = button(voiceRow, "Stop", BTN_DANGER, R.drawable.ic_stop,
                v -> hardStop());
        stop.setContentDescription("Stop");
        stop.setMinHeight(dp(64));
        stop.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        micLevelBar = new android.widget.ProgressBar(this, null,
                android.R.attr.progressBarStyleHorizontal);
        micLevelBar.setMax(1000);
        micLevelBar.setVisibility(speech.isRecording()
                ? View.VISIBLE : View.GONE);
        commandPanel.addView(micLevelBar, matchWrap(8));
        micLevelText = text(commandPanel, speech.isRecording()
                        ? "Listening… speak now, tap Talk again to stop"
                        : "", 13, cAccent, true);
        micLevelText.setPadding(0, dp(4), 0, 0);
        micLevelText.setVisibility(speech.isRecording()
                ? View.VISIBLE : View.GONE);
        if (!latencyText.isEmpty()) {
            TextView lat = text(commandPanel, latencyText, 12.5f,
                    cMuted, false);
            lat.setContentDescription("Latency");
            lat.setPadding(dp(2), dp(4), dp(2), 0);
        }
        if (pendingTranscript != null) {
            TextView heard = text(commandPanel,
                    "Heard: \"" + pendingTranscript
                    + "\" — edit above if wrong, then Run.",
                    14, cText, true);
            heard.setContentDescription("Transcript confirmation");
            heard.setPadding(dp(2), dp(8), dp(2), 0);
            LinearLayout trow = row(commandPanel, 8);
            Button runT = button(trow, "Run heard command",
                    BTN_PRIMARY, R.drawable.ic_play, v -> {
                        String cmd = commandDraft.trim().isEmpty()
                                ? pendingTranscript : commandDraft.trim();
                        pendingSource = pendingTranscriptSource;
                        pendingSttMs = pendingTranscriptSttMs;
                        pendingTranscript = null;
                        runCommand(cmd);
                        render(true);
                    });
            runT.setContentDescription("Run heard command");
            runT.setLayoutParams(new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            Button editT = button(trow, "Edit", BTN_SECONDARY, 0, v -> {
                if (inputView != null) {
                    inputView.requestFocus();
                    inputView.setSelection(inputView.getText().length());
                    android.view.inputmethod.InputMethodManager imm =
                            (android.view.inputmethod.InputMethodManager)
                            getSystemService(INPUT_METHOD_SERVICE);
                    if (imm != null) imm.showSoftInput(inputView, 0);
                }
            });
            editT.setContentDescription("Edit transcript");
            Button discardT = button(trow, "Discard", BTN_GHOST, 0, v -> {
                pendingTranscript = null;
                commandDraft = "";
                setResult("Discarded heard command. Ready.");
                render(true);
            });
            discardT.setContentDescription("Discard transcript");
        }
    }

    /** Voice transcript entry point: normalize, then auto-run safe
     *  deterministic commands instantly; unknown/gated ones wait in
     *  the fixed panel for edit/run so a misheard word never drives
     *  the phone silently. */
    private void onVoiceTranscript(String rawText, String source,
                                   long sttMs) {
        String text = SpeechLogic.normalizeVoiceCommand(rawText);
        if (text.isEmpty()) {
            setResult("Heard only filler — tap Talk and say a command.");
            return;
        }
        commandDraft = text;
        if (inputView != null) inputView.setText(text);
        hideMicMeter();
        if (SpeechLogic.needsTranscriptConfirm(text)) {
            pendingTranscript = text;
            pendingTranscriptSource = source;
            pendingTranscriptSttMs = sttMs;
            setResult("Heard: \"" + text + "\" — check it, edit if "
                    + "needed, then tap Run heard command.");
            render(true);
            return;
        }
        pendingTranscript = null;
        setResult("Heard: \"" + text + "\"");
        pendingSource = source;
        pendingSttMs = sttMs;
        runCommand(text);
    }

    // ---------------- Agent tab ----------------
    private void renderAgent() {
        boolean a11y = AgentAccessibilityService.instance != null;
        repairActiveModel();
        String active = activeExecutorId();
        ModelCatalog.Model m = active == null ? null
                : ModelCatalog.byId(active);

        sectionTitle(content, "What should I do?");
        if (detailed())
            text(content, "Type or say a command. Quick commands run instantly; "
                    + "unknown screens go to the local vision model — all on this "
                    + "phone, no internet needed.", 14, cMuted, false);


        // Result FIRST (run #40 list-notes): results were below the
        // tall Diagnosis+More cards, so users/CI could not see them.
        if (!resultText.isEmpty()) {
            LinearLayout resTop = card(content);
            text(resTop, "Result", 13, cMuted, true);
            resultView = text(resTop, resultText, 16, cText, false);
            resultView.setTextIsSelectable(true);
        } else resultView = null;

        // Self-diagnosis ALWAYS visible: why Poco differs.
        LinearLayout diag = card(content);
        text(diag, "Diagnosis v0.33", 16, cText, true);
        boolean micOk = checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED;
        long voiceBytes = LocalModelEngine.modelFile(getFilesDir(),
                "whisper-small-asr").length()
                + LocalModelEngine.mmprojFile(getFilesDir(),
                "whisper-small-asr").length();
        boolean voiceOkEarly = modelInstalled("whisper-small-asr");
        // Share/Test row directly under the title: it used to sit
        // below every Fix button, off-screen on fresh install
        // (CI run #38 "Share diagnostics visible" failure).
        LinearLayout diagRow = row(diag, 6);
        Button testBtn = button(diagRow, "Test voice", BTN_SECONDARY,
                R.drawable.ic_mic, v -> startVoice(true));
        testBtn.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button shareBtn = button(diagRow, "Share diagnostics", BTN_GHOST,
                R.drawable.ic_setup,
                v -> shareDiagnostics(a11y, micOk, voiceOkEarly,
                        voiceBytes, active));
        shareBtn.setContentDescription("Share diagnostics");
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        sp.leftMargin = dp(8);
        shareBtn.setLayoutParams(sp);
        text(diag,
                UiLogic.diagLine(a11y, "Accessibility",
                        a11y ? "ON" : "OFF — tap Fix") + "\n"
                + UiLogic.diagLine(micOk, "Microphone",
                        micOk ? "granted" : "NOT granted") + "\n"
                + UiLogic.diagLine(voiceOkEarly, "Voice model",
                        voiceOkEarly ? "installed " + (voiceBytes/1048576) + " MB"
                                : "not installed (" + (voiceBytes/1048576)
                                  + " MB partial)") + "\n"
                + UiLogic.diagLine(active != null, "Executor model",
                        active == null ? "not installed — quick commands only"
                                : m.name),
                14, cText, true);
        if (!a11y) button(diag, "Fix accessibility", BTN_PRIMARY,
                R.drawable.ic_setup, v -> startActivity(new Intent(
                        Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        if (!micOk) button(diag, "Fix microphone", BTN_PRIMARY,
                R.drawable.ic_mic, v -> requestPermissions(
                        new String[]{Manifest.permission.RECORD_AUDIO}, 1));
        boolean voiceOk = voiceOkEarly;
        if (!voiceOk) button(diag, "Fix voice — install offline voice",
                BTN_PRIMARY, R.drawable.ic_download,
                v -> confirmInstall("whisper-small-asr", false));
        if (active == null) button(diag, "Fix executor — install best model",
                BTN_SECONDARY, R.drawable.ic_download,
                v -> confirmInstall(AgentQuality.BEST_MODEL_ID, true));
        String lastErr = prefs.getString("voice_last_error", "");
        text(diag, "Last error: " + (lastErr == null || lastErr.isEmpty()
                ? "none" : lastErr), 12.5f, cMuted, false);
        button(content, showMore || detailed() ? "Less" : "More",
                BTN_GHOST, 0, v -> { showMore = !showMore; render(true); });
        if (!showMore && !detailed()) return;
        LinearLayout status = card(content);
        LinearLayout chips = new LinearLayout(this);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        status.addView(chips);
        chip(chips, a11y ? "Accessibility ON" : "Accessibility OFF",
                a11y ? (dark ? 0xFF123B2A : 0xFFDCF5E5)
                     : (dark ? 0xFF3D2A12 : 0xFFFCEBD5),
                a11y ? cGreen : cAmber,
                a11y ? R.drawable.ic_check : R.drawable.ic_warn);
        if (detailed())
            chip(chips, "Internet: model downloads only", cChipBg, cText, R.drawable.ic_lock);
        LinearLayout mr = row(status, 10);
        mr.addView(icon(R.drawable.ic_models, cAccent, 22));
        LinearLayout mcol = new LinearLayout(this);
        mcol.setOrientation(LinearLayout.VERTICAL);
        mcol.setPadding(dp(12), 0, 0, 0);
        mr.addView(mcol, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        text(mcol, m == null ? "No executor model installed" : m.name,
                15.5f, cText, true);
        text(mcol, m == null
                        ? "Quick commands work now (scroll, open app, "
                          + "flashlight, tools). Install a model below "
                          + "for full screen tasks."
                        : detailed() ? LlamaEngine.shared(this).status()
                        : "Installed · runs offline when used",
                13, cMuted, false);
        if (!a11y) {
            button(status, "Turn on accessibility control", BTN_SECONDARY,
                    R.drawable.ic_setup,
                    v -> startActivity(new Intent(
                            Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        }

        // Command/Talk/Stop are in the fixed commandPanel (see
        // buildCommandPanel), NOT here: scroll content can push
        // them below the fold. This card is examples + voice diag.
        LinearLayout cmd = card(content);
        boolean micGranted = checkSelfPermission(
                Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED;
        boolean showDiag = UiLogic.showVoiceDiag(detailed(), micGranted,
                speech.isReady());
        if (showDiag)
            text(cmd, voiceDiagSummary(), 12.5f, cMuted, false);
        LinearLayout voiceDiagRow = row(cmd, 2);
        voiceDiagRow.setVisibility(showDiag ? View.VISIBLE : View.GONE);
        Button testVoice = button(voiceDiagRow, "Test voice", BTN_GHOST,
                R.drawable.ic_mic, v -> startVoice(true));
        LinearLayout.LayoutParams tvp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        tvp.topMargin = dp(4);
        testVoice.setLayoutParams(tvp);
        Button voiceSetup = button(voiceDiagRow, "Voice setup / diagnostics",
                BTN_GHOST, R.drawable.ic_setup,
                v -> { tab = "Setup"; render(); });
        LinearLayout.LayoutParams vsp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        vsp.topMargin = dp(4);
        voiceSetup.setLayoutParams(vsp);

        String[] examples = {"open Camera", "flashlight on", "scroll down",
                "read screen", "battery", "set timer 5", "volume up", "back",
                "calculate 15% of 200", "convert 5 km to miles",
                "note that buy milk", "list notes",
                "where am i", "what can i tap", "show me where Wi-Fi is",
                "what's the cheapest item on this menu?",
                "وش أرخص شي في القائمة؟",
                "remind me in 10 minutes to stretch",
                "create routine morning: flashlight on then battery",
                "run routine morning", "doctor", "do I have WhatsApp?",
                "list my apps", "list my preferences",
                "tip 15% on 80 split 4", "flip a coin",
                "افتح الكاميرا", "شغل الكشاف", "احسب ٥ زائد ٣",
                "سجل ملاحظة شراء حليب", "ذكرني بعد ١٠ دقائق بالاجتماع"};
        LinearLayout exRow = chipRow(cmd);
        int exCount = Math.min(examples.length,
                UiLogic.exampleCount(detailed()));
        for (int i = 0; i < exCount; i++) {
            String ex = examples[i];
            TextView c = chip(exRow, ex, cChipBg, cText, 0);
            c.setMinHeight(dp(48));
            c.setOnClickListener(v -> {
                if (inputView != null) {
                    inputView.setText(ex);
                    inputView.setSelection(ex.length());
                }
            });
        }

        if (detailed()) text(cmd, "Offline tools built in: calculate …, 15% of 200, "
                + "convert 5 km to miles, 100 fahrenheit to celsius, "
                + "tip/split, average of …, word count …, days between "
                + "2026-12-20 and 2027-01-01, bmi 70 kg 175 cm, "
                + "255 in hex, flip a coin. Notes: \u201cnote that \u2026\u201d, "
                + "\u201clist notes\u201d, \u201csearch notes for \u2026\u201d, "
                + "\u201cremind me in 10 minutes to \u2026\u201d — encrypted on "
                + "this phone, never in Logs. Routines: \u201ccreate routine "
                + "morning: flashlight on then battery\u201d, then \u201crun "
                + "routine morning\u201d — safe steps only, encrypted. "
                + "Teach mode: \u201cshow me where NFC is\u201d circles "
                + "it without tapping; \u201cclear highlight\u201d "
                + "removes the ring. "
                + "No model or internet needed.",
                12.5f, cMuted, false).setPadding(0, dp(10), 0, 0);

        if (active == null)
            installCard(content, AgentQuality.BEST_MODEL_ID,
                    "Install the best model");
        if (!modelInstalled("whisper-small-asr"))
            installCard(content, "whisper-small-asr",
                    "Install offline voice (Arabic + English)");

        if (!detailed()) return;
        LinearLayout help = card(content);
        collapsibleHeader(help, "Tips", showTips,
                () -> { showTips = !showTips; render(true); });
        if (showTips)
            text(help, "• Chain steps with “then”: open Settings then tap Wi-Fi\n"
                    + "• Send / post / call / pay / delete / share always need your "
                    + "two confirmations first\n"
                    + "• Banking, payment, password and OTP apps are hard-denied\n"
                    + "• Everything done is recorded only in the Logs tab — never "
                    + "popped up here", 13.5f, cMuted, false)
                    .setPadding(0, dp(8), 0, 0);
    }

    /** Live voice diagnostics — the honest answer to "why does voice not
     *  work?", shown in Agent + Setup. Never assumes; checks permission,
     *  imported ASR files, native lib, Android recognizer availability,
     *  and the last recorded voice error. */
    private void shareDiagnostics(boolean a11y, boolean micOk,
            boolean voiceOk, long voiceBytes, String active) {
        String txt = "Local Agent v0.33 diagnostics\n"
            + "Accessibility: " + (a11y ? "ON" : "OFF") + "\n"
            + "Microphone: " + (micOk ? "granted" : "not granted") + "\n"
            + "Voice model: " + (voiceOk ? "installed " : "not installed ")
            + (voiceBytes/1048576) + " MB\n"
            + "Executor: " + (active == null ? "none" : active) + "\n"
            + "Speech: " + speech.status() + "\n"
            + "Last voice error: " + prefs.getString("voice_last_error","none")
            + "\nStatus: " + statusText;
        Intent i = new Intent(Intent.ACTION_SEND);
        i.setType("text/plain");
        i.putExtra(Intent.EXTRA_TEXT, txt);
        startActivity(Intent.createChooser(i, "Share diagnostics"));
    }

    private String voiceDiagSummary() {
        boolean mic = checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED;
        StringBuilder b = new StringBuilder("Voice: ");
        b.append(mic ? "microphone granted" : "microphone NOT granted");
        b.append(" · Qwen3-ASR ");
        if (speech.isReady()) b.append("imported and ready (fully in-app)");
        else if (!speech.nativeOk()) b.append("unavailable (native engine missing)");
        else b.append("not imported (GGUF ")
                .append(speech.ggufImported() ? "✓" : "✗")
                .append(", mmproj ")
                .append(speech.mmprojImported() ? "✓" : "✗").append(")");
        b.append(" · ").append(Stt.diagnostics(this).describe());
        b.append(" Language: ").append(speech.language())
                .append(" (Setup). Push-to-talk only, no wake word.");
        return b.toString();
    }

    private String voiceDiagDetail() {
        boolean mic = checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED;
        StringBuilder b = new StringBuilder();
        b.append(mic ? "✓ Microphone permission: granted"
                     : "✗ Microphone permission: NOT granted — tap "
                       + "“Grant microphone” above; voice cannot work "
                       + "without it.").append("\n");
        b.append(speech.ggufImported()
                ? "✓ Qwen3-ASR GGUF: imported"
                : "✗ Qwen3-ASR GGUF: not imported "
                  + "(Qwen3-ASR-0.6B-Q8_0.gguf, 805 MB; lighter "
                  + "Q4_K_M 484 MB)").append("\n");
        b.append(speech.mmprojImported()
                ? "✓ Qwen3-ASR mmproj: installed"
                : "✗ Qwen3-ASR mmproj: not imported "
                  + "(mmproj-Qwen3-ASR-0.6B-Q8_0.gguf, 214 MB)").append("\n");
        b.append(speech.nativeOk()
                ? "✓ Native llama.cpp engine: present"
                : "✗ Native llama.cpp engine: missing in this APK").append("\n");
        Stt.Diagnostics d = Stt.diagnostics(this);
        b.append(d.onDeviceAvailable
                ? "✓ Android on-device recognizer: available (fallback)"
                : "✗ " + d.describe()).append("\n");
        if (!speech.isReady() && !d.onDeviceAvailable)
            b.append("→ Voice will NOT work until offline voice is installed. ")
             .append(SpeechLogic.ASR_INSTALL_HELP).append("\n");
        String lastErr = prefs.getString("voice_last_error", "");
        long lastErrMs = prefs.getLong("voice_last_error_ms", 0);
        if (lastErr != null && !lastErr.isEmpty())
            b.append("Last voice error")
             .append(lastErrMs > 0 ? " (" + new SimpleDateFormat(
                     "MMM d, HH:mm", Locale.getDefault())
                     .format(new Date(lastErrMs)) + ")" : "")
             .append(": ").append(lastErr);
        else b.append("Last voice error: none recorded.");
        return b.toString();
    }

    private void saveVoiceError(String msg) {
        prefs.edit().putString("voice_last_error", msg)
                .putLong("voice_last_error_ms", System.currentTimeMillis())
                .apply();
    }

    @Override public void onRequestPermissionsResult(int requestCode,
            String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != 1) return;
        boolean granted = grantResults.length > 0
                && grantResults[0] == PackageManager.PERMISSION_GRANTED;
        if (granted) {
            setResult("Microphone granted. " + (pendingVoiceAfterPermission
                    ? "Listening…" : "Tap Push to talk to speak a command."));
            if (pendingVoiceAfterPermission) {
                boolean testOnly = pendingVoiceTestOnly;
                pendingVoiceAfterPermission = false;
                pendingVoiceTestOnly = false;
                tab = "Agent";
                render();
                content.post(() -> startVoice(testOnly));
            } else {
                render();
            }
        } else {
            pendingVoiceAfterPermission = false;
            pendingVoiceTestOnly = false;
            String msg = "Microphone permission denied — voice cannot work. "
                    + "Grant it in Setup step 2, or Android Settings → "
                    + "Apps → Local Agent → Permissions → Microphone → Allow. "
                    + "Typing commands still works fully offline.";
            saveVoiceError(msg);
            if (!"Agent".equals(tab)) tab = "Agent";
            resultText = msg;
            lastResultText = msg;
            render();
        }
    }

    /** Push-to-talk. testOnly=true only shows what was heard (Setup/Agent
     *  "Test voice") and never executes a command. Every failure lands in
     *  the Result card + saved diagnostics — never silent. */
    private void startVoice(boolean testOnly) {
        if (tts != null && tts.isSpeaking()) tts.stop(); // tap barge-in
        if (!"Agent".equals(tab)) { tab = "Agent"; render(); }
        if (resultView == null) { resultText = "Listening…";
            lastResultText = resultText; render(); }
        final EditText input = inputView;
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            pendingVoiceAfterPermission = true;
            pendingVoiceTestOnly = testOnly;
            setResult("Microphone permission needed for voice — Android "
                    + "will ask now. Allow it and listening starts "
                    + "automatically.");
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 1);
            return;
        }
        if (speech.isRecording()) { speech.stopRecording(); return; }
        levelSmoother.reset();
        if (speech.isTranscribing()) {
            setResult("Still transcribing your last voice command… "
                    + "tap Stop to reset voice if it is stuck.");
            return;
        }
        try {
            if (speech.isReady()) {
                // In-app Qwen3-ASR: audio never leaves the app/process.
                setResult("Listening… speak now, tap Push to talk again "
                        + "to stop (on-device Qwen3-ASR).");
                if (micButton != null)
                    micButton.setText("Listening… tap to stop");
                final long vgen = speech.sessionGen();
                taskWatchdog.postDelayed(() -> {
                    if (speech.isTranscribing()) {
                        speech.cancel(); hideMicMeter();
                        String m = "Voice timed out transcribing (45s) and was reset. "
                            + "Tap Talk and try a short command, or type it.";
                        saveVoiceError(m); setResult(m); render(true);
                    }
                }, 45_000);
                speech.listen(new SpeechEngine.Callback() {
                    public void onLevel(double rms, long elapsedMs) {
                        runOnUiThread(() -> {
                            double smooth = levelSmoother.feed(rms);
                            if (micLevelBar != null) {
                                micLevelBar.setVisibility(View.VISIBLE);
                                micLevelBar.setProgress(
                                        SpeechLogic.levelPercent(smooth));
                            }
                            if (micLevelText != null) {
                                micLevelText.setVisibility(View.VISIBLE);
                                micLevelText.setText(
                                        (levelSmoother.heardSpeech
                                            ? "\u25cf hearing you "
                                            : "Listening… ")
                                        + SpeechLogic.levelBars(smooth)
                                        + " " + (elapsedMs / 1000) + "s"
                                        + (!levelSmoother.heardSpeech
                                                && elapsedMs > 2000
                                            ? " (very quiet — speak closer)"
                                            : ""));
                            }
                        });
                    }
                    public void onText(String text, String source) {
                        runOnUiThread(() -> {
                            commandDraft = text;
                            if (input != null) input.setText(text);
                            hideMicMeter();
                            if (testOnly) {
                                setResult("Voice test heard: \"" + text
                                        + "\" — voice works. Nothing was "
                                        + "executed (test only). ["
                                        + speech.lastDiagnostics() + "]");
                                return;
                            }
                            onVoiceTranscript(text, source,
                                    speech.lastTranscribeMs());
                        });
                    }
                    public void onError(String msg) {
                        saveVoiceError(msg);
                        runOnUiThread(() -> {
                            hideMicMeter();
                            // One automatic fallback to Android's
                            // on-device recognizer, reporting both.
                            if (Stt.diagnostics(MainActivity.this)
                                    .onDeviceAvailable) {
                                setResult("In-app ASR: " + msg
                                        + "\nTrying Android on-device "
                                        + "recognizer once — speak again…");
                                fallbackVoice(testOnly, input, msg);
                            } else {
                                setResult("Voice error: " + msg);
                            }
                        });
                    }
                    public void onStatus(String msg) {
                        runOnUiThread(() -> setResult(msg));
                    }
                });
            } else {
                Stt.Diagnostics d = Stt.diagnostics(this);
                if (!d.onDeviceAvailable) {
                    String msg = "Voice needs the offline speech model "
                            + "on this phone (no Android on-device "
                            + "recognizer). One tap installs it; typing "
                            + "and quick commands work meanwhile.";
                    saveVoiceError(msg);
                    setResult(msg);
                    // Inline install offer — never a dead end.
                    if (downloader.isRunning())
                        toast("A download is already running — voice "
                                + "install can start when it finishes. "
                                + "Commands still work.");
                    else confirmInstall("whisper-small-asr", false);
                    return;
                }
                setResult("Speech model not imported — using Android "
                        + "on-device recognizer. Listening… speak now.");
                new Stt.AndroidOnDevice(this).listen(new Stt.Callback() {
                    public void onText(String text) {
                        commandDraft = text;
                        if (input != null) input.setText(text);
                        if (testOnly) {
                            setResult("Voice test heard: \"" + text
                                    + "\" — voice works. Nothing was "
                                    + "executed (test only).");
                            return;
                        }
                        onVoiceTranscript(text,
                                "voice:android-ondevice", -1);
                    }
                    public void onError(String msg) {
                        saveVoiceError(msg);
                        setResult("Voice error: " + msg);
                    }
                });
            }
        } catch (Exception e) {
            String msg = "Voice failed to start: " + e.getMessage() + ". "
                    + voiceDiagSummary();
            saveVoiceError(msg);
            setResult(msg);
        }
    }

    private void hideMicMeter() {
        if (micLevelBar != null) micLevelBar.setVisibility(View.GONE);
        if (micLevelText != null) micLevelText.setText("");
        if (micButton != null) micButton.setText("Push to talk");
    }

    /** Single fallback attempt with Android on-device recognizer after
     *  in-app ASR heard nothing; both outcomes are reported. */
    private void fallbackVoice(boolean testOnly, EditText input,
                               String asrError) {
        new Stt.AndroidOnDevice(this).listen(new Stt.Callback() {
            public void onText(String text) {
                commandDraft = text;
                if (input != null) input.setText(text);
                if (testOnly) {
                    setResult("Voice test: in-app ASR failed (" + asrError
                            + ") but Android recognizer heard: \"" + text
                            + "\". Nothing executed (test only).");
                    return;
                }
                onVoiceTranscript(text,
                        "voice:android-ondevice-fallback", -1);
            }
            public void onError(String msg) {
                saveVoiceError("ASR: " + asrError + " | fallback: " + msg);
                setResult("Voice error: in-app ASR — " + asrError
                        + "\nAndroid fallback — " + msg);
            }
        });
    }

    /** Stop = immediate hard reset. Clears task state NOW (never
     *  waits for a wedged worker), cancels the worker generation so
     *  it cannot act later, stops speech. Ready for a new command
     *  the instant it is tapped. */
    private void hardStop() {
        boolean was = taskState.forceStop();
        // Status FIRST, before any cancel that could block or throw:
        // Stop must visibly clear "Working…" to "Stopped. Ready."
        // the instant it is tapped, even if a worker is wedged.
        final String stopped = was
                ? "Stopped. Ready. Give me a command."
                : "Nothing was running. Ready. Give me a command.";
        final long seq = ++statusSeq;
        setResult(stopped);
        try { AgentEngine.cancelCurrent(); } catch (Exception ignored) { }
        try { if (tts != null) tts.stop(); } catch (Exception ignored) { }
        try {
            if (speech != null) speech.cancel();
        } catch (Exception ignored) { }
        try { hideMicMeter(); } catch (Exception ignored) { }
        // Re-assert after already-queued UI callbacks drain: a late
        // progress/voice-status runnable posted before the tap must
        // not repaint "Working…" over the stopped state. A newer
        // command bumps statusSeq and wins instead.
        if (content != null) content.post(() -> {
            if (seq == statusSeq && !taskState.isRunning())
                setResult(stopped);
        });
    }

    private void scheduleTaskWatchdog(long gen) {
        taskWatchdog.postDelayed(() -> {
            if (!taskState.isCurrent(gen)) return;
            if (taskState.watchdog(System.currentTimeMillis())) {
                AgentEngine.cancelCurrent();
                setResult("That task got stuck and was reset. "
                        + "Ready — try the command again.");
            } else if (taskState.isRunning()) {
                scheduleTaskWatchdog(gen);
            }
        }, 15_000);
    }

    /** Hide the IME ourselves on Run. The app never did, so the
     *  keyboard stayed up over the result and any BACK meant to
     *  dismiss it (user or CI) raced the async result render:
     *  focus cleared by the render, IME already hiding, BACK
     *  landed on the activity and exited to the launcher --
     *  consistently after "list notes" (long result -> render ->
     *  scroll-to-top). Hiding here makes IME state deterministic
     *  before execution; no BACK is ever needed to see results. */
    private void hideKeyboard() {
        try {
            android.view.inputmethod.InputMethodManager imm =
                    (android.view.inputmethod.InputMethodManager)
                    getSystemService(INPUT_METHOD_SERVICE);
            View focus = getCurrentFocus();
            if (imm != null && focus != null)
                imm.hideSoftInputFromWindow(focus.getWindowToken(), 0);
            if (inputView != null) inputView.clearFocus();
        } catch (Throwable ignored) { }
    }

    private void runCommand(String command) {
        if (command == null || command.trim().isEmpty()) return;
        // Clear the draft once accepted: a leftover draft merges
        // with the next typed command (run #51). The command text
        // itself is already captured by the caller/dialog.
        commandDraft = "";
        if (inputView != null) inputView.setText("");
        hideKeyboard();
        // Barge-in: while a task runs, "stop" (EN/AR) hard-resets it
        // and any other real command REPLACES it immediately — the
        // old worker generation is cancelled and the new command
        // runs now through the full gate below; it never queues
        // behind a possibly-wedged worker. Filler never interrupts.
        // Voice can never confirm: confirmations stay dialog-only.
        // A download in progress never blocks commands.
        if (taskState.isRunning()) {
            // Watchdog first: a wedged task must not block anything.
            if (taskState.watchdog(System.currentTimeMillis()))
                AgentEngine.cancelCurrent();
            else {
                NarrationLogic.BargeIn b = NarrationLogic.classify(command);
                if (b == NarrationLogic.BargeIn.IGNORE) return;
                if (b == NarrationLogic.BargeIn.STOP) {
                    hardStop();
                    return;
                }
                taskState.forceStop();
                AgentEngine.cancelCurrent();
                if (tts != null) tts.stop();
                // fall through: run the new command NOW
            }
        }
        if (tts != null && tts.isSpeaking()
                && NarrationLogic.classify(command)
                        == NarrationLogic.BargeIn.STOP) {
            tts.stop();
            setResult("Stopped speaking.");
            return;
        }
        String pkg = AgentAccessibilityService.instance == null ? ""
                : AgentAccessibilityService.instance.currentPackage;
        // Per-step gate: device actions (flashlight/volume/battery/time/
        // timer) and open-app/back/home are never blocked by the
        // foreground app — commands are typed while Local Agent itself
        // is in the foreground. Only screen-operating steps inherit a
        // hard-denied foreground app.
        if (AgentAccessibilityService.instance == null
                && !UiLogic.worksWithoutAccessibility(command)) {
            setResult("Accessibility is OFF, so I cannot tap/scroll/read "
                    + "other apps yet. Tap Fix accessibility in the "
                    + "diagnosis card above, enable Local Agent, then "
                    + "retry. Open app, flashlight, calculator, notes "
                    + "and doctor still work without it.");
            render(true);
            return;
        }
        int req = ConfirmGate.requiredForCommand(command, pkg,
                prefs.getBoolean("strict_mode", false));
        if (req < 0) {
            String why = Safety.sensitiveReason(pkg);
            setResult("Blocked: " + (why == null
                    ? "this command would operate a hard-denied app"
                    : why + ", so the agent won't operate or read its screen")
                    + ". Nothing executed. Device actions (flashlight, "
                    + "volume, battery, time) and back/home still work.");
            return;
        }
        if (req == 0) { exec(command, 0); return; }
        String summary = "Exact action: \"" + Redactor.redact(command) + "\""
                + "\nTarget app: " + (pkg.isEmpty() ? "(current screen)" : pkg)
                + "\nSource: " + pendingSource
                + "\nConsequence: " + ConfirmGate.consequence(command);
        twoStepConfirm(summary, req, given -> {
            if (ConfirmGate.canExecute(req, given)) exec(command, given);
            else setResult("Cancelled — nothing was executed.");
        });
    }

    /** Two-step confirmation: dialog 1 (review) -> dialog 2 (explicit final
     *  confirm, button enabled after 2s delay, delay shown). 30s timeout =
     *  cancel. Callback receives confirmations given (0, 1, or 2). */
    interface ConfirmCallback { void done(int given); }

    private Dialog confirmDialog(String title, String summary,
                                 String positiveLabel, boolean danger,
                                 int delaySec, ConfirmCallback cb,
                                 int givenOnPositive, int givenOnCancel) {
        Dialog d = new Dialog(this);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(rounded(cSurface, cBorder, 24));
        box.setPadding(dp(22), dp(20), dp(22), dp(18));
        LinearLayout hr = row(box, 0);
        FrameLayout badge = new FrameLayout(this);
        badge.setBackground(rounded(dark ? 0xFF3D2A12 : 0xFFFCEBD5, 0, 999));
        ImageView iv = icon(R.drawable.ic_warn, cAmber, 24);
        FrameLayout.LayoutParams ip = new FrameLayout.LayoutParams(dp(24), dp(24));
        ip.gravity = Gravity.CENTER;
        badge.addView(iv, ip);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(dp(46), dp(46));
        bp.rightMargin = dp(12);
        hr.addView(badge, bp);
        text(hr, title, 18, cText, true);
        TextView msg = text(box, summary, 14.5f, cMuted, false);
        msg.setPadding(0, dp(14), 0, 0);
        msg.setTextIsSelectable(true);
        boolean[] answered = {false};
        Button pos = button(box, positiveLabel,
                danger ? BTN_DANGER : BTN_PRIMARY, 0, v -> {
                    if (answered[0]) return;
                    answered[0] = true;
                    d.dismiss();
                    cb.done(givenOnPositive);
                });
        button(box, "Cancel — do nothing", BTN_GHOST, 0, v -> {
            if (answered[0]) return;
            answered[0] = true;
            d.dismiss();
            cb.done(givenOnCancel);
        });
        d.setContentView(box);
        d.setCancelable(true);
        d.setOnCancelListener(x -> {
            if (answered[0]) return;
            answered[0] = true;
            cb.done(givenOnCancel);
        });
        if (d.getWindow() != null) {
            d.getWindow().setBackgroundDrawable(
                    new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
            d.getWindow().setLayout(
                    (int) (getResources().getDisplayMetrics().widthPixels * 0.92),
                    ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        d.show();
        if (delaySec > 0) {
            pos.setEnabled(false);
            pos.setAlpha(0.45f);
            Handler h = new Handler(getMainLooper());
            for (int i = delaySec; i >= 1; i--) {
                final int left = i;
                h.postDelayed(() -> {
                    if (d.isShowing() && !answered[0])
                        pos.setText(positiveLabel + " (" + left + "s)");
                }, (delaySec - i) * 1000L);
            }
            h.postDelayed(() -> {
                if (d.isShowing() && !answered[0]) {
                    pos.setEnabled(true);
                    pos.setAlpha(1f);
                    pos.setText(positiveLabel);
                }
            }, delaySec * 1000L);
        }
        // 30s timeout = cancel.
        new Handler(getMainLooper()).postDelayed(() -> {
            if (d.isShowing() && !answered[0]) {
                answered[0] = true;
                d.dismiss();
                cb.done(givenOnCancel);
            }
        }, 30_000);
        return d;
    }

    private void twoStepConfirm(String summary, int required, ConfirmCallback cb) {
        if (required <= 1) {
            confirmDialog("Confirm action", summary, "Confirm once",
                    false, 0, cb, 1, 0);
            return;
        }
        confirmDialog("Risky action — step 1 of 2",
                summary + "\n\nThis needs a SECOND confirmation. "
                        + "Nothing executes yet.",
                "I understand — continue", false, 0,
                given -> {
                    if (given == 0) { cb.done(0); return; }
                    confirmDialog("Final confirmation — step 2 of 2",
                            summary + "\n\nTap CONFIRM to execute exactly "
                                    + "this, once. Cancel = nothing happens.",
                            "CONFIRM — execute", true, 2, cb, 2, 1);
                }, 1, 0);
    }

    /** Blocking confirmer for model actions (agent thread -> UI dialogs). */
    private AgentEngine.Confirmer modelConfirmer() {
        return (summary, required) -> {
            java.util.concurrent.CountDownLatch latch =
                    new java.util.concurrent.CountDownLatch(1);
            int[] given = {0};
            runOnUiThread(() -> twoStepConfirm(summary, required, g -> {
                given[0] = g; latch.countDown();
            }));
            try {
                if (!latch.await(70, java.util.concurrent.TimeUnit.SECONDS))
                    return 0; // timeout = cancel = blocked
            } catch (InterruptedException e) { return 0; }
            return given[0];
        };
    }

    private void exec(String command, int confirmations) {
        // Duplicate-tap guard: an identical command re-fired within
        // 1.5s (double tap / re-render click) must not execute twice
        // — that duplicated saved notes in CI run #38.
        long nowMs = System.currentTimeMillis();
        if (command.equals(lastExecCommand) && nowMs - lastExecMs < 1500)
            return;
        lastExecCommand = command; lastExecMs = nowMs;
        statusSeq++; // supersedes any queued stopped-status re-assert
        setResult("Working…");
        if (!"Agent".equals(tab)) { tab = "Agent"; render(); setResult("Working…"); }
        String src = pendingSource; pendingSource = "typed";
        long sttMs = pendingSttMs; pendingSttMs = -1;
        final long execStartMs = System.currentTimeMillis();
        repairActiveModel();
        AgentEngine engine = new AgentEngine(this);
        engine.setConfirmer(modelConfirmer());
        final long gen = taskState.begin(command,
                System.currentTimeMillis());
        scheduleTaskWatchdog(gen);
        NarrationLogic.Throttle throttle = new NarrationLogic.Throttle();
        engine.setProgress((phase, msg) -> runOnUiThread(() -> {
            if (!taskState.isCurrent(gen)) return;
            taskState.progress(gen, System.currentTimeMillis());
            if (throttle.shouldShow(msg)) setResult(msg);
            if (prefs.getBoolean("narration_enabled", true)
                    && throttle.shouldSpeak(phase, msg,
                            System.currentTimeMillis()))
                speak(msg);
        }));
        engine.run(command, confirmations, src, sttMs,
                r -> runOnUiThread(() -> {
                    // Stale worker (stopped/replaced): ignore entirely.
                    if (!taskState.finish(gen)) return;
                    boolean hadCard = resultView != null;
                    latencyText = SpeechLogic.latencyLine(sttMs,
                            System.currentTimeMillis() - execStartMs);
                    setResult(r);
                    speak(r);
                    if (!hadCard && "Agent".equals(tab)) render();
                    else buildCommandPanel(); // show latency line
                }));
    }

    // ---------------- Models tab ----------------
    private LinearLayout modelListBox;

    private void renderModels() {
        sectionTitle(content, "Models");
        if (detailed())
            text(content, "Balanced speed + intelligence first (0.8–4.5B). "
                    + "Heavy 8B+ models are collapsed at the bottom.", 14, cMuted, false);
        if (!modelInstalled(AgentQuality.BEST_MODEL_ID))
            installCard(content, AgentQuality.BEST_MODEL_ID,
                    "Install the best model — one tap");

        // One-tap presets (executor + quality). A preset NEVER
        // activates an uninstalled executor (that was the "ACTIVE but
        // not installed" bug): installed = apply now; not installed =
        // one-tap install prompt, preset applies after verification.
        // Transcriber (Qwen3-ASR) is a separate role, untouched.
        LinearLayout presetCard = card(content);
        text(presetCard, "Model presets — one tap", 16, cText, true);
        repairActiveModel();
        String activeId = activeExecutorId();
        String quality = prefs.getString("quality_mode", "best");
        ModelPresets.Preset current = ModelPresets.matching(activeId, quality);
        text(presetCard, detailed()
                ? "Current: " + (current == null
                        ? "Custom (" + activeId + ", " + quality + ")"
                        : current.label)
                  + ". Voice transcriber stays Qwen3-ASR-0.6B (hears only); "
                  + "the preset picks the executor that runs tasks."
                : "Current: " + (activeId == null
                        ? "none installed yet"
                        : current == null ? "Custom" : current.label),
                13, cMuted, false).setPadding(0, dp(8), 0, 0);
        for (ModelPresets.Preset preset : ModelPresets.PRESETS) {
            boolean sel = preset == current;
            boolean presetInstalled = modelInstalled(preset.executorId);
            button(presetCard, (sel ? "✓ " : "") + preset.label
                            + (presetInstalled ? "" : " — install"),
                    sel ? BTN_PRIMARY : BTN_SECONDARY, R.drawable.ic_models,
                    v -> {
                        if (modelInstalled(preset.executorId)) {
                            prefs.edit()
                                    .putString("active_model",
                                            preset.executorId)
                                    .putString("quality_mode",
                                            preset.qualityMode)
                                    .putString(ModelPresets.PREF_PRESET,
                                            preset.id)
                                    .apply();
                            LlamaEngine.invalidateShared();
                            toast(preset.label + " applied.");
                            render();
                        } else if (downloader.isRunning()) {
                            toast("A download is already running — "
                                    + "commands still work. Apply this "
                                    + "preset when it finishes, or pause/"
                                    + "cancel it above.");
                        } else {
                            // Keep current executor running; preset
                            // applies automatically after install.
                            prefs.edit().putString("pending_preset",
                                    preset.id).apply();
                            confirmInstall(preset.executorId, true);
                        }
                    });
            if (detailed())
                text(presetCard, preset.summary, 12.5f, cMuted, false)
                        .setPadding(0, dp(4), 0, 0);
        }

        LinearLayout searchCard = card(content);
        LinearLayout sr = row(searchCard, 0);
        sr.addView(icon(R.drawable.ic_search, cMuted, 22));
        EditText search = new EditText(this);
        search.setHint("Search models, roles, families…");
        search.setText(modelQuery);
        search.setTextSize(15.5f);
        search.setTextColor(cText);
        search.setHintTextColor(cMuted);
        search.setBackground(rounded(cSurface2, cBorder, 14));
        search.setPadding(dp(14), dp(10), dp(14), dp(10));
        search.setMinHeight(dp(52));
        search.setSingleLine(true);
        search.setContentDescription("Search models");
        LinearLayout.LayoutParams sep = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        sep.leftMargin = dp(10);
        sr.addView(search, sep);
        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            public void onTextChanged(CharSequence s, int a, int b, int c) {
                modelQuery = s.toString();
                rebuildModelList();
            }
            public void afterTextChanged(Editable s) {}
        });
        text(searchCard, "Sort by", 13, cMuted, true).setPadding(0, dp(14), 0, 0);
        segmented(searchCard,
                new String[]{"Balanced", "Fastest", "Smartest", "Lightest",
                        "Grounding", "Arabic", "Clean-license"},
                sortMode, o -> { sortMode = o; render(); });

        // Category best-three, compact (Detailed only; rank badges on
        // cards carry the same info in Detailed, Simple stays clean)
        if (detailed()) {
        LinearLayout catCard = card(content);
        text(catCard, "Best three by category", 16, cText, true);
        text(catCard, "Balanced pool · publisher-reported scores", 12.5f,
                cMuted, false);
        String[] cats = {"Overall balance", "GUI intelligence", "Speed",
                "Lowest hardware", "Grounding", "General intelligence",
                "Voice / audio", "Arabic", "Clean license"};
        segmented(catCard, cats, category, o -> { category = o; render(); });
        List<String> top = categoryTop3(category);
        for (int i = 0; i < top.size(); i++) {
            LinearLayout r = row(catCard, 10);
            TextView medal = new TextView(this);
            medal.setText(String.valueOf(i + 1));
            medal.setTextColor(i == 0 ? cOnAccent : cText);
            medal.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            medal.setGravity(Gravity.CENTER);
            medal.setBackground(rounded(i == 0 ? cAccent : cChipBg, 0, 999));
            LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(dp(30), dp(30));
            mp.rightMargin = dp(12);
            r.addView(medal, mp);
            text(r, top.get(i), 14.5f, cText, i == 0);
        }
        }

        LinearLayout info = card(content);
        LinearLayout ir = row(info, 0);
        ir.addView(icon(R.drawable.ic_lock, cAccent, 20));
        TextView it = text(ir, "How downloads & numbers work", 15, cText, true);
        it.setPadding(dp(10), 0, 0, 0);
        LinearLayout.LayoutParams itp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        it.setLayoutParams(itp);
        ImageView chev = icon(R.drawable.ic_chevron, cMuted, 22);
        chev.setRotation(showModelInfo ? 180 : 0);
        ir.addView(chev);
        ir.setMinimumHeight(dp(48));
        ir.setOnClickListener(v -> { showModelInfo = !showModelInfo; render(true); });
        if (showModelInfo) {
            text(info, "One-tap Install downloads in-app over HTTPS from "
                    + "allow-listed HuggingFace hosts only, started by your "
                    + "tap, SHA-256 verified against pinned hashes (mismatch "
                    + "= deleted). That is the app's ONLY internet use; "
                    + "afterwards everything works in airplane mode. Manual "
                    + "browser download + Import remains available for every "
                    + "model.\n\n"
                    + "INTELLIGENCE = publisher-reported server benchmark "
                    + "(AndroidWorld % for GUI agents; MMMU-Pro for general "
                    + "VLMs — NOT comparable across benchmarks). SPEED = "
                    + "estimate unless a device is named; nothing is "
                    + "device-measured yet. HARDWARE = download / resident RAM / "
                    + "thermal tier.\n\n"
                    + "Balance formula (transparent, shown per card): "
                    + "0.5×Intelligence(AndroidWorld %, 0 if N/A) + "
                    + "0.3×SpeedScore((6-speedRank)/5×100) + "
                    + "0.2×LightScore(max(0,100-RAM_GB×12)). License-gated / "
                    + "contaminated models can rank high on numbers but carry "
                    + "their warning badges — balance is not a shipping "
                    + "recommendation.", 13.5f, cMuted, false)
                    .setPadding(0, dp(10), 0, 0);
        }

        modelListBox = new LinearLayout(this);
        modelListBox.setOrientation(LinearLayout.VERTICAL);
        content.addView(modelListBox);
        rebuildModelList();

        if (detailed()) {
        LinearLayout ex = card(content);
        text(ex, "Excluded, with reasons", 15, cText, true);
        text(ex, "Qwen-UI-Agent (no weights) · UI-TARS-2 (closed 230B) · "
                + "Holo4 (too big / CC-BY-NC) · BlueLM-GUI (not open) · "
                + "UI-Venus-2-9B (license pending) · Ferret-UI (research-only) "
                + "· Moondream3 (BSL-1.1).", 13, cMuted, false)
                .setPadding(0, dp(8), 0, 0);
        }
    }

    private List<String> categoryTop3(String cat) {
        List<ModelCatalog.Model> pool = new ArrayList<>();
        for (ModelCatalog.Model x : ModelCatalog.MODELS) if (x.balanced) pool.add(x);
        switch (cat) {
            case "GUI intelligence": return splitTop(topNames(pool, "intel"));
            case "Speed": return splitTop(topNames(pool, "speed"));
            case "Lowest hardware": return splitTop(topNames(pool, "light"));
            case "Grounding":
                return java.util.Arrays.asList("Deixis-0.8B", "Manina-4B-HD", "GoClick-L");
            case "General intelligence":
                return java.util.Arrays.asList(
                        "Gemma 4 E4B (MMMU-Pro 52.6)",
                        "Gemma 4 E2B (44.2)",
                        "Qwen3.5-4B (no MMMU headline in catalog data)");
            case "Voice / audio":
                return java.util.Arrays.asList(
                        "Qwen3-ASR-0.6B (in-app STT, Arabic+EN)",
                        "Gemma 4 E2B", "Gemma 4 E4B");
            case "Arabic":
                return java.util.Arrays.asList(
                        "Qwen3.5-4B (201 langs)", "Gemma 4 E4B", "Gemma 4 E2B");
            case "Clean license":
                return java.util.Arrays.asList(
                        "Holo3.1-4B (Apache)", "GUI-Owl-1.5-4B (MIT)",
                        "GUI-Owl-1.5-2B (MIT)");
            default: return splitTop(topNames(pool, "balance"));
        }
    }

    private List<String> splitTop(String s) {
        List<String> out = new ArrayList<>();
        for (String part : s.split(", #")) {
            String p = part.replaceFirst("^#\\d+ ", "").trim();
            if (!p.isEmpty()) out.add(p);
        }
        return out;
    }

    private Comparator<ModelCatalog.Model> modelComparator() {
        switch (sortMode) {
            case "Fastest": return Comparator.comparingInt(m -> m.speedRank);
            case "Smartest": return Comparator.comparingDouble(
                    (ModelCatalog.Model m) -> -m.intelNum);
            case "Lightest": return Comparator.comparingDouble(m -> m.ramNum);
            case "Grounding": return Comparator.comparingInt(
                    m -> rankIn(GROUNDING_TOP, m.id));
            case "Arabic": return Comparator.comparingInt(
                    m -> rankIn(ARABIC_TOP, m.id));
            case "Clean-license": return Comparator.comparingInt(
                    m -> rankIn(CLEAN_TOP, m.id));
            default: return Comparator.comparingDouble(
                    (ModelCatalog.Model m) -> -balanceScore(m));
        }
    }

    private boolean matchesQuery(ModelCatalog.Model m) {
        if (modelQuery.trim().isEmpty()) return true;
        String q = modelQuery.trim().toLowerCase(Locale.ROOT);
        return (m.name + " " + m.role + " " + baseFamily(m) + " " + m.badge
                + " " + m.license).toLowerCase(Locale.ROOT).contains(q);
    }

    private void rebuildModelList() {
        if (modelListBox == null) return;
        modelListBox.removeAllViews();
        List<ModelCatalog.Model> balanced = new ArrayList<>();
        List<ModelCatalog.Model> heavy = new ArrayList<>();
        for (ModelCatalog.Model m : ModelCatalog.MODELS) {
            if (!matchesQuery(m)) continue;
            (m.balanced ? balanced : heavy).add(m);
        }
        Comparator<ModelCatalog.Model> cmp = modelComparator();
        balanced.sort(cmp);
        heavy.sort(cmp);

        TextView h = text(modelListBox,
                "Balanced shortlist · " + balanced.size() + " models",
                16, cText, true);
        ((LinearLayout.LayoutParams) h.getLayoutParams()).topMargin = dp(18);
        if (balanced.isEmpty())
            text(modelListBox, "No balanced models match “" + modelQuery + "”.",
                    14, cMuted, false).setPadding(0, dp(10), 0, 0);
        for (ModelCatalog.Model m : balanced) modelCard(modelListBox, m);

        button(modelListBox, showHeavy
                        ? "Hide heavy models (8B+)"
                        : "Show heavy models (8B+, slower/hotter) · " + heavy.size(),
                BTN_SECONDARY, R.drawable.ic_chevron,
                v -> { showHeavy = !showHeavy; rebuildModelList(); });
        if (showHeavy) {
            if (heavy.isEmpty())
                text(modelListBox, "No heavy models match your search.",
                        14, cMuted, false).setPadding(0, dp(10), 0, 0);
            for (ModelCatalog.Model m : heavy) modelCard(modelListBox, m);
        }
    }

    private void statBlock(LinearLayout parent, String label, String value,
                           String sub, double pct, int color) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setBackground(rounded(cSurface2, 0, 14));
        col.setPadding(dp(10), dp(10), dp(10), dp(10));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        p.rightMargin = dp(8);
        parent.addView(col, p);
        text(col, label, 10.5f, cMuted, true);
        TextView v = text(col, value, 16, cText, true);
        v.setSingleLine(true);
        TextView s = text(col, sub, 11, cMuted, false);
        s.setMaxLines(2);
        s.setEllipsize(android.text.TextUtils.TruncateAt.END);
        // mini bar
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setBackground(rounded(cBorder, 0, 999));
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(6));
        bp.topMargin = dp(8);
        col.addView(bar, bp);
        View fill = new View(this);
        fill.setBackground(rounded(color, 0, 999));
        double clamped = Math.max(0, Math.min(100, pct));
        bar.addView(fill, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT, (float) clamped));
        View rest = new View(this);
        bar.addView(rest, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT, (float) (100 - clamped)));
    }

    private void modelCard(LinearLayout parent, ModelCatalog.Model m) {
        File f = LocalModelEngine.modelFile(getFilesDir(), m.id);
        boolean installed = validGguf(f);
        boolean mmprojInstalled = validGguf(
                LocalModelEngine.mmprojFile(getFilesDir(), m.id));
        boolean active = m.id.equals(activeExecutorId());
        String hash = prefs.getString("hash_" + m.id, null);
        boolean runnable = "runnable".equals(m.runnable);
        boolean expanded = expandedModels.contains(m.id);

        LinearLayout c = card(parent);
        if (active) c.setBackground(rounded(cSurface, cAccent, 20));

        LinearLayout hr = row(c, 0);
        LinearLayout hcol = new LinearLayout(this);
        hcol.setOrientation(LinearLayout.VERTICAL);
        hr.addView(hcol, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        text(hcol, m.name, 17, cText, true);
        text(hcol, m.role + " · " + m.params + " · " + baseFamily(m),
                12.5f, cMuted, false);
        if (active) chip(hr, "ACTIVE", cAccent, cOnAccent, R.drawable.ic_check);

        // badges
        List<String> badges = new ArrayList<>();
        if (!m.badge.isEmpty()
                && (detailed() || UiLogic.isWarningBadge(m.badge)))
            badges.add(m.badge);
        if (UiLogic.showRankBadges(detailed()))
            badges.addAll(rankBadgeList(m));
        if (!badges.isEmpty()) {
            LinearLayout br = chipRow(c);
            for (String b : badges) {
                boolean warn = UiLogic.isWarningBadge(b);
                chip(br, b, warn ? (dark ? 0xFF3D2A12 : 0xFFFCEBD5) : cChipBg,
                        warn ? cAmber : cText, warn ? R.drawable.ic_warn : 0);
            }
        }

        // objective stats
        LinearLayout stats = row(c, 12);
        stats.setGravity(Gravity.TOP);
        String intelVal = m.intelNum < 0 ? "N/A"
                : String.format(Locale.ROOT, "%.1f", m.intelNum);
        statBlock(stats, "INTELLIGENCE", intelVal,
                m.intelNum < 0 ? "no GUI score" : "AndroidWorld %",
                m.intelNum < 0 ? 0 : m.intelNum, cAccent);
        String[] speedLabels = {"", "Fastest", "Fast", "Medium", "Slow",
                "Slower", "Slowest"};
        statBlock(stats, "SPEED",
                speedLabels[Math.min(6, Math.max(1, m.speedRank))],
                "tier " + m.speedRank + " · estimate",
                (6 - m.speedRank) / 5.0 * 100, cAccent2);
        statBlock(stats, "HARDWARE",
                m.ramNum <= 0 ? "System"
                        : String.format(Locale.ROOT, "≈%.1f GB", m.ramNum),
                "RAM · " + m.thermal,
                Math.max(0, 100 - m.ramNum * 12), cGreen);

        LinearLayout sr = row(c, 12);
        sr.addView(icon(runnable ? R.drawable.ic_check : R.drawable.ic_warn,
                runnable ? cGreen : cAmber, 18));
        TextView st = text(sr, runnable
                        ? (detailed()
                            ? "Runs in this app — fully on-device after import"
                            : "Runs on-device")
                        : "⚠ " + m.runnable,
                13, runnable ? cGreen : cAmber, true);
        st.setPadding(dp(8), 0, 0, 0);
        text(c, installed
                        ? "Installed (" + (f.length() / 1048576) + " MB) · mmproj "
                          + (mmprojInstalled ? "installed" : "NOT imported yet")
                        : "Not installed · download " + m.size,
                13, cMuted, false).setPadding(0, dp(6), 0, 0);
        if (detailed() || expanded)
            text(c, "License: " + m.license, 13, cMuted, false);

        if (expanded) {
            divider(c);
            text(c, "Intelligence: " + m.intel
                    + "\n\nSpeed: " + m.speed
                    + "\n\nHardware: download " + m.size + " · resident RAM "
                    + m.ram + " · thermal/battery: " + m.thermal
                    + "\n\nBalance inputs: intel="
                    + (m.intelNum < 0 ? "N/A→0" : m.intelNum)
                    + ", speedRank=" + m.speedRank + ", RAM≈" + m.ramNum
                    + "GB → balance="
                    + String.format(Locale.ROOT, "%.1f", balanceScore(m))
                    + "\nQuant: " + m.quant
                    + "\nAdapter: " + m.adapter
                    + (m.note.isEmpty() ? "" : "\nNote: " + m.note)
                    + (hash == null ? "" : "\nSHA-256 pinned: " + hash)
                    + "\nSource: " + m.url, 13, cMuted, false)
                    .setTextIsSelectable(true);
        }

        boolean secondary = UiLogic.showSecondaryModelActions(
                detailed(), expanded);
        LinearLayout r1 = row(c, 2);
        if (secondary) {
            smallButton(r1, "Source", BTN_SECONDARY, R.drawable.ic_open, v -> {
                try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(m.url))); }
                catch (Exception e) { toast("No browser found — use Copy link."); }
            });
            smallButton(r1, "Copy link", BTN_SECONDARY, R.drawable.ic_copy, v -> {
                ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                cm.setPrimaryClip(ClipData.newPlainText("model", m.url));
                toast("Link copied.");
            });
        }
        Button det = smallButton(r1, expanded ? "Less" : "Details",
                BTN_GHOST, R.drawable.ic_chevron, v -> {
                    if (expanded) expandedModels.remove(m.id);
                    else expandedModels.add(m.id);
                    rebuildModelList();
                });
        ((LinearLayout.LayoutParams) det.getLayoutParams()).rightMargin = 0;

        boolean fullyInstalled = installed && mmprojInstalled;
        if (AgentQuality.installSpec(m.id) != null && !fullyInstalled) {
            if (downloader.isRunning()
                    && m.id.equals(downloadingModelId)) {
                downloadBar = new android.widget.ProgressBar(this, null,
                        android.R.attr.progressBarStyleHorizontal);
                downloadBar.setMax(1000);
                c.addView(downloadBar, matchWrap(10));
                downloadStatusView = text(c, downloadStatus, 13.5f,
                        cMuted, false);
                downloadStatusView.setPadding(0, dp(8), 0, 0);
                LinearLayout dr = row(c, 2);
                smallButton(dr, "Pause", BTN_SECONDARY, R.drawable.ic_stop,
                        v -> { downloader.pause();
                               toast("Pausing — progress is kept."); });
                Button dcx = smallButton(dr, "Cancel", BTN_DANGER,
                        R.drawable.ic_delete,
                        v -> { downloader.cancel();
                               toast("Cancelling download."); });
                ((LinearLayout.LayoutParams) dcx.getLayoutParams())
                        .rightMargin = 0;
            } else {
                button(c, "Install — one tap ("
                        + String.format(Locale.ROOT, "%.2f GB",
                                AgentQuality.installSpec(m.id).totalBytes()
                                        / 1073741824.0) + ")",
                        BTN_PRIMARY, R.drawable.ic_download,
                        v -> confirmInstall(m.id, false));
            }
        } else if (AgentQuality.installSpec(m.id) == null) {
            Button noInstall = button(c, "Not installable here",
                    BTN_SECONDARY, R.drawable.ic_warn, v -> toast(
                            InstallCatalog.notInstallableReason(m.id)));
            noInstall.setEnabled(false);
            noInstall.setAlpha(0.55f);
            if (detailed() || expanded)
                text(c, InstallCatalog.notInstallableReason(m.id),
                        12.5f, cAmber, false).setPadding(0, dp(6), 0, 0);
        }
        if (secondary) {
            LinearLayout r2 = row(c, 0);
            smallButton(r2, "Import GGUF", BTN_SECONDARY, R.drawable.ic_download,
                    v -> startImport(m.id, false));
            Button imm = smallButton(r2, "Import mmproj", BTN_SECONDARY,
                    R.drawable.ic_download, v -> startImport(m.id, true));
            ((LinearLayout.LayoutParams) imm.getLayoutParams()).rightMargin = 0;
        }

        LinearLayout r3 = row(c, 0);
        String cannot = ModelStateLogic.cannotActivateReason(
                m.id, installedModelIds());
        String actLabel = active ? "Active ✓"
                : cannot == null ? "Set active"
                : InstallCatalog.isHelper(m.id) ? "Helper — not executor"
                : !ModelStateLogic.isRunnable(m.id) ? "Can't run here"
                : "Install to activate";
        Button act = smallButton(r3, actLabel,
                active || cannot != null ? BTN_SECONDARY : BTN_PRIMARY,
                R.drawable.ic_check, v -> {
                    if (active) return;
                    if (cannot == null) {
                        prefs.edit().putString("active_model", m.id)
                                .putString(ModelPresets.PREF_PRESET,
                                        ModelPresets.CUSTOM).apply();
                        LlamaEngine.invalidateShared();
                        toast(m.name
                                + " is now the active executor (Custom).");
                        render();
                    } else if (ModelStateLogic.isRunnable(m.id)
                            && !InstallCatalog.isHelper(m.id)
                            && AgentQuality.installSpec(m.id) != null) {
                        // Inline one-tap install; activates when ready.
                        if (downloader.isRunning())
                            toast("A download is already running — "
                                    + "commands still work meanwhile.");
                        else confirmInstall(m.id, true);
                    } else {
                        toast(cannot);
                    }
                });
        if (cannot != null && !active) act.setAlpha(0.75f);
        if (!installed || !secondary)
            ((LinearLayout.LayoutParams) act.getLayoutParams()).rightMargin = 0;
        if (installed && secondary) {
            Button del = smallButton(r3, "Delete files", BTN_DANGER,
                    R.drawable.ic_delete, v -> {
                        f.delete();
                        LocalModelEngine.mmprojFile(getFilesDir(), m.id).delete();
                        prefs.edit().remove("hash_" + m.id)
                                .remove("hash_mmproj_" + m.id).apply();
                        String note = repairActiveModel();
                        if (note != null) toast(note);
                        render();
                    });
            ((LinearLayout.LayoutParams) del.getLayoutParams()).rightMargin = 0;
        }
    }

    private void startImport(String modelId, boolean mmproj) {
        String expected = AgentQuality.expectedFile(modelId, mmproj);
        if (expected != null)
            toast("Pick exactly: " + expected + " (usually in Downloads)");
        pendingImportModelId = modelId;
        pendingImportMmproj = mmproj;
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .setType("*/*").addCategory(Intent.CATEGORY_OPENABLE);
        startActivityForResult(i, REQ_IMPORT);
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_TOOLPACK) {
            if (res == RESULT_OK && data != null && data.getData() != null)
                importToolPack(data.getData());
            return;
        }
        if (req != REQ_IMPORT || res != RESULT_OK || data == null
                || data.getData() == null || pendingImportModelId == null) return;
        String modelId = pendingImportModelId;
        boolean mmproj = pendingImportMmproj;
        Uri uri = data.getData();
        String picked = pickedFileName(uri);
        String expected = AgentQuality.expectedFile(modelId, mmproj);
        if (expected != null && picked != null
                && !AgentQuality.filenameMatches(picked, expected)) {
            toast("⚠ That file is “" + picked + "” but this slot expects “"
                    + expected + "”. Importing anyway — hash will be "
                    + "pinned; delete and re-import if this was a mistake.");
        } else {
            toast("Importing + hashing…");
        }
        new Thread(() -> {
            try {
                File dest = mmproj
                        ? LocalModelEngine.mmprojFile(getFilesDir(), modelId)
                        : LocalModelEngine.modelFile(getFilesDir(), modelId);
                dest.getParentFile().mkdirs();
                MessageDigest md = MessageDigest.getInstance("SHA-256");
                long total = 0;
                try (InputStream in = getContentResolver().openInputStream(uri);
                     FileOutputStream out = new FileOutputStream(dest)) {
                    byte[] buf = new byte[1 << 20]; int n;
                    while ((n = in.read(buf)) > 0) {
                        out.write(buf, 0, n); md.update(buf, 0, n); total += n;
                    }
                }
                StringBuilder hex = new StringBuilder();
                for (byte bb : md.digest())
                    hex.append(String.format(Locale.ROOT, "%02x", bb));
                String hashKey = (mmproj ? "hash_mmproj_" : "hash_") + modelId;
                String old = prefs.getString(hashKey, null);
                prefs.edit().putString(hashKey, hex.toString()).apply();
                String msg = "Imported " + (total / 1048576) + " MB. SHA-256: " + hex
                        + (old != null && !old.equals(hex.toString())
                            ? "\n⚠ Hash CHANGED vs previously pinned file!" : "");
                runOnUiThread(() -> { toast(msg); render(); });
            } catch (Exception e) {
                runOnUiThread(() -> toast("Import failed: " + e.getMessage()));
            }
        }).start();
    }


    // ---------------- Standing preferences ----------------

    private void prefCard() {
        LinearLayout c = card(content);
        text(c, "My preferences", 16, cText, true);
        java.util.List<String> prefs = new PrefStore(this).texts();
        text(c, detailed()
                ? "Standing instructions the local model follows — "
                  + "answer language, brevity, preferred apps. "
                  + "Encrypted on this phone, never in Logs. They can "
                  + "never weaken safety: confirmations and hard-denied "
                  + "banking/password/OTP apps always apply, and "
                  + "safety-weakening preferences are refused. Say "
                  + "“remember preference: …”, “list my preferences”, "
                  + "“forget preference N”."
                : "Standing instructions for the local model (language, "
                  + "brevity, preferred apps). Encrypted; safety gates "
                  + "always still apply.",
                13.5f, cMuted, false).setPadding(0, dp(10), 0, 0);
        if (prefs.isEmpty())
            text(c, "None saved yet.", 13, cMuted, false)
                    .setPadding(0, dp(8), 0, 0);
        for (int i = 0; i < prefs.size(); i++) {
            final int idx = i;
            LinearLayout r = row(c, 8);
            TextView t = text(r, (i + 1) + ". " + prefs.get(i), 13.5f,
                    cText, false);
            t.setLayoutParams(new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            smallButton(r, "Delete", BTN_SECONDARY, R.drawable.ic_delete,
                    v -> confirmDeletePref(idx, prefs.get(idx)));
        }
        EditText in = new EditText(this);
        in.setHint("e.g. always answer in Arabic");
        in.setSingleLine(true);
        c.addView(in, matchWrap(10));
        button(c, "Add preference", BTN_SECONDARY, R.drawable.ic_agent,
                v -> {
                    String text = in.getText().toString().trim();
                    String bad = CustomLogic.validate(text);
                    if (bad != null) { toast(bad); return; }
                    String err = new PrefStore(this).add(text);
                    toast(err == null ? "Preference saved." : err);
                    render();
                });
    }

    private void confirmDeletePref(int idx, String text) {
        new AlertDialog.Builder(this)
                .setTitle("Delete preference?")
                .setMessage("“" + text + "”")
                .setPositiveButton("Delete", (d, w) ->
                        new AlertDialog.Builder(this)
                                .setTitle("Really delete?")
                                .setMessage("Second confirmation: delete "
                                        + "preference " + (idx + 1) + "?")
                                .setPositiveButton("Yes, delete",
                                        (d2, w2) -> {
                                            boolean ok = new PrefStore(this)
                                                    .deleteAt(idx) != null;
                                            toast(ok
                                                    ? "Preference deleted."
                                                    : "Couldn't delete it.");
                                            render();
                                        })
                                .setNegativeButton("Cancel", null)
                                .show())
                .setNegativeButton("Cancel", null)
                .show();
    }

    // ---------------- Tool packs (data only) ----------------

    private void toolPackCard() {
        LinearLayout c = card(content);
        text(c, "Tool packs", 16, cText, true);
        ToolPackStore.Loaded loaded = new ToolPackStore(this).loadAll();
        text(c, detailed()
                ? "Extra offline tools as DATA only — units, constants "
                  + "and facts. No code, no URLs, no permissions; pack "
                  + "text is never executed or sent to the model. "
                  + "SHA-256 is pinned at install and re-verified on "
                  + "every use; a tampered pack is refused. Say "
                  + "\u201clist tool packs\u201d, \u201clook up \u2026 in tool "
                  + "packs\u201d, or convert with a pack unit."
                : "Extra offline units/constants/facts. Data only — "
                  + "no code. Say \u201clist tool packs\u201d.",
                13.5f, cMuted, false).setPadding(0, dp(10), 0, 0);
        if (loaded.packs.isEmpty())
            text(c, "None installed. Built-in tools always work.",
                    13, cMuted, false).setPadding(0, dp(8), 0, 0);
        for (ToolPackLogic.Pack pk : loaded.packs) {
            LinearLayout r = row(c, 8);
            TextView t = text(r, "\u2022 " + pk.summary(), 13.5f, cText,
                    false);
            t.setLayoutParams(new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            smallButton(r, "Delete", BTN_SECONDARY, R.drawable.ic_delete,
                    v -> confirmDeleteToolPack(pk));
        }
        if (loaded.refused > 0)
            text(c, "\u26a0 " + loaded.refused + " pack file(s) refused "
                    + "(hash mismatch/corrupt) — not used.", 13, cDanger,
                    false).setPadding(0, dp(8), 0, 0);
        button(c, "Import tool pack file", BTN_SECONDARY,
                R.drawable.ic_download, v -> {
                    Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                            .setType("*/*")
                            .addCategory(Intent.CATEGORY_OPENABLE);
                    startActivityForResult(i, REQ_TOOLPACK);
                });
        button(c, "Download tool pack (URL + SHA-256)", BTN_SECONDARY,
                R.drawable.ic_download, v -> downloadToolPackDialog());
    }

    private void confirmDeleteToolPack(ToolPackLogic.Pack pk) {
        new AlertDialog.Builder(this)
                .setTitle("Delete tool pack?")
                .setMessage(pk.summary() + "\n\nThis removes its units, "
                        + "constants and facts from this phone.")
                .setPositiveButton("Delete", (d, w) ->
                        new AlertDialog.Builder(this)
                                .setTitle("Really delete?")
                                .setMessage("Second confirmation: delete \u201c"
                                        + pk.name + "\u201d (" + pk.id + ")?")
                                .setPositiveButton("Yes, delete", (d2, w2) -> {
                                    boolean ok = new ToolPackStore(this)
                                            .delete(pk.id);
                                    logToolPack("Delete tool pack: "
                                            + pk.id, ok ? "deleted"
                                            : "failed");
                                    toast(ok ? "Tool pack deleted."
                                            : "Couldn't delete it.");
                                    render();
                                })
                                .setNegativeButton("Cancel", null)
                                .show())
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void importToolPack(Uri uri) {
        toast("Reading + validating pack\u2026");
        new Thread(() -> {
            try {
                byte[] bytes;
                try (InputStream in = getContentResolver()
                        .openInputStream(uri)) {
                    java.io.ByteArrayOutputStream bos =
                            new java.io.ByteArrayOutputStream();
                    byte[] buf = new byte[8192]; int n;
                    while ((n = in.read(buf)) > 0) {
                        bos.write(buf, 0, n);
                        if (bos.size() > ToolPackLogic.MAX_BYTES)
                            throw new IllegalArgumentException(
                                    "pack larger than 256 KB");
                    }
                    bytes = bos.toByteArray();
                }
                confirmInstallToolPack(bytes, "imported file");
            } catch (Exception e) {
                runOnUiThread(() -> toast("Tool pack refused: "
                        + e.getMessage()));
            }
        }).start();
    }

    /** Validate, show exactly what it adds + its hash, install only on
     *  the user's tap. Called off the UI thread. */
    private void confirmInstallToolPack(byte[] bytes, String source) {
        ToolPackLogic.Parsed parsed = ToolPackLogic.parse(
                new String(bytes, java.nio.charset.StandardCharsets.UTF_8));
        if (parsed.pack == null) {
            logToolPack("Tool pack refused (" + source + ")",
                    parsed.error);
            runOnUiThread(() -> toast("Tool pack refused: "
                    + parsed.error));
            return;
        }
        ToolPackLogic.Pack pk = parsed.pack;
        String hash;
        try { hash = ToolPackStore.sha256(bytes); }
        catch (Exception e) { hash = "?"; }
        final String h = hash;
        runOnUiThread(() -> new AlertDialog.Builder(this)
                .setTitle("Install tool pack?")
                .setMessage(pk.summary()
                        + (pk.description.isEmpty() ? ""
                                : "\n" + pk.description)
                        + "\n\nData only: no code, no URLs, no "
                        + "permissions, works offline. SHA-256:\n" + h
                        + "\n\nOnly install packs from sources you "
                        + "trust — facts/constants are shown back as "
                        + "written.")
                .setPositiveButton("Install", (d, w) -> {
                    String err = new ToolPackStore(this).install(bytes, pk);
                    logToolPack("Install tool pack: " + pk.id + " ("
                            + source + ")", err == null
                            ? "installed, SHA-256 " + h.substring(0, 16)
                                    + "\u2026"
                            : err);
                    toast(err == null ? "Tool pack installed: " + pk.name
                            : err);
                    render();
                })
                .setNegativeButton("Cancel", null)
                .show());
    }

    private void downloadToolPackDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        EditText urlIn = new EditText(this);
        urlIn.setHint("https://huggingface.co/\u2026/pack.json");
        urlIn.setSingleLine(true);
        EditText shaIn = new EditText(this);
        shaIn.setHint("Expected SHA-256 (64 hex chars)");
        shaIn.setSingleLine(true);
        box.addView(urlIn);
        box.addView(shaIn);
        new AlertDialog.Builder(this)
                .setTitle("Download tool pack")
                .setMessage("Allow-listed HTTPS hosts only (same as model "
                        + "downloads), max 256 KB, SHA-256 must match "
                        + "exactly or the file is deleted. Nothing about "
                        + "you is sent.")
                .setView(box)
                .setPositiveButton("Download", (d, w) -> {
                    String url = urlIn.getText().toString().trim();
                    String sha = shaIn.getText().toString().trim()
                            .toLowerCase(Locale.ROOT);
                    String reject = DownloadPolicy.rejectReason(url);
                    if (reject != null) {
                        toast("Refused: " + reject);
                        return;
                    }
                    if (!sha.matches("[0-9a-f]{64}")) {
                        toast("Refused: SHA-256 must be 64 hex chars.");
                        return;
                    }
                    startToolPackDownload(url, sha);
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void startToolPackDownload(String url, String sha) {
        File dest = new File(getFilesDir(), "toolpack-download.json");
        toast("Downloading tool pack\u2026");
        downloader.start(java.util.Collections.singletonList(
                new ModelDownloader.Spec("tool pack", url, sha, 0,
                        ToolPackLogic.MAX_BYTES, dest)),
                new ModelDownloader.Progress() {
            public void onProgress(long done, long total, String label) {}
            public void onDone(String message) {
                try {
                    byte[] bytes = java.nio.file.Files
                            .readAllBytes(dest.toPath());
                    dest.delete();
                    confirmInstallToolPack(bytes,
                            "allow-listed download");
                } catch (Exception e) {
                    runOnUiThread(() -> toast("Tool pack download "
                            + "failed: " + e.getMessage()));
                }
            }
            public void onError(String message) {
                logToolPack("Tool pack download", message);
                runOnUiThread(() -> toast(message));
            }
        });
    }

    private void logToolPack(String command, String outcome) {
        try {
            LogStore.Session s = new LogStore.Session();
            s.command = command;
            s.action(command, "toolpack", 0, outcome);
            s.outcome = outcome;
            logs.purgeExpired();
            logs.append(s);
        } catch (Exception ignored) {}
    }

    private String pickedFileName(Uri uri) {
        try (android.database.Cursor c = getContentResolver().query(uri,
                new String[]{android.provider.OpenableColumns.DISPLAY_NAME},
                null, null, null)) {
            if (c != null && c.moveToFirst()) return c.getString(0);
        } catch (Exception ignored) {}
        return null;
    }

    // ---------------- Logs tab ----------------
    private void renderLogs() {
        sectionTitle(content, "Activity logs");
        if (detailed())
            text(content, "Every session, exactly what was done — with sketchy or "
                    + "unnecessary actions flagged. Stored only here, never popped "
                    + "up after a command.", 14, cMuted, false);

        LinearLayout info = card(content);
        LinearLayout ir = row(info, 0);
        ir.addView(icon(R.drawable.ic_lock, cAccent, 20));
        TextView it = text(ir, "Encrypted on this phone · auto-delete after "
                + logs.retentionDays() + " days", 14, cText, true);
        it.setPadding(dp(10), 0, 0, 0);
        text(info, "AES-GCM with a Keystore key. No screenshots are stored. "
                + "Change retention in Setup.", 13, cMuted, false)
                .setPadding(0, dp(8), 0, 0);

        boolean gate = prefs.getBoolean("logs_biometric_gate", false);
        if (gate && !logsUnlocked) {
            LinearLayout lock = card(content);
            LinearLayout lr = row(lock, 0);
            lr.setGravity(Gravity.CENTER);
            lr.addView(icon(R.drawable.ic_lock, cMuted, 40));
            text(lock, "Logs are locked", 17, cText, true)
                    .setGravity(Gravity.CENTER);
            text(lock, "Authenticate to view your session history.",
                    14, cMuted, false).setGravity(Gravity.CENTER);
            button(lock, "Unlock with biometrics / PIN", BTN_PRIMARY,
                    R.drawable.ic_lock, v -> unlockLogs());
            return;
        }

        List<LogStore.Session> sessions = logs.loadAll();
        if (sessions.isEmpty()) {
            LinearLayout empty = card(content);
            LinearLayout er = row(empty, 8);
            er.setGravity(Gravity.CENTER);
            FrameLayout badge = new FrameLayout(this);
            badge.setBackground(rounded(cChipBg, 0, 999));
            ImageView iv = icon(R.drawable.ic_logs, cAccent, 34);
            FrameLayout.LayoutParams ip = new FrameLayout.LayoutParams(dp(34), dp(34));
            ip.gravity = Gravity.CENTER;
            badge.addView(iv, ip);
            er.addView(badge, new LinearLayout.LayoutParams(dp(72), dp(72)));
            text(empty, "No sessions yet", 17, cText, true)
                    .setGravity(Gravity.CENTER);
            text(empty, "Run a command in the Agent tab and its full record "
                    + "will appear here.", 14, cMuted, false)
                    .setGravity(Gravity.CENTER);
        }
        if (!sessions.isEmpty()) speedCard(sessions);
        for (LogStore.Session s : sessions) sessionCard(s);

        if (!sessions.isEmpty()) {
            button(content, "Delete all logs now", BTN_DANGER,
                    R.drawable.ic_delete, v -> confirmDialog(
                            "Delete all logs?",
                            "This permanently deletes every stored session log.",
                            "Delete", true, 0,
                            given -> {
                                if (given >= 1) { logs.deleteAll(); render(); }
                            }, 1, 0));
        }
    }

    /** Measured speed on THIS phone from encrypted session timings —
     *  median/p90 per path vs sub-second targets. No data = says so;
     *  numbers are never estimated or faked. */
    private void speedCard(List<LogStore.Session> sessions) {
        // sessions are newest-first; aggregate oldest-first for "last".
        List<String> all = new java.util.ArrayList<>();
        for (int i = sessions.size() - 1; i >= 0; i--)
            all.addAll(sessions.get(i).timings);
        List<LatencyLogic.Stats> stats = LatencyLogic.summarize(all);
        LinearLayout c = card(content);
        text(c, "Speed on this phone (measured)", 16, cText, true);
        if (stats.isEmpty()) {
            text(c, "No timings yet — run a few commands and real "
                    + "per-step times will appear here. Targets: tree "
                    + "actions under 300ms, voice transcription under "
                    + "500ms, model step under 1s.", 13.5f, cMuted, false)
                    .setPadding(0, dp(6), 0, 0);
            return;
        }
        for (LatencyLogic.Stats st : stats) {
            boolean ok = st.target() < 0 || st.meetsTarget();
            text(c, (st.target() < 0 ? "• " : ok ? "✓ " : "⚠ ")
                    + st.line(), 13.5f,
                    st.target() >= 0 && !ok ? cAmber : cText, false)
                    .setPadding(0, dp(4), 0, 0);
        }
        if (detailed())
            text(c, "Median = typical, p90 = slow tail. Timings live "
                    + "only in these encrypted logs and auto-delete "
                    + "with them. First voice command after idle "
                    + "includes speech-model load.", 12.5f, cMuted, false)
                    .setPadding(0, dp(8), 0, 0);
    }

    private void sessionCard(LogStore.Session s) {
        boolean flagged = !s.flags.isEmpty();
        boolean expanded = expandedLogs.contains(s.startMs);
        LinearLayout c = card(content);
        if (flagged) c.setBackground(rounded(cSurface, cAmber, 20));
        LinearLayout hr = row(c, 0);
        FrameLayout badge = new FrameLayout(this);
        badge.setBackground(rounded(flagged
                ? (dark ? 0xFF3D2A12 : 0xFFFCEBD5)
                : (dark ? 0xFF123B2A : 0xFFDCF5E5), 0, 999));
        ImageView iv = icon(flagged ? R.drawable.ic_warn : R.drawable.ic_check,
                flagged ? cAmber : cGreen, 22);
        FrameLayout.LayoutParams ip = new FrameLayout.LayoutParams(dp(22), dp(22));
        ip.gravity = Gravity.CENTER;
        badge.addView(iv, ip);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(dp(44), dp(44));
        bp.rightMargin = dp(12);
        hr.addView(badge, bp);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        hr.addView(col, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        String when = new SimpleDateFormat("EEE d MMM, HH:mm", Locale.getDefault())
                .format(new Date(s.startMs));
        text(col, when, 13, cMuted, true);
        TextView cmd = text(col, "“" + Redactor.redact(s.command) + "”",
                15.5f, cText, true);
        cmd.setMaxLines(expanded ? 10 : 2);
        cmd.setEllipsize(android.text.TextUtils.TruncateAt.END);
        ImageView chev = icon(R.drawable.ic_chevron, cMuted, 24);
        chev.setRotation(expanded ? 180 : 0);
        hr.addView(chev);
        hr.setMinimumHeight(dp(52));
        hr.setOnClickListener(v -> {
            if (expanded) expandedLogs.remove(s.startMs);
            else expandedLogs.add(s.startMs);
            render(true);
        });

        LinearLayout chips = chipRow(c);
        chip(chips, s.actions.size() + " actions", cChipBg, cText, 0);
        if (flagged) chip(chips, s.flags.size() + " sketchy flags",
                dark ? 0xFF3D2A12 : 0xFFFCEBD5, cAmber, R.drawable.ic_warn);
        if (!s.apps.isEmpty())
            chip(chips, String.join(", ", s.apps), cChipBg, cText, 0);

        text(c, "Outcome: " + s.outcome, 14, cMuted, false)
                .setPadding(0, dp(10), 0, 0);
        String timingLine = LatencyLogic.sessionLine(s.timings);
        if (!timingLine.isEmpty())
            text(c, "⏱ " + timingLine, 12.5f, cMuted, false)
                    .setPadding(0, dp(4), 0, 0);

        if (expanded) {
            divider(c);
            if (s.actions.isEmpty())
                text(c, "No actions recorded.", 13.5f, cMuted, false);
            for (String a : s.actions) {
                LinearLayout ar = row(c, 8);
                ar.setGravity(Gravity.TOP);
                TextView dot = text(ar, "•", 14, cAccent, true);
                dot.setPadding(0, 0, dp(8), 0);
                TextView at = text(ar, a, 13.5f, cText, false);
                at.setLayoutParams(new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                at.setTextIsSelectable(true);
            }
            for (String f : s.flags) {
                LinearLayout fr = new LinearLayout(this);
                fr.setOrientation(LinearLayout.HORIZONTAL);
                fr.setGravity(Gravity.TOP);
                fr.setBackground(rounded(dark ? 0xFF3D2A12 : 0xFFFCEBD5, 0, 14));
                fr.setPadding(dp(12), dp(10), dp(12), dp(10));
                c.addView(fr, matchWrap(8));
                fr.addView(icon(R.drawable.ic_warn, cAmber, 18));
                TextView ft = text(fr, f, 13.5f, cAmber, true);
                ft.setPadding(dp(8), 0, 0, 0);
                ft.setLayoutParams(new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            }
        }
    }

    private void unlockLogs() {
        try {
            BiometricPrompt prompt = new BiometricPrompt.Builder(this)
                    .setTitle("Unlock Logs")
                    .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_WEAK
                            | BiometricManager.Authenticators.DEVICE_CREDENTIAL)
                    .build();
            prompt.authenticate(new CancellationSignal(), getMainExecutor(),
                    new BiometricPrompt.AuthenticationCallback() {
                        public void onAuthenticationSucceeded(
                                BiometricPrompt.AuthenticationResult r) {
                            logsUnlocked = true; render();
                        }
                        public void onAuthenticationError(int code, CharSequence msg) {
                            toast("Auth failed: " + msg);
                        }
                    });
        } catch (Exception e) {
            toast("Biometric gate unavailable: " + e.getMessage());
        }
    }

    // ---------------- Security tab ----------------
    private void renderSecurity() {
        LinearLayout hero = card(content);
        LinearLayout hr = row(hero, 4);
        hr.setGravity(Gravity.CENTER);
        FrameLayout badge = new FrameLayout(this);
        badge.setBackground(gradient(999));
        ImageView iv = icon(R.drawable.ic_shield, cOnAccent, 38);
        FrameLayout.LayoutParams ip = new FrameLayout.LayoutParams(dp(38), dp(38));
        ip.gravity = Gravity.CENTER;
        badge.addView(iv, ip);
        hr.addView(badge, new LinearLayout.LayoutParams(dp(76), dp(76)));
        text(hero, "Built to stay on your phone", 19, cText, true)
                .setGravity(Gravity.CENTER);
        text(hero, detailed()
                ? "Internet only for model downloads you tap. No cloud "
                  + "agent, no trackers. Risky actions always need your two "
                  + "confirmations."
                : "Offline-first. Risky actions ask twice.", 14, cMuted, false)
                .setGravity(Gravity.CENTER);

        LinearLayout permCard = card(content);
        text(permCard, "Permissions in this APK", 16, cText, true);
        List<String> perms = new ArrayList<>();
        try {
            String[] req = getPackageManager().getPackageInfo(getPackageName(),
                    PackageManager.GET_PERMISSIONS).requestedPermissions;
            if (req != null) java.util.Collections.addAll(perms, req);
        } catch (Exception ignored) {}
        if (perms.isEmpty())
            text(permCard, "Could not read permission list.", 14, cMuted, false)
                    .setPadding(0, dp(8), 0, 0);
        for (String p : perms) {
            LinearLayout r = row(permCard, 10);
            r.addView(icon(R.drawable.ic_check, cGreen, 20));
            TextView pt = text(r, friendlyPermission(p), 14.5f, cText, false);
            pt.setPadding(dp(10), 0, 0, 0);
        }
        LinearLayout nr = row(permCard, 12);
        nr.addView(icon(R.drawable.ic_lock, cAccent, 20));
        String lastDl = prefs.getString("last_download", null);
        TextView nt = text(nr, detailed() ? "INTERNET permission: held ONLY for "
                + "model downloads you explicitly tap. HTTPS only, "
                + "allow-listed HuggingFace hosts only, GET only, no "
                + "cookies/auth/telemetry, SHA-256 verified before "
                + "install. Honest limit: Android cannot restrict an app "
                + "to specific domains at OS level — enforcement is in "
                + "auditable code (ModelDownloader is the only network "
                + "code in the app). After download, everything works in "
                + "airplane mode. A zero-internet rollback APK "
                + "(local-agent-no-internet.apk) is kept if you prefer "
                + "the old guarantee."
                + (lastDl == null ? "\nLast download: none yet."
                                  : "\nLast download: " + lastDl)
                : "Internet: only downloads you tap, verified."
                  + (lastDl == null ? "" : "\nLast download: " + lastDl),
                13.5f, cMuted, false);
        nt.setPadding(dp(10), 0, 0, 0);
        nt.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout strictCard = card(content);
        switchRow(strictCard, "Strict Mode",
                detailed()
                    ? "Confirm before EVERY model action except scroll / back / "
                      + "read. Risky actions always need TWO confirmations "
                      + "either way. Off by default (your choice): only "
                      + "risky actions ask. Turn ON for maximum caution."
                    : "Confirm every model action. Off: only risky actions ask (twice).",
                prefs.getBoolean("strict_mode", false),
                (v, checked) -> {
                    prefs.edit().putBoolean("strict_mode", checked).apply();
                    toast(checked ? "Strict Mode ON" : "Strict Mode OFF — "
                            + "risky actions still need two confirmations.");
                });

        LinearLayout prot = card(content);
        collapsibleHeader(prot, "Data protections",
                detailed() || showProtections,
                () -> { showProtections = !showProtections; render(true); });
        String[] protections = {
                "Screenshots stay in RAM only, never saved or logged; refused "
                        + "in banking / payment / password / OTP apps and "
                        + "password screens",
                "Password fields are never read and never typed into",
                "Clipboard is never read (only writes a model link when you "
                        + "tap Copy)",
                "Notification content is never read (no notification listener)",
                "Logs are AES-256-GCM encrypted, secrets redacted, "
                        + "auto-deleted after " + logs.retentionDays() + " days",
                "Model files are SHA-256 pinned on import; a changed file "
                        + "is flagged",
                "Hard-deny list: banking, wallet, payment, crypto, password "
                        + "managers, OTP/authenticator apps — refused before "
                        + "any screenshot or screen read",
                "Backup disabled; no analytics, crash SDKs, ads or trackers",
        };
        for (String p : (detailed() || showProtections)
                ? protections : new String[0]) {
            LinearLayout r = row(prot, 10);
            r.setGravity(Gravity.TOP);
            r.addView(icon(R.drawable.ic_check, cGreen, 18));
            TextView pt = text(r, p, 13.5f, cMuted, false);
            pt.setPadding(dp(10), 0, 0, 0);
            pt.setLayoutParams(new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }

        LinearLayout panic = card(content);
        text(panic, "Emergency stop", 16, cText, true);
        text(panic, "Stops the agent immediately and disables its "
                + "accessibility control. Re-enable in Setup when ready.",
                13.5f, cMuted, false).setPadding(0, dp(6), 0, 0);
        Button pb = button(panic, "PANIC STOP", BTN_DANGER, R.drawable.ic_stop,
                v -> {
                    taskState.forceStop();
                    AgentEngine.cancelCurrent();
                    if (speech != null) speech.stopRecording();
                    AgentAccessibilityService a = AgentAccessibilityService.instance;
                    if (a != null) a.disableSelf();
                    toast("Agent stopped and accessibility control disabled. "
                            + "Re-enable in Setup when ready.");
                    render();
                });
        pb.setBackground(ripple(rounded(dark ? 0xFF3D1616 : 0xFFFDE8E8,
                cDanger, 16)));
        pb.setMinHeight(dp(60));

        LinearLayout risks = card(content);
        LinearLayout rr = row(risks, 0);
        rr.addView(icon(R.drawable.ic_warn, cAmber, 20));
        TextView rt = text(rr, "Honest residual risks", 15, cText, true);
        rt.setPadding(dp(10), 0, 0, 0);
        rt.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        ImageView chev = icon(R.drawable.ic_chevron, cMuted, 22);
        chev.setRotation(showRisks ? 180 : 0);
        rr.addView(chev);
        rr.setMinimumHeight(dp(48));
        rr.setOnClickListener(v -> { showRisks = !showRisks; render(true); });
        if (showRisks) {
            text(risks, "No software is literally 100% secure. Accessibility "
                    + "control is powerful by design — only enable it for this "
                    + "app, which you can audit (source included). Other apps "
                    + "you command may use the internet themselves. The APK is "
                    + "debug-signed (sideload identity, not Play Store). The "
                    + "local model can make mistakes — Strict Mode and "
                    + "two-step confirmation exist so mistakes can't execute "
                    + "risky actions alone.", 13.5f, cMuted, false)
                    .setPadding(0, dp(10), 0, 0);
        }
    }

    private String friendlyPermission(String p) {
        if (p.endsWith("RECORD_AUDIO"))
            return "Microphone — push-to-talk only, no always-listening";
        if (p.endsWith("SET_ALARM")) return "Set alarms / timers";
        if (p.endsWith("INTERNET"))
            return "Internet — ONLY user-tapped model downloads from "
                    + "allow-listed HuggingFace hosts";
        if (p.endsWith("ACCESS_NETWORK_STATE"))
            return "Network state — only to warn before a multi-GB "
                    + "download on mobile data";
        return p;
    }

    // ---------------- Setup tab ----------------
    private LinearLayout stepCard(int num, String title, boolean done) {
        LinearLayout c = card(content);
        LinearLayout hr = row(c, 0);
        TextView circle = new TextView(this);
        circle.setText(done ? "✓" : String.valueOf(num));
        circle.setTextColor(done ? cOnAccent : cText);
        circle.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        circle.setGravity(Gravity.CENTER);
        circle.setBackground(rounded(done ? cGreen : cChipBg, 0, 999));
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(dp(36), dp(36));
        cp.rightMargin = dp(12);
        hr.addView(circle, cp);
        text(hr, title, 16, cText, true);
        return c;
    }

    private void renderSetup() {
        sectionTitle(content, "Setup");
        if (detailed())
            text(content, "One-time checklist for your the target phone (HyperOS).",
                    14, cMuted, false);

        // Self-diagnosis first: if something is broken, this card says
        // what and how to fix it (same report as saying "doctor").
        LinearLayout healthCard = card(content);
        text(healthCard, "Health check", 16, cText, true);
        String report = new AgentEngine(this).healthReport(false);
        if (!detailed()) {
            String[] lines = report.split("\n");
            StringBuilder shortReport = new StringBuilder();
            for (int i = 0; i < Math.min(2, lines.length); i++)
                shortReport.append(lines[i]).append("\n");
            for (String line : lines)
                if (line.startsWith("Fix first:"))
                    shortReport.append(line).append("\n");
            report = shortReport.toString().trim()
                    + "\nSay \u201cdoctor\u201d anytime for the full check.";
        }
        text(healthCard, report, 13.5f, cMuted, false)
                .setPadding(0, dp(8), 0, 0);

        LinearLayout uiCard = card(content);
        text(uiCard, "Interface", 16, cText, true);
        segmented(uiCard, new String[]{"Simple", "Detailed"},
                detailed() ? "Detailed" : "Simple", o -> {
                    prefs.edit().putString(UiLogic.PREF_DETAIL,
                            UiLogic.prefValue("Detailed".equals(o))).apply();
                    toast("Detailed".equals(o)
                            ? "Detailed — all explanations shown."
                            : "Simple — essentials only, details behind taps.");
                    render();
                });
        if (detailed())
            text(uiCard, "Simple hides explanations, not safety: warnings, "
                    + "confirmations and problem diagnostics always show.",
                    12.5f, cMuted, false).setPadding(0, dp(8), 0, 0);

        boolean a11y = AgentAccessibilityService.instance != null;
        LinearLayout s1 = stepCard(1, "Accessibility control", a11y);
        text(s1, a11y
                        ? "“Local Agent control” is ON. The agent can read the "
                          + "screen structure and tap/type for you, fully offline."
                        : "Enable “Local Agent control”. If it's greyed out: "
                          + "Settings → Apps → Local Agent → ⋮ → Allow "
                          + "restricted settings, then enable accessibility.",
                14, cMuted, false).setPadding(0, dp(10), 0, 0);
        if (!a11y) button(s1, "Open Accessibility settings", BTN_PRIMARY,
                R.drawable.ic_setup,
                v -> startActivity(new Intent(
                        Settings.ACTION_ACCESSIBILITY_SETTINGS)));

        boolean mic = checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED;
        LinearLayout s2 = stepCard(2, "Microphone", mic);
        text(s2, mic
                        ? "Granted. Used for push-to-talk, and for the "
                          + "wake word only in the mode you pick below."
                        : "Needed for push-to-talk voice commands (and "
                          + "the wake word mode you pick below).",
                14, cMuted, false).setPadding(0, dp(10), 0, 0);
        if (!mic) button(s2, "Grant microphone", BTN_PRIMARY, R.drawable.ic_mic,
                v -> {
                    pendingVoiceAfterPermission = true;
                    pendingVoiceTestOnly = true;
                    requestPermissions(new String[]{
                            Manifest.permission.RECORD_AUDIO}, 1);
                });

        LinearLayout s3 = stepCard(3, "Voice — diagnostics & language",
                speech.isReady() || Stt.diagnostics(this).onDeviceAvailable);
        text(s3, voiceDiagDetail(), 13.5f, cMuted, false)
                .setPadding(0, dp(10), 0, 0);
        button(s3, "Test voice (hears you, executes nothing)",
                BTN_PRIMARY, R.drawable.ic_mic, v -> startVoice(true));
        if (!mic) button(s3, "Grant microphone", BTN_SECONDARY,
                R.drawable.ic_mic,
                v -> {
                    pendingVoiceAfterPermission = true;
                    pendingVoiceTestOnly = true;
                    requestPermissions(new String[]{
                            Manifest.permission.RECORD_AUDIO}, 1);
                });
        if (!speech.isReady()) button(s3,
                "Install offline voice — one tap", BTN_SECONDARY,
                R.drawable.ic_models,
                v -> confirmInstall("whisper-small-asr", false));
        segmented(s3, new String[]{"auto", "en", "ar"}, speech.language(),
                o -> {
                    prefs.edit().putString("speech_lang", o).apply();
                    render();
                });
        text(s3, "auto = detect Arabic / English / more. The "
                + "transcriber only hears — the separate executor model "
                + "runs tasks.", 12.5f, cMuted, false)
                .setPadding(0, dp(8), 0, 0);
        divider(s3);
        switchRow(s3, "Speak results aloud",
                "Android TTS; offline only if its voice data is downloaded. "
                        + "Off by default.",
                prefs.getBoolean("tts_enabled", false),
                (v, checked) -> prefs.edit()
                        .putBoolean("tts_enabled", checked).apply());
        switchRow(s3, "Narrate progress",
                "Short updates while working (looking, planning, acting). "
                        + "Say \"stop\" any time to interrupt; a new command "
                        + "replaces the running one.",
                prefs.getBoolean("narration_enabled", true),
                (v, checked) -> prefs.edit()
                        .putBoolean("narration_enabled", checked).apply());

        LinearLayout s4 = stepCard(4, "Keep accessibility ON (HyperOS)", a11y);
        long lastDisc = prefs.getLong("a11y_last_disconnect_ms", 0);
        if (!a11y && lastDisc > 0)
            text(s4, "⚠ Accessibility disconnected at "
                    + new SimpleDateFormat("MMM d, HH:mm", Locale.getDefault())
                            .format(new Date(lastDisc))
                    + " (recorded in the Logs tab). On HyperOS this is "
                    + "usually the system killing the service in the "
                    + "background — work through the checklist below, then "
                    + "re-enable it in step 1.",
                    14, cAmber, false).setPadding(0, dp(10), 0, 0);
        text(s4, (!detailed() && a11y)
                ? "Accessibility is ON. If HyperOS turns it off, switch "
                  + "Interface to Detailed for the full checklist, or open "
                  + "app settings below (Battery → No restrictions, "
                  + "Autostart ON, lock in Recents)."
                : "HyperOS aggressively kills background services. Do all "
                + "of these:\n"
                + "1. Battery: Settings → Apps → Local Agent → Battery → "
                + "“No restrictions”.\n"
                + "2. Autostart: same app page → Autostart ON.\n"
                + "3. Lock in Recents: open Local Agent, go to Recents, "
                + "long-press / swipe down on its card → tap the lock icon "
                + "(“never kill this app”).\n"
                + "4. Pause-unused-apps OFF: same app page → turn off "
                + "“Pause app activity if unused” if present (it can "
                + "revoke accessibility).\n"
                + "5. Re-check after HyperOS updates — they can silently "
                + "disable accessibility for sideloaded apps.\n"
                + "Disconnects are recorded in the Logs tab so you can see "
                + "when it happened.",
                14, cMuted, false).setPadding(0, dp(10), 0, 0);
        button(s4, "Open app settings (battery / autostart / pause-unused)",
                BTN_SECONDARY, R.drawable.ic_setup,
                v -> startActivity(new Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + getPackageName()))));
        button(s4, "Open battery-optimization settings", BTN_SECONDARY,
                R.drawable.ic_setup, v -> {
                    try {
                        startActivity(new Intent(
                                Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
                    } catch (Exception e) {
                        startActivity(new Intent(
                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.parse("package:" + getPackageName())));
                    }
                });
        if (!a11y) button(s4, "Re-enable accessibility control", BTN_PRIMARY,
                R.drawable.ic_setup,
                v -> startActivity(new Intent(
                        Settings.ACTION_ACCESSIBILITY_SETTINGS)));

        LinearLayout s5 = stepCard(5, "Use it from anywhere", a11y);
        text(s5, !detailed()
                ? "Floating bubble (tap ✦ over any app), Quick Settings "
                  + "tile, and home-screen widget/shortcuts."
                : "Three ways to reach Local Agent without opening it first:\n\n"
                + "1. Floating bubble (recommended): a small ✦ bubble floats "
                + "over other apps and your home screen. Tap it for a "
                + "command sheet (type, 🎤 talk, Stop) right over the "
                + "current app; drag to move it; long-press to hide it "
                + "until you open Local Agent again. It auto-hides in "
                + "banking/payment/password apps and inside Local Agent, "
                + "and never captures the screen itself. Needs "
                + "accessibility ON (step 1); no extra permission.\n\n"
                + "2. Quick Settings tile: swipe down twice → edit (pencil) "
                + "→ add the “Local Agent” tile. One tap opens the Agent "
                + "tab from anywhere.\n\n"
                + "3. Home-screen widget + shortcuts: long-press your home "
                + "screen → Widgets → Local Agent (Command / 🎤 Voice "
                + "buttons), or long-press the Local Agent icon for "
                + "Agent / Voice shortcuts.",
                14, cMuted, false).setPadding(0, dp(10), 0, 0);
        switchRow(s5, "Floating bubble",
                a11y ? "Show the ✦ bubble over other apps."
                     : "Turn accessibility ON first (step 1); the bubble "
                       + "appears when the service connects.",
                prefs.getBoolean("bubble_enabled", true),
                (v, checked) -> {
                    prefs.edit().putBoolean("bubble_enabled", checked).apply();
                    AgentAccessibilityService.refreshBubble();
                    toast(checked
                            ? "Bubble on — look for ✦ over other apps."
                            : "Bubble off.");
                });
        switchRow(s5, "Highlight on screen (teach mode)",
                "\u201cShow me where Wi-Fi is\u201d circles it without "
                        + "tapping; auto-hides in 7s, never over "
                        + "banking/password apps.",
                prefs.getBoolean("annotate_enabled", true),
                (v, checked) -> {
                    prefs.edit().putBoolean("annotate_enabled", checked)
                            .apply();
                    if (!checked
                            && AgentAccessibilityService.instance != null)
                        AgentAccessibilityService.instance
                                .clearAnnotation();
                });
        button(s5, "Add Quick Settings tile", BTN_SECONDARY,
                R.drawable.ic_setup, v -> requestAddTile());
        button(s5, "Add home-screen shortcut (Voice)", BTN_SECONDARY,
                R.drawable.ic_mic, v -> requestPinVoiceShortcut());

        // Wake word: all three modes, customizable phrase. Honest
        // status: the acoustic detector model is not bundled yet, so
        // nothing listens in the background in this build — settings
        // are saved and "Agent, <command>" already works via
        // push-to-talk/typing. No fake listening, ever.
        LinearLayout wakeCard = card(content);
        text(wakeCard, "Wake word — “Agent”", 16, cText, true);
        WakeLogic.Mode wakeMode = WakeLogic.modeFromPref(
                prefs.getString(WakeLogic.PREF_MODE, null));
        String wakePhrase = prefs.getString(WakeLogic.PREF_PHRASE,
                WakeLogic.DEFAULT_PHRASE);
        text(wakeCard, !detailed()
                ? "Detector not bundled yet — nothing listens in the "
                  + "background. Your mode/phrase are saved; “"
                  + wakePhrase + ", open Camera” works by voice/typing."
                : "Mode (default: screen-on only, battery-safe). "
                + "Always listening costs the most battery and needs "
                + "HyperOS autostart + no battery restrictions. "
                + "Detector status: not bundled yet — this build does "
                + "NOT listen in the background; your mode/phrase are "
                + "saved for when the small on-device keyword model "
                + "lands. Meanwhile “" + wakePhrase + ", open Camera” "
                + "works via push-to-talk, bubble and typing, through "
                + "the same safety gates.", 13.5f, cMuted, false)
                .setPadding(0, dp(10), 0, 0);
        segmented(wakeCard,
                new String[]{"Off", "Screen-on only", "Always listening"},
                WakeLogic.label(wakeMode), o -> {
                    WakeLogic.Mode m = o.equals("Off") ? WakeLogic.Mode.OFF
                            : o.equals("Always listening")
                                    ? WakeLogic.Mode.ALWAYS
                                    : WakeLogic.Mode.SCREEN_ON;
                    prefs.edit().putString(WakeLogic.PREF_MODE,
                            WakeLogic.prefValue(m)).apply();
                    toast("Wake word mode: " + o
                            + " (detector not bundled yet — nothing "
                            + "listens in the background in this build).");
                    render();
                });
        EditText phraseInput = new EditText(this);
        phraseInput.setText(wakePhrase);
        phraseInput.setHint("Wake phrase, e.g. agent");
        phraseInput.setTextSize(15.5f);
        phraseInput.setTextColor(cText);
        phraseInput.setHintTextColor(cMuted);
        phraseInput.setBackground(rounded(cSurface2, cBorder, 14));
        phraseInput.setPadding(dp(14), dp(10), dp(14), dp(10));
        phraseInput.setMinHeight(dp(52));
        phraseInput.setSingleLine(true);
        phraseInput.setContentDescription("Wake phrase");
        wakeCard.addView(phraseInput, matchWrap(10));
        button(wakeCard, "Save wake phrase", BTN_SECONDARY,
                R.drawable.ic_mic, v -> {
                    String norm = WakeLogic.normalizePhrase(
                            phraseInput.getText().toString());
                    if (norm == null) {
                        toast("Phrase not saved: use 2–30 letters/digits/"
                                + "spaces, not a common word like “ok”.");
                        return;
                    }
                    prefs.edit().putString(WakeLogic.PREF_PHRASE, norm)
                            .apply();
                    toast("Wake phrase saved: “" + norm + "”");
                    render();
                });

        LinearLayout sInstall = stepCard(6, "Install the best model",
                modelInstalled(AgentQuality.BEST_MODEL_ID));
        text(sInstall, "One tap installs " + AgentQuality.BEST_MODEL_NAME
                + " (smarter balanced default) — download, SHA-256 verify, "
                + "activate. No manual file hunting.", 14, cMuted, false)
                .setPadding(0, dp(10), 0, 0);
        installCard(sInstall, AgentQuality.BEST_MODEL_ID,
                "Best model");
        if (!modelInstalled("whisper-small-asr"))
            installCard(sInstall, "qwen3-asr-06b",
                    "Offline voice (Arabic + English)");

        LinearLayout sQuality = stepCard(7, "Quality: best outcome", true);
        text(sQuality, !detailed()
                ? "Best outcome: plan, verify, retry. Fast: fewer checks."
                : "Best outcome (recommended): the agent plans "
                + "first, verifies every step, reflects and retries when "
                + "a tap does nothing, snaps taps to real screen elements, "
                + "and self-checks before saying done. Slower, far fewer "
                + "failures. Fast: lean loop, fewer checks.",
                14, cMuted, false).setPadding(0, dp(10), 0, 0);
        segmented(sQuality, new String[]{"Best outcome", "Fast"},
                "fast".equals(prefs.getString("quality_mode", "best"))
                        ? "Fast" : "Best outcome",
                o -> {
                    prefs.edit().putString("quality_mode",
                            o.equals("Fast") ? "fast" : "best").apply();
                    toast(o.equals("Fast")
                            ? "Fast mode — fewer checks."
                            : "Best outcome mode — plan, verify, retry.");
                    render(true);
                });

        LinearLayout paceCard = card(content);
        text(paceCard, "Action speed & takeover", 16, cText, true);
        PaceLogic.Mode paceMode = PaceLogic.modeFromPref(
                prefs.getString(PaceLogic.PREF_PACE, null));
        text(paceCard, !detailed()
                ? PaceLogic.description(paceMode)
                : "How long the agent waits between actions. "
                  + "Deliberate: easier to follow, best for "
                  + "slow-loading apps. Fast: quickest feel, may miss "
                  + "slow screens. Safety checks are identical at "
                  + "every speed.\n"
                  + PaceLogic.description(paceMode),
                13.5f, cMuted, false).setPadding(0, dp(10), 0, 0);
        segmented(paceCard,
                new String[]{"Deliberate", "Balanced", "Fast"},
                PaceLogic.label(paceMode), o -> {
                    PaceLogic.Mode m = o.equals("Deliberate")
                            ? PaceLogic.Mode.DELIBERATE
                            : o.equals("Fast") ? PaceLogic.Mode.FAST
                                    : PaceLogic.Mode.BALANCED;
                    prefs.edit().putString(PaceLogic.PREF_PACE,
                            PaceLogic.prefValue(m)).apply();
                    toast("Action speed: " + o + ".");
                    render();
                });
        switchRow(paceCard, "Yield when I touch the screen",
                "If you tap, type or scroll in another app while a "
                        + "task is running, the agent stops and hands "
                        + "control back. Only the kind of touch is "
                        + "detected — never what you typed.",
                prefs.getBoolean(PaceLogic.PREF_TAKEOVER, true),
                (v, checked) -> prefs.edit()
                        .putBoolean(PaceLogic.PREF_TAKEOVER, checked)
                        .apply());

        LinearLayout warmCard = card(content);
        text(warmCard, "Model keep-warm (speed)", 16, cText, true);
        WarmLogic.Mode warmMode = LlamaEngine.warmMode(this);
        LlamaEngine warmEngine = LlamaEngine.shared(this);
        text(warmCard, WarmLogic.description(warmMode)
                + (detailed()
                    ? "\nExecutor: " + (warmEngine.isLoaded()
                            ? "loaded in RAM" : "not loaded")
                      + (warmEngine.lastLoadMs() >= 0
                            ? " · last load "
                              + LatencyLogic.formatMs(
                                    warmEngine.lastLoadMs()) : "")
                      + " · Voice model: " + (speech.isLoaded()
                            ? "loaded" : "not loaded")
                      + ". A loaded-but-idle model uses RAM, ~no CPU; "
                      + "reloading is the slow part keep-warm avoids."
                    : ""),
                13.5f, cMuted, false).setPadding(0, dp(10), 0, 0);
        segmented(warmCard, new String[]{"Off", "Smart", "Always"},
                WarmLogic.label(warmMode), o -> {
                    WarmLogic.Mode m = o.equals("Off")
                            ? WarmLogic.Mode.OFF
                            : o.equals("Always") ? WarmLogic.Mode.ALWAYS
                                    : WarmLogic.Mode.SMART;
                    prefs.edit().putString(WarmLogic.PREF,
                            WarmLogic.prefValue(m)).apply();
                    if (m == WarmLogic.Mode.OFF) {
                        LlamaEngine.shared(this).unloadNow();
                        speech.unloadNow();
                    } else {
                        LlamaEngine.preloadAsync(this);
                        speech.preloadAsync();
                    }
                    toast("Keep-warm: " + o + ".");
                    render();
                });
        LinearLayout warmBtns = row(warmCard, 4);
        smallButton(warmBtns, "Load now", BTN_SECONDARY,
                R.drawable.ic_models, v -> {
                    LlamaEngine.preloadAsync(this, true);
                    speech.preloadAsync(true);
                    toast("Loading models in background…");
                });
        smallButton(warmBtns, "Unload now", BTN_SECONDARY,
                R.drawable.ic_stop, v -> {
                    boolean a = LlamaEngine.shared(this).unloadNow();
                    boolean b = speech.unloadNow();
                    toast(a && b ? "Models unloaded — RAM freed."
                            : "A task is using a model; it unloads "
                              + "when the task finishes.");
                    render();
                });

        prefCard();
        toolPackCard();

        LinearLayout s6 = stepCard(8, "Test it offline", false);
        text(s6, "Turn on Airplane mode and try a command — typed, bubble, "
                + "tile and voice all work offline after the one-time "
                + "model download.", 14, cMuted, false)
                .setPadding(0, dp(10), 0, 0);
        button(s6, "Go to Agent tab", BTN_SECONDARY, R.drawable.ic_agent,
                v -> { tab = "Agent"; render(); });

        LinearLayout privacy = card(content);
        text(privacy, "Logs & privacy", 16, cText, true);
        text(privacy, "Auto-delete logs after", 13, cMuted, true)
                .setPadding(0, dp(12), 0, 0);
        String[] dayOpts = {"1 day", "3 days", "7 days", "14 days", "30 days"};
        int[] dayVals = {1, 3, 7, 14, 30};
        String sel = logs.retentionDays() + (logs.retentionDays() == 1
                ? " day" : " days");
        segmented(privacy, dayOpts, sel, o -> {
            int d = dayVals[java.util.Arrays.asList(dayOpts).indexOf(o)];
            logs.setRetentionDays(d);
            logs.purgeExpired();
            toast("Logs auto-delete after " + d + " days.");
            render();
        });
        text(privacy, "Default 7 days. Purged on launch, after each session, "
                + "and daily.", 12.5f, cMuted, false).setPadding(0, dp(8), 0, 0);
        divider(privacy);
        switchRow(privacy, "Lock Logs tab",
                "Require biometrics / PIN to open Logs.",
                prefs.getBoolean("logs_biometric_gate", false),
                (v, checked) -> {
                    prefs.edit().putBoolean("logs_biometric_gate", checked).apply();
                    logsUnlocked = !checked;
                });

        LinearLayout sum = card(content);
        LinearLayout sr = row(sum, 0);
        sr.addView(icon(R.drawable.ic_shield, cAccent, 20));
        TextView st = text(sr, "Security summary", 15, cText, true);
        st.setPadding(dp(10), 0, 0, 0);
        text(sum, detailed()
                ? "INTERNET only for user-tapped, allow-listed, "
                  + "hash-verified model/tool downloads · no analytics, "
                  + "crash SDKs, MCP server, ADB bridge, WebView or cloud "
                  + "endpoints · exported components limited to launcher, QS "
                  + "tile, accessibility · banking/payment/password/OTP "
                  + "hard-denied · two-step confirmation gates · encrypted "
                  + "logs, no screenshots · model files SHA-256 pinned."
                : "Downloads you tap only · banking/password apps denied · "
                  + "risky actions ask twice · encrypted auto-deleting logs.",
                13, cMuted, false).setPadding(0, dp(10), 0, 0);
    }

    /** Ask Android to add our QS tile (API 33+); older/HyperOS fallback
     *  is manual QS-panel editing, explained in the toast. */
    private void requestAddTile() {
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            try {
                android.app.StatusBarManager sbm = (android.app.StatusBarManager)
                        getSystemService(Context.STATUS_BAR_SERVICE);
                sbm.requestAddTileService(
                        new android.content.ComponentName(this,
                                AgentTileService.class),
                        "Local Agent",
                        android.graphics.drawable.Icon.createWithResource(
                                this, R.drawable.ic_launcher),
                        getMainExecutor(),
                        result -> toast(result
                                == android.app.StatusBarManager
                                        .TILE_ADD_REQUEST_RESULT_TILE_ADDED
                                ? "Tile added — swipe down to use it."
                                : "Tile not added. Swipe down twice → edit "
                                  + "(pencil) → add “Local Agent” manually."));
                return;
            } catch (Exception ignored) { /* fall through to manual */ }
        }
        toast("Swipe down twice → edit (pencil) → drag “Local Agent” "
                + "into your Quick Settings tiles.");
    }

    /** Pin a Voice shortcut to the home screen (launcher permitting). */
    private void requestPinVoiceShortcut() {
        try {
            android.content.pm.ShortcutManager sm =
                    getSystemService(android.content.pm.ShortcutManager.class);
            if (sm != null && sm.isRequestPinShortcutSupported()) {
                Intent i = new Intent(this, MainActivity.class)
                        .setAction(Intent.ACTION_VIEW)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                                | Intent.FLAG_ACTIVITY_CLEAR_TOP)
                        .putExtra("open_tab", "Agent")
                        .putExtra("start_voice", true);
                android.content.pm.ShortcutInfo info =
                        new android.content.pm.ShortcutInfo.Builder(
                                this, "voice-pinned")
                        .setShortLabel("Voice command")
                        .setLongLabel("Local Agent offline voice command")
                        .setIcon(android.graphics.drawable.Icon
                                .createWithResource(this, R.drawable.ic_mic))
                        .setIntent(i)
                        .build();
                if (sm.requestPinShortcut(info, null)) {
                    toast("Shortcut requested — confirm on your home screen.");
                    return;
                }
            }
        } catch (Exception ignored) { /* fall through */ }
        toast("Launcher didn't allow pinning. Long-press home screen → "
                + "Widgets → Local Agent instead.");
    }

    // ---- Category rankings (best-three badges) ----
    private static final String[] GROUNDING_TOP = {"deixis-08b", "manina-4b", "goclick-l"};
    private static final String[] ARABIC_TOP = {"qwen35-4b", "gemma4-e4b", "gemma4-e2b"};
    private static final String[] CLEAN_TOP = {"guiowl15-2b", "guiowl15-4b", "holo31-4b"};
    private static final String[] VOICE_TOP = {"qwen3-asr-06b", "gemma4-e2b", "gemma4-e4b"};
    private static final String[] GENERAL_TOP = {"gemma4-e4b", "gemma4-e2b", "qwen35-4b"};

    private static int rankIn(String[] list, String id) {
        for (int i = 0; i < list.length; i++) if (list[i].equals(id)) return i;
        return 99;
    }

    /** Transparent balance: 0.5*intel + 0.3*speedScore + 0.2*lightScore. */
    static double balanceScore(ModelCatalog.Model m) {
        double intel = Math.max(0, m.intelNum);
        double speedScore = (6 - m.speedRank) / 5.0 * 100;
        double lightScore = Math.max(0, 100 - m.ramNum * 12);
        return 0.5 * intel + 0.3 * speedScore + 0.2 * lightScore;
    }

    private String topNames(List<ModelCatalog.Model> pool, String cat) {
        List<ModelCatalog.Model> sorted = new ArrayList<>(pool);
        switch (cat) {
            case "intel": sorted.sort(Comparator.comparingDouble(m -> -m.intelNum)); break;
            case "speed": sorted.sort(Comparator.comparingInt(m -> m.speedRank)); break;
            case "light": sorted.sort(Comparator.comparingDouble(m -> m.ramNum)); break;
            default: sorted.sort(Comparator.comparingDouble(m -> -balanceScore(m)));
        }
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < Math.min(3, sorted.size()); i++) {
            if (i > 0) b.append(", ");
            b.append("#").append(i + 1).append(" ").append(sorted.get(i).name);
        }
        return b.toString();
    }

    private List<String> rankBadgeList(ModelCatalog.Model m) {
        List<ModelCatalog.Model> pool = new ArrayList<>();
        for (ModelCatalog.Model x : ModelCatalog.MODELS) if (x.balanced) pool.add(x);
        List<String> out = new ArrayList<>();
        String[][] cats = {{"intel", "Intelligence-GUI"}, {"speed", "Speed"},
                {"light", "Lowest-hardware"}, {"balance", "Balance"}};
        for (String[] c : cats) {
            List<ModelCatalog.Model> sorted = new ArrayList<>(pool);
            switch (c[0]) {
                case "intel": sorted.sort(Comparator.comparingDouble(x -> -x.intelNum)); break;
                case "speed": sorted.sort(Comparator.comparingInt(x -> x.speedRank)); break;
                case "light": sorted.sort(Comparator.comparingDouble(x -> x.ramNum)); break;
                default: sorted.sort(Comparator.comparingDouble(x -> -balanceScore(x)));
            }
            for (int i = 0; i < Math.min(3, sorted.size()); i++)
                if (sorted.get(i).id.equals(m.id))
                    out.add("#" + (i + 1) + " " + c[1]);
        }
        int g = rankIn(GROUNDING_TOP, m.id); if (g < 3) out.add("#" + (g + 1) + " Grounding");
        int ar = rankIn(ARABIC_TOP, m.id); if (ar < 3) out.add("#" + (ar + 1) + " Arabic");
        int cl = rankIn(CLEAN_TOP, m.id); if (cl < 3) out.add("#" + (cl + 1) + " Clean-license");
        int vo = rankIn(VOICE_TOP, m.id); if (vo < 3) out.add("#" + (vo + 1) + " Voice/audio");
        int ge = rankIn(GENERAL_TOP, m.id); if (ge < 3) out.add("#" + (ge + 1) + " Intelligence-general");
        return out;
    }

    private static String baseFamily(ModelCatalog.Model m) {
        String id = m.id;
        if (id.startsWith("gemma") || id.startsWith("gemini")) return "Google Gemma/Gemini";
        if (id.startsWith("qwen")) return "Qwen (Alibaba)";
        if (id.startsWith("minicpm")) return "MiniCPM (OpenBMB)";
        if (id.startsWith("smolvlm")) return "SmolVLM (Hugging Face)";
        if (id.startsWith("moondream")) return "Moondream";
        if (id.startsWith("glm")) return "GLM (Zhipu/Z.ai)";
        if (id.startsWith("internvl")) return "InternVL (OpenGVLab)";
        return "Qwen-based fine-tune";
    }

    /** Optional spoken results via Android's TTS engine (system service;
     *  offline only if its voice data is downloaded — app itself has no
     *  INTERNET permission). Off by default; toggle in Setup. */
    private void speak(String text) {
        if (!prefs.getBoolean("tts_enabled", false) || text == null) return;
        if (tts == null) tts = new TextToSpeech(this, st -> {
            if (st == TextToSpeech.SUCCESS)
                tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "result");
        });
        else tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "result");
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }
}
