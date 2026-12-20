package com.abdul.localagent;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.PowerManager;

import java.io.File;

/** Fully in-app, offline speech-to-text: Qwen3-ASR-0.6B GGUF running in the
 *  same audited llama.cpp/libmtmd engine as the vision model (audio mmproj).
 *  Push-to-talk only — no wake word, no always-listening. Audio lives in
 *  RAM only, never stored or sent.
 *
 *  Recording: tap to start, tap again to stop (max 15s); auto-stop
 *  only after real speech + 2.5s silence. Source order MIC first:
 *  on HyperOS VOICE_RECOGNITION applied aggressive suppression and
 *  delivered peak 0.030/RMS 0.0046 (-30dB) on the maintainer's phone, and the
 *  old code accepted any non-empty capture so it never fell through
 *  to MIC. UNPROCESSED/VOICE_RECOGNITION/CAMCORDER remain fallbacks
 *  for zero/error capture. Captured PCM is aggressively gain-
 *  normalized (SpeechLogic.prepare, up to 100x, soft-clipped) before
 *  ASR on every path, and diagnostics report the gain applied.
 *  Audio is 16kHz mono PCM16 -> float /32768, exactly what the
 *  libmtmd audio path expects. Live level callbacks (log-scale
 *  meter) drive the mic meter. */
public final class SpeechEngine {
    public static final String MODEL_ID = "qwen3-asr-06b";
    static final int SAMPLE_RATE = 16000;
    static final int MAX_SECONDS = 15;

    private final Context ctx;
    private final File modelFile, mmprojFile;
    private long handle = 0;
    private volatile boolean recording = false;
    /** 0 idle, 1 recording, 2 transcribing. Separate states so a tap
     *  during transcription is not mistaken for tap-to-stop and a
     *  wedged session can be cancelled/reset from the UI. */
    private volatile int state = 0;
    private volatile long sessionGen = 0;
    private volatile String lastDiagnostics = "";
    /** Measured transcribe time of the last utterance (includes model
     *  load on first use after idle-unload). -1 = none yet. */
    private volatile long lastTranscribeMs = -1;
    public long lastTranscribeMs() { return lastTranscribeMs; }
    private Thread idleThread;
    private int leases = 0;
    private volatile long lastLoadMs = -1;
    private volatile boolean preloading = false;
    private boolean forceWarmOnce = false;

    // One shared ASR engine: MainActivity and the bubble each used to
    // construct their own, so alternating entry points loaded two
    // copies of Qwen3-ASR and reloaded after every 90s idle window.
    private static volatile SpeechEngine shared;
    public static SpeechEngine shared(Context ctx) {
        SpeechEngine e = shared;
        if (e == null) {
            synchronized (SpeechEngine.class) {
                e = shared;
                if (e == null) { e = new SpeechEngine(ctx); shared = e; }
            }
        }
        return e;
    }
    public boolean isLoaded() { synchronized (this) { return handle != 0; } }
    public long lastLoadMs() { return lastLoadMs; }

    /** Load ASR in background (e.g. while recording) per WarmLogic. */
    public void preloadAsync() { preloadAsync(false); }

    public void preloadAsync(boolean force) {
        try {
            int[] pr = LlamaEngine.probes(ctx);
            if (!force && !WarmLogic.shouldPreload(
                    LlamaEngine.warmMode(ctx),
                    pr[0], pr[1] == 1, pr[2], pr[3] == 1)) return;
            synchronized (this) {
                if (handle != 0 || preloading || !isReady()) return;
                preloading = true;
                if (force) forceWarmOnce = true;
            }
            Thread t = new Thread(() -> {
                try {
                    synchronized (SpeechEngine.this) {
                        ensureLoadedLocked();
                        if (leases == 0) scheduleIdleUnload();
                    }
                } catch (Throwable ignored) {
                } finally { preloading = false; }
            }, "asr-preload");
            t.setDaemon(true);
            t.start();
        } catch (Throwable ignored) { }
    }

    private void ensureLoadedLocked() throws Exception {
        if (handle != 0) return;
        long t0 = System.currentTimeMillis();
        handle = LlamaEngine.loadAudio(modelFile.getAbsolutePath(),
                                       mmprojFile.getAbsolutePath());
        lastLoadMs = System.currentTimeMillis() - t0;
        if (handle == 0)
            throw new IllegalStateException("speech model load failed: "
                    + LlamaEngine.lastError());
    }

    /** Force-unload (Setup). False while recording/transcribing. */
    public boolean unloadNow() {
        synchronized (this) {
            if (state != 0 || leases > 0) return false;
            if (idleThread != null) idleThread.interrupt();
            if (handle != 0) { LlamaEngine.freeHandle(handle); handle = 0; }
            return true;
        }
    }

    public SpeechEngine(Context ctx) {
        this.ctx = ctx.getApplicationContext();
        modelFile = LocalModelEngine.modelFile(ctx.getFilesDir(), MODEL_ID);
        mmprojFile = LocalModelEngine.mmprojFile(ctx.getFilesDir(), MODEL_ID);
    }

    public boolean ggufImported() { return validGguf(modelFile); }
    public boolean mmprojImported() { return validGguf(mmprojFile); }
    static boolean validGguf(File f) {
        try {
            if (!f.exists() || f.length() < 1_000_000) return false;
            byte[] head = new byte[4];
            try (java.io.FileInputStream in =
                         new java.io.FileInputStream(f)) {
                if (in.read(head) != 4) return false;
            }
            return ModelStateLogic.isGgufHeader(head);
        } catch (Exception e) { return false; }
    }
    public boolean isBusy() { return state != 0; }
    public long sessionGen() { return sessionGen; }
    public boolean isTranscribing() { return state == 2; }
    /** Hard reset: invalidate the session; late results are dropped. */
    public void cancel() {
        sessionGen++;
        recording = false;
        state = 0;
    }
    public boolean nativeOk() { return LlamaEngine.nativeOk(); }
    public String lastDiagnostics() { return lastDiagnostics; }

    private WhisperAsr whisper;
    public boolean whisperReady() {
        if (whisper == null) whisper = new WhisperAsr(ctx);
        return whisper.isReady();
    }
    public boolean isReady() {
        return whisperReady()
                || (LlamaEngine.nativeOk() && ggufImported()
                    && mmprojImported());
    }

    public String status() {
        if (whisperReady())
            return "Speech model ready (Whisper Small, on-device).";
        if (!LlamaEngine.nativeOk())
            return "Native llama.cpp library not in this APK build ("
                 + LlamaEngine.nativeErr() + ").";
        if (!ggufImported() || !mmprojImported())
            return "Offline voice model not installed (or incomplete) "
                 + "yet — tap Install offline voice (one tap, "
                 + "hash-verified). Until then push-to-talk uses "
                 + "Android's on-device recognizer if this phone has one.";
        if (whisperReady())
            return "Speech model ready (Whisper Small, on-device, "
                    + "sherpa-onnx runtime bundled).";
        return handle != 0 ? "Speech model loaded (Qwen3-ASR, on-device)."
                           : "Speech model installed; loads on first push-to-talk.";
    }

    public String language() {
        SharedPreferences p = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE);
        return p.getString("speech_lang", "auto");
    }

    static String promptFor(String lang) { return SpeechLogic.promptFor(lang); }
    static String cleanTranscript(String raw) { return SpeechLogic.cleanTranscript(raw); }

    public interface Callback {
        void onText(String text, String source);
        void onError(String msg);
        void onStatus(String msg);
        /** Live mic level while recording (rms 0..1, elapsed ms). */
        default void onLevel(double rms, long elapsedMs) {}
    }

    /** Record (tap-to-stop / speech+silence / 15s), then transcribe.
     *  Empty/silent results are errors WITH diagnostics so the caller
     *  can fall back to the Android on-device recognizer once. */
    public void listen(Callback cb) {
        if (!isReady()) { cb.onError(status()); return; }
        PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
        if (pm != null && pm.getCurrentThermalStatus()
                >= PowerManager.THERMAL_STATUS_SEVERE) {
            cb.onError("Phone is thermally throttling; speech paused. Try again when cooler.");
            return;
        }
        if (state == 1) { cb.onError("Already listening."); return; }
        if (state == 2) {
            cb.onError("Still transcribing the last voice command — "
                    + "wait a moment, or tap Stop to reset voice.");
            return;
        }
        recording = true;
        state = 1;
        lastDiagnostics = "";
        final long gen = ++sessionGen;
        // Overlap model loads with speaking: ASR loads while the user
        // talks (not after), and the executor preloads so a model task
        // doesn't pay reload latency after transcription.
        preloadAsync();
        LlamaEngine.preloadAsync(ctx);
        synchronized (this) { leases++; }
        new Thread(() -> {
            try {
                Capture cap = record(cb);
                if (gen != sessionGen) return; // cancelled/reset
                state = 2;
                if (lastDiagnostics.isEmpty())
                    lastDiagnostics = cap.diag.describe();
                if (cap.pcm.length < SAMPLE_RATE / 10) {
                    cb.onError("Didn't catch that — recording too short ("
                            + lastDiagnostics + "). Tap Push to talk, "
                            + "speak, then tap again to stop.");
                    return;
                }
                if (cap.diag.silent()) {
                    cb.onError("Didn't catch that — " + lastDiagnostics);
                    return;
                }
                cb.onStatus("Transcribing on-device… (" + lastDiagnostics + ")");
                String text = transcribe(cap.pcm);
                if (gen != sessionGen) return; // Stop/timeout won
                // Empty = model heard silence-equivalent (host-verified:
                // silence -> "language None<asr_text>"). Retry ladder:
                // raw unprocessed PCM (in case gain/trim hurt), then
                // explicit language context. Each attempt's native
                // diagnostics accumulate in lastDiagnostics.
                if (text.isEmpty() && cap.rawPcm != null
                        && cap.rawPcm.length >= SAMPLE_RATE / 10) {
                    cb.onStatus("ASR empty — retrying with raw audio…");
                    text = transcribe(cap.rawPcm);
                }
                if (text.isEmpty()) {
                    cb.onStatus("ASR empty — retrying with language "
                            + "context…");
                    text = transcribe(cap.pcm,
                            "The speech is in English or Arabic.");
                }
                if (text.isEmpty())
                    cb.onError("Didn't catch that — ASR returned empty ("
                            + lastDiagnostics + ").");
                else cb.onText(text, lastEngine.isEmpty()
                            ? "voice:local" : lastEngine);
            } catch (Throwable e) {
                if (gen == sessionGen)
                    cb.onError("Speech failed: " + e.getMessage()
                            + (lastDiagnostics.isEmpty() ? ""
                               : " (" + lastDiagnostics + ")"));
            } finally {
                if (gen == sessionGen) { recording = false; state = 0; }
                synchronized (SpeechEngine.this) {
                    leases = Math.max(0, leases - 1);
                    if (leases == 0) scheduleIdleUnload();
                }
            }
        }, "speech").start();
    }

    public void stopRecording() { recording = false; }
    public boolean isRecording() { return state == 1; }

    private static final class Capture {
        final float[] pcm;      // gain-normalized/trimmed
        final float[] rawPcm;   // untouched capture, for ASR retry
        final SpeechLogic.AudioDiag diag;
        Capture(float[] pcm, float[] rawPcm,
                SpeechLogic.AudioDiag diag) {
            this.pcm = pcm; this.rawPcm = rawPcm; this.diag = diag;
        }
    }

    private static final int[] SOURCES = {
        MediaRecorder.AudioSource.MIC,
        MediaRecorder.AudioSource.UNPROCESSED,
        MediaRecorder.AudioSource.VOICE_RECOGNITION,
        MediaRecorder.AudioSource.CAMCORDER,
    };
    private static String sourceName(int s) {
        switch (s) {
            case MediaRecorder.AudioSource.VOICE_RECOGNITION:
                return "VOICE_RECOGNITION";
            case MediaRecorder.AudioSource.MIC: return "MIC";
            case MediaRecorder.AudioSource.UNPROCESSED: return "UNPROCESSED";
            case MediaRecorder.AudioSource.CAMCORDER: return "CAMCORDER";
            default: return "source" + s;
        }
    }

    private Capture record(Callback cb) throws Exception {
        int minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        if (minBuf <= 0) minBuf = SAMPLE_RATE * 2;
        StringBuilder tried = new StringBuilder();
        for (int source : SOURCES) {
            AudioRecord rec = null;
            try {
                rec = new AudioRecord(source, SAMPLE_RATE,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        Math.max(minBuf * 4, SAMPLE_RATE * 2));
                if (rec.getState() != AudioRecord.STATE_INITIALIZED) {
                    tried.append(sourceName(source)).append(":uninit ");
                    continue;
                }
                rec.startRecording();
                if (rec.getRecordingState()
                        != AudioRecord.RECORDSTATE_RECORDING) {
                    tried.append(sourceName(source)).append(":not-recording ");
                    continue;
                }
                Capture cap = readLoop(rec, source, cb);
                // Real samples (even if quiet) = this source works; only
                // fall through to the next source on zero/error capture.
                if (cap.diag.samples > 0 && cap.diag.readErrors == 0)
                    return cap;
                if (cap.diag.samples > SAMPLE_RATE / 2) return cap;
                tried.append(sourceName(source)).append(":")
                     .append(cap.diag.samples).append("samples/");
                lastDiagnostics = cap.diag.describe();
                if (!recording) return cap; // user tapped stop; don't restart
            } catch (Exception e) {
                tried.append(sourceName(source)).append(":")
                     .append(e.getClass().getSimpleName()).append(" ");
            } finally {
                if (rec != null) {
                    try { rec.stop(); } catch (Exception ignored) {}
                    rec.release();
                }
            }
            if (!recording) break;
        }
        throw new IllegalStateException("microphone delivered no audio ("
                + tried.toString().trim() + "). Check mic permission and "
                + "that no other app is using the microphone.");
    }

    private Capture readLoop(AudioRecord rec, int source, Callback cb) {
        // Growable float buffer (avoid boxing every sample).
        float[] all = new float[SAMPLE_RATE * 4];
        int count = 0, readErrors = 0;
        short[] buf = new short[800]; // 50ms frames for a lively meter
        SpeechLogic.Vad vad = new SpeechLogic.Vad();
        long startMs = System.currentTimeMillis();
        long lastLevelMs = 0;
        cb.onStatus("Listening… speak now, tap again to stop");
        while (recording && count < SAMPLE_RATE * MAX_SECONDS) {
            int n = rec.read(buf, 0, buf.length);
            if (n < 0) { // ERROR / ERROR_INVALID_OPERATION / ERROR_DEAD_OBJECT
                readErrors++;
                if (readErrors > 20) break;
                try { Thread.sleep(20); } catch (InterruptedException e) { break; }
                continue;
            }
            if (n == 0) continue;
            if (count + n > all.length) {
                float[] bigger = new float[Math.min(
                        SAMPLE_RATE * MAX_SECONDS, all.length * 2)];
                System.arraycopy(all, 0, bigger, 0, count);
                all = bigger;
            }
            float[] frame = new float[n];
            for (int i = 0; i < n; i++) {
                frame[i] = buf[i] / 32768f;
                all[count++] = frame[i];
            }
            long now = System.currentTimeMillis();
            if (now - lastLevelMs >= 100) {
                lastLevelMs = now;
                cb.onLevel(SpeechLogic.frameRms(frame, n), now - startMs);
            }
            // Auto-stop ONLY after real speech + long silence, and never
            // before 1.5s — tap-to-stop is the primary control.
            boolean silenceDone = vad.feed(frame, n * 1000 / SAMPLE_RATE);
            if (silenceDone && vad.heardSpeech
                    && count >= SAMPLE_RATE * 3 / 2
                    && vad.silenceMs() >= 2500) break;
        }
        float[] raw = new float[count];
        System.arraycopy(all, 0, raw, 0, count);
        SpeechLogic.AudioDiag diag = SpeechLogic.diagnose(
                raw, SAMPLE_RATE, sourceName(source), readErrors);
        SpeechLogic.Prepared prep = SpeechLogic.prepare(raw, SAMPLE_RATE);
        float[] prepared = prep.pcm;
        // Never let trimming erase a short/quiet command entirely —
        // and never fall back to RAW audio (that bypassed gain
        // normalization, a root cause of ASR returning empty).
        if (prepared.length < SAMPLE_RATE / 10
                && raw.length > prepared.length)
            prepared = SpeechLogic.prepare(raw, SAMPLE_RATE).pcm;
        lastDiagnostics = diag.describe() + ", " + prep.describe();
        return new Capture(prepared, raw, diag);
    }

    private String transcribe(float[] pcm) throws Exception {
        return transcribe(pcm, promptFor(language()));
    }

    private boolean qwenReady() {
        return LlamaEngine.nativeOk() && ggufImported() && mmprojImported();
    }
    /** Which engine produced the last transcript (for source label). */
    private volatile String lastEngine = "";
    public String lastEngine() { return lastEngine; }

    private String transcribeWhisper(float[] pcm) throws Exception {
        String text = whisper.transcribe(pcm, language());
        lastDiagnostics = lastDiagnostics
                + ", engine=whisper-small/sherpa-onnx";
        lastEngine = "voice:whisper-local";
        return text == null ? "" : text.trim();
    }
    private String transcribeQwen(float[] pcm, String prompt)
            throws Exception {
        ensureLoadedLocked();
        String raw = LlamaEngine.transcribe(handle, prompt, pcm);
        String diag = LlamaEngine.lastDiag();
        if (diag != null && !diag.isEmpty())
            lastDiagnostics = lastDiagnostics + ", " + diag
                    + (raw == null ? "" : ", raw=\""
                       + raw.replaceAll("\\s+", " ")
                            .substring(0, Math.min(60, raw.length()))
                       + "\"");
        if (raw == null)
            throw new IllegalStateException("transcription failed: "
                    + LlamaEngine.lastError());
        lastEngine = "voice:qwen3-asr-local";
        return cleanTranscript(raw);
    }

    /** Auto fallback across BOTH in-app engines: Whisper first, and
     *  if it returns empty or throws and Qwen3-ASR is also installed,
     *  try Qwen on the same audio (and vice versa). One engine's
     *  silence-equivalent result no longer ends the attempt; the
     *  caller still falls back to Android's recognizer after this. */
    private synchronized String transcribe(float[] pcm, String prompt)
            throws Exception {
        long t0 = System.currentTimeMillis();
        try {
            Exception firstError = null;
            if (whisperReady()) {
                try {
                    String text = transcribeWhisper(pcm);
                    if (!text.isEmpty()) return text;
                    lastDiagnostics = lastDiagnostics
                            + ", whisper empty";
                } catch (Exception e) {
                    firstError = e;
                    lastDiagnostics = lastDiagnostics
                            + ", whisper failed: " + e.getMessage();
                }
                if (qwenReady()) {
                    String text = transcribeQwen(pcm, prompt);
                    if (!text.isEmpty()) {
                        lastDiagnostics = lastDiagnostics
                                + ", qwen fallback heard it";
                        return text;
                    }
                }
                if (firstError != null && !qwenReady()) throw firstError;
                return "";
            }
            try {
                String text = transcribeQwen(pcm, prompt);
                if (!text.isEmpty()) return text;
            } catch (Exception e) {
                firstError = e;
            }
            if (whisperReady()) {
                String text = transcribeWhisper(pcm);
                if (!text.isEmpty()) return text;
            }
            if (firstError != null) throw firstError;
            return "";
        } finally {
            lastTranscribeMs = System.currentTimeMillis() - t0;
        }
    }

    /** Caller holds this monitor. Idle window from WarmLogic:
     *  Off = unload now (lease already ended), Smart 5min/90s under
     *  pressure, Always 30min. */
    private void scheduleIdleUnload() {
        if (idleThread != null) idleThread.interrupt();
        if (handle == 0) return;
        int[] pr = LlamaEngine.probes(ctx);
        long ms = WarmLogic.idleMs(LlamaEngine.warmMode(ctx), pr[0],
                pr[1] == 1, pr[2], pr[3] == 1);
        if (forceWarmOnce) {
            forceWarmOnce = false;
            ms = Math.max(ms, WarmLogic.SMART_IDLE_MS);
        }
        if (ms <= 0) {
            if (leases == 0 && !recording) {
                LlamaEngine.freeHandle(handle); handle = 0;
            }
            return;
        }
        final long sleepMs = ms;
        idleThread = new Thread(() -> {
            try { Thread.sleep(sleepMs); } catch (InterruptedException e) { return; }
            synchronized (SpeechEngine.this) {
                if (handle != 0 && !recording && leases == 0) {
                    LlamaEngine.freeHandle(handle); handle = 0;
                }
            }
        }, "speech-idle");
        idleThread.setDaemon(true);
        idleThread.start();
    }
}
