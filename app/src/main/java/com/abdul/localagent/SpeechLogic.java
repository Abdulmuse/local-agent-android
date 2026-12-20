package com.abdul.localagent;

/** Pure speech logic (no Android deps, unit-tested): VAD end-of-speech,
 *  ASR prompt per language, transcript cleanup. */
public final class SpeechLogic {
    private SpeechLogic() {}

    /** Qwen3-ASR conditioning context (system turn only, per llama.cpp
     *  common_chat_get_asr_prompt: user turn is audio-only, language is
     *  detected from audio). Empty = auto-detect, the default. The native
     *  bridge builds the exact template; instruction text next to the
     *  audio made the model echo the "assistant" role header. */
    public static String promptFor(String lang) {
        if ("en".equals(lang)) return "The speech is in English.";
        if ("ar".equals(lang)) return "The speech is in Arabic.";
        return "";
    }

    /** Strip ASR/template artifacts from the START only: "language X
     *  <asr_text>", leaked "assistant" role header, special tokens.
     *  Mid-sentence "assistant" is genuine speech and kept, except a
     *  leading vocative before a command verb ("assistant open camera"). */
    public static String cleanTranscript(String raw) {
        if (raw == null) return "";
        String t = raw.replace("<|im_start|>", "\n")
                      .replace("<|im_end|>", "\n")
                      .replace("<|endoftext|>", "").trim();
        int i = t.indexOf("<asr_text>");
        if (i >= 0) t = t.substring(i + "<asr_text>".length()).trim();
        for (int guard = 0; guard < 4; guard++) {
            String low = t.toLowerCase(java.util.Locale.ROOT);
            if (low.startsWith("language ")) {
                int nl = t.indexOf('\n');
                // "language English" header line, or whole output is header
                if (nl >= 0) { t = t.substring(nl + 1).trim(); continue; }
                if (t.split("\\s+").length <= 3) return "";
                break;
            }
            if (low.startsWith("assistant\n") || low.startsWith("assistant:")
                    || low.startsWith("assistant\r")) {
                t = t.substring("assistant".length()).replaceFirst("^[:\\s]+", "").trim();
                continue;
            }
            if (low.equals("assistant")) return "";
            java.util.regex.Matcher m = java.util.regex.Pattern.compile(
                "^assistant[,\\s]+(open|turn|tap|scroll|call|send|play|set|show|go|close|start|stop|read|type|search|find)\\b",
                java.util.regex.Pattern.CASE_INSENSITIVE).matcher(t);
            if (m.find()) { t = t.substring(m.start(1)).trim(); continue; }
            break;
        }
        return t.trim();
    }

    /** Result of prepare(): normalized PCM + exactly what gain was
     *  applied, so diagnostics prove the ASR heard boosted audio. */
    public static final class Prepared {
        public final float[] pcm;
        public final float gain, peakBefore, peakAfter;
        public final double rmsBefore, rmsAfter;
        Prepared(float[] pcm, float gain, float pb, double rb,
                 float pa, double ra) {
            this.pcm = pcm; this.gain = gain; peakBefore = pb;
            rmsBefore = rb; peakAfter = pa; rmsAfter = ra;
        }
        public String describe() {
            return String.format(java.util.Locale.ROOT,
                "gain %.1fx, peak %.3f->%.2f, RMS %.4f->%.3f",
                gain, peakBefore, peakAfter, rmsBefore, rmsAfter);
        }
    }

    /** Prepare recorded PCM for ASR: remove DC offset, trim leading/
     *  trailing silence with a RELATIVE threshold (keep 200ms padding),
     *  then aggressively normalize quiet speech: peak -> 0.92, gain up
     *  to 100x, soft-clipped. Root cause fixed 2026-12-20: the maintainer's phone
     *  delivered peak 0.030 / RMS 0.0046 (-30dB) via VOICE_RECOGNITION;
     *  the old code capped gain at 12x AND returned un-normalized audio
     *  when no 20ms frame exceeded an absolute RMS 0.008 trim threshold
     *  — exactly his capture — so Qwen3-ASR heard near-silence and
     *  returned empty. Gain now applies on EVERY path. Pure +
     *  unit-tested; audio stays in RAM. */
    public static Prepared prepare(float[] in, int sampleRate) {
        if (in == null || in.length == 0)
            return new Prepared(new float[0], 1f, 0f, 0, 0f, 0);
        double mean = 0;
        for (float v : in) mean += v;
        mean /= in.length;
        float[] x = new float[in.length];
        float peak = 0; double sumSq = 0;
        for (int i = 0; i < in.length; i++) {
            x[i] = (float) (in[i] - mean);
            peak = Math.max(peak, Math.abs(x[i]));
            sumSq += (double) x[i] * x[i];
        }
        double rmsBefore = Math.sqrt(sumSq / x.length);
        // Relative trim: a frame is speech if its RMS is a real fraction
        // of the loudest frame (quiet captures still trim correctly),
        // with a tiny absolute floor so pure noise is not "speech".
        int frame = Math.max(1, sampleRate / 50); // 20ms
        int frames = (x.length + frame - 1) / frame;
        double[] frms = new double[frames];
        double maxFrms = 0;
        for (int f = 0; f < frames; f++) {
            int s = f * frame, n = Math.min(frame, x.length - s);
            double sum = 0;
            for (int i = s; i < s + n; i++) sum += (double) x[i] * x[i];
            frms[f] = Math.sqrt(sum / n);
            maxFrms = Math.max(maxFrms, frms[f]);
        }
        double thresh = Math.max(0.0012, maxFrms * 0.10);
        int first = -1, last = -1;
        for (int f = 0; f < frames; f++) {
            if (frms[f] > thresh) {
                if (first < 0) first = f * frame;
                last = Math.min(x.length, (f + 1) * frame);
            }
        }
        float[] out;
        if (first < 0) {
            out = x; // no speech frames; still normalize (caller gates)
        } else {
            int pad = sampleRate * 200 / 1000;
            out = java.util.Arrays.copyOfRange(x,
                    Math.max(0, first - pad),
                    Math.min(x.length, last + pad));
        }
        // Gain: target peak 0.92, up to 40x (peak 0.03 -> ~31x, RMS
        // 0.0046 -> ~0.14, normal speech level for ASR). Soft clip so
        // boosted peaks/transients never hard-clip into distortion.
        float gain = 1f;
        if (peak > 0.002f && peak < 0.92f)
            gain = Math.min(100f, 0.92f / peak);
        float peakAfter = 0; double sumAfter = 0;
        for (int i = 0; i < out.length; i++) {
            float v = out[i] * gain;
            if (v > 0.85f) v = 0.85f + (float) Math.tanh((v - 0.85f) / 0.15f) * 0.14f;
            else if (v < -0.85f) v = -0.85f - (float) Math.tanh((-v - 0.85f) / 0.15f) * 0.14f;
            out[i] = v;
            peakAfter = Math.max(peakAfter, Math.abs(v));
            sumAfter += (double) v * v;
        }
        double rmsAfter = out.length == 0 ? 0
                : Math.sqrt(sumAfter / out.length);
        return new Prepared(out, gain, peak, rmsBefore, peakAfter, rmsAfter);
    }

    public static float[] preparePcm(float[] in, int sampleRate) {
        return prepare(in, sampleRate).pcm;
    }

    /** Plain-language meaning of Android SpeechRecognizer error codes
     *  (values mirror android.speech.SpeechRecognizer.ERROR_*; kept pure
     *  so it is unit-testable and identical in UI, bubble and Logs). */
    public static String recognizerError(int code) {
        switch (code) {
            case 1: return "Speech recognizer network timeout (error 1). "
                    + "The Android recognizer wanted a network path; this app "
                    + "never uses cloud speech. Tap Install offline voice (Models tab) "
                    + "for fully in-app voice.";
            case 2: return "Speech recognizer network error (error 2). "
                    + "Tap Install offline voice (Models tab) for fully in-app voice.";
            case 3: return "Microphone audio error (error 3). Check the mic "
                    + "permission in Setup and that no other app is using "
                    + "the microphone.";
            case 4: return "Speech recognizer server error (error 4). "
                    + "Tap Install offline voice (Models tab) for fully in-app voice.";
            case 5: return "Speech recognizer client error (error 5) — often "
                    + "means HyperOS has no working on-device recognizer. "
                    + "Tap Install offline voice (Models tab) for fully in-app voice.";
            case 6: return "Didn't hear anything (error 6, speech timeout). "
                    + "Tap Push to talk and speak right away, close to the mic.";
            case 7: return "Heard sound but couldn't recognize words "
                    + "(error 7, no match). Try again, or tap Install offline voice "
                    + "in Models (better Arabic + English, fully offline).";
            case 8: return "Speech recognizer is busy (error 8). Wait a "
                    + "second and tap Push to talk again.";
            case 9: return "Microphone permission missing (error 9). Grant "
                    + "it in Setup step 2, then tap Push to talk again.";
            case 10: return "Too many speech requests (error 10). Wait a "
                    + "moment and try again.";
            case 11: return "Speech service disconnected (error 11) — the "
                    + "system recognizer died. Tap Install offline voice (Models tab) "
                    + "for fully in-app voice.";
            case 12: return "Speech language not supported by the Android "
                    + "recognizer (error 12). Tap Install offline voice (Models tab) "
                    + "(Arabic + English, fully offline).";
            case 13: return "Speech language pack not downloaded (error 13). "
                    + "This app won't download it; tap Install offline voice in "
                    + "Models instead (fully offline).";
            default: return "Speech recognition failed (error " + code + "). "
                    + "Type the command, or tap Install offline voice in Models.";
        }
    }

    /** One-tap voice install help (no manual file import needed:
     *  the app downloads + SHA-256-verifies both files itself). */
    public static final String ASR_INSTALL_HELP =
            "Tap Install offline voice (Models tab \u2192 Qwen3-ASR-0.6B "
            + "speech \u2192 Install): one tap downloads + verifies "
            + "Qwen3-ASR-0.6B-Q8_0.gguf (805 MB) + "
            + "mmproj-Qwen3-ASR-0.6B-Q8_0.gguf (214 MB), then voice "
            + "works fully offline.";

    /** Adaptive energy VAD. The old absolute RMS 0.012 threshold never
     *  fired on the maintainer's quiet capture (overall RMS 0.0046), so speech
     *  was never "heard". Now: speech = frame RMS above a low absolute
     *  floor AND well above the tracked noise floor; silence = RMS
     *  fallen to a small fraction of the loudest speech frame. Stop
     *  after 1.2s of such silence (engine requires 2.5s + min length,
     *  so ongoing quiet speech is never cut). */
    public static final class Vad {
        static final double FLOOR = 0.0028; // quiet-speech floor
        static final int SILENCE_MS = 1200;
        public boolean heardSpeech = false;
        private int silenceMs = 0;
        private double noiseFloor = 0.0008;
        private double peakRms = 0;
        public int silenceMs() { return silenceMs; }
        public boolean feed(float[] frame, int frameMs) {
            double rms = frameRms(frame, frame == null ? 0 : frame.length);
            double speechThresh = Math.max(FLOOR, noiseFloor * 3.0);
            if (rms > speechThresh) {
                heardSpeech = true; silenceMs = 0;
                peakRms = Math.max(peakRms, rms);
                return false;
            }
            // Track room noise only from non-speech frames.
            noiseFloor = noiseFloor * 0.9 + rms * 0.1;
            if (heardSpeech) {
                double silenceThresh = Math.max(0.0018, peakRms * 0.15);
                if (rms <= silenceThresh) {
                    silenceMs += frameMs;
                    if (silenceMs >= SILENCE_MS) return true;
                } else {
                    silenceMs = 0; // quiet speech continues; don't cut
                }
            }
            return false;
        }
    }

    /** Audio capture diagnostics (no audio stored): proves whether the
     *  mic delivered samples and at what level, so "didn't catch that"
     *  is never a mystery. */
    public static final class AudioDiag {
        public final int samples, sampleRate, readErrors;
        public final float peak;
        public final double rms;
        public final String source;
        AudioDiag(int samples, int sr, float peak, double rms,
                  String source, int readErrors) {
            this.samples = samples; sampleRate = sr; this.peak = peak;
            this.rms = rms; this.source = source;
            this.readErrors = readErrors;
        }
        public double seconds() {
            return sampleRate == 0 ? 0 : samples / (double) sampleRate;
        }
        public boolean silent() { return peak < 0.005f; }
        public String describe() {
            return String.format(java.util.Locale.ROOT,
                "mic %s, %.1fs audio, %d samples, peak %.3f, RMS %.4f%s%s",
                source, seconds(), samples, peak, rms,
                readErrors > 0 ? ", " + readErrors + " read errors" : "",
                silent() ? " — microphone delivered (near-)silence; "
                    + "check mic permission, that no other app holds "
                    + "the mic, and speak close to the phone" : "");
        }
    }

    public static AudioDiag diagnose(float[] pcm, int sampleRate,
                                     String source, int readErrors) {
        float peak = 0; double sum = 0;
        if (pcm != null) for (float v : pcm) {
            peak = Math.max(peak, Math.abs(v));
            sum += (double) v * v;
        }
        double rms = pcm == null || pcm.length == 0 ? 0
                : Math.sqrt(sum / pcm.length);
        return new AudioDiag(pcm == null ? 0 : pcm.length, sampleRate,
                peak, rms, source == null ? "?" : source, readErrors);
    }

    /** RMS of one frame (live level meter). */
    public static double frameRms(float[] frame, int n) {
        if (frame == null || n <= 0) return 0;
        double sum = 0;
        int m = Math.min(n, frame.length);
        for (int i = 0; i < m; i++) sum += (double) frame[i] * frame[i];
        return Math.sqrt(sum / m);
    }

    /** Log-scale mic level 0..1000 for the meter. Linear scaling made
     *  real speech invisible (RMS 0.0046 -> 27/1000). Map -60dB..-8dB
     *  to 0..1000: quiet speech RMS 0.005 reads ~270, normal 0.05
     *  reads ~650, loud 0.3 reads ~950. */
    public static int levelPercent(double rms) {
        if (rms <= 0.0001) return 0;
        double db = 20.0 * Math.log10(rms);
        double pct = (db + 60.0) / 52.0;
        return (int) Math.round(Math.max(0, Math.min(1, pct)) * 1000);
    }

    /** Unicode level bars for bubble/status text (0..10 blocks). */
    public static String levelBars(double rms) {
        int blocks = (int) Math.round(levelPercent(rms) / 100.0);
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 10; i++) b.append(i < blocks ? '▇' : '▁');
        return b.toString();
    }

    /** Streaming level smoother: fast attack, slow decay, peak-hold.
     *  Raw 50ms RMS jittered the meter and hid whether speech was
     *  actually detected; this gives a stable live readout plus a
     *  heardSpeech flag the UI can show ("● hearing you"). Pure. */
    public static final class LevelSmoother {
        private double level = 0, peak = 0;
        public boolean heardSpeech = false;
        public double feed(double rms) {
            if (rms > Vad.FLOOR) heardSpeech = true;
            // Attack instantly, decay ~15%/frame so pauses don't flicker.
            level = rms >= level ? rms : level * 0.85 + rms * 0.15;
            peak = Math.max(rms, peak * 0.97);
            return level;
        }
        public double level() { return level; }
        public double peak() { return peak; }
        public void reset() { level = 0; peak = 0; heardSpeech = false; }
    }

    /** Normalize a voice transcript into a command: strip fillers and
     *  wake words, fix the ASR confusions seen on-device (whats app,
     *  you tube, wi fi, blue tooth, flash light, scroll dawn), drop
     *  trailing punctuation. Content words are never invented; Arabic
     *  text passes through apart from filler stripping. Pure. */
    public static String normalizeVoiceCommand(String raw) {
        if (raw == null) return "";
        String t = cleanTranscript(raw).trim()
                .replaceAll("[.!?]+$", "").trim();
        // Leading fillers / politeness / wake words (repeatable).
        for (int guard = 0; guard < 4; guard++) {
            String low = t.toLowerCase(java.util.Locale.ROOT);
            String stripped = null;
            for (String f : new String[]{"um ", "uh ", "erm ", "please ",
                    "agent ", "hey agent ", "ok agent ", "okay agent "}) {
                if (low.startsWith(f)) {
                    stripped = t.substring(f.length()).trim();
                    break;
                }
            }
            if (stripped == null) break;
            t = stripped;
        }
        // Known ASR splits/confusions, whole-word only.
        t = t.replaceAll("(?i)\\bwhats app\\b", "WhatsApp")
             .replaceAll("(?i)\\bwhat's app\\b", "WhatsApp")
             .replaceAll("(?i)\\byou tube\\b", "YouTube")
             .replaceAll("(?i)\\bwi fi\\b", "wifi")
             .replaceAll("(?i)\\bblue tooth\\b", "bluetooth")
             .replaceAll("(?i)\\bflash light\\b", "flashlight")
             .replaceAll("(?i)\\bscrol\\b", "scroll")
             .replaceAll("(?i)\\b(scroll) dawn\\b", "$1 down")
             .replaceAll("(?i)\\b(scroll) doun\\b", "$1 down")
             .replaceAll("\\s+", " ").trim();
        return t;
    }

    /** Should the user confirm/edit this transcript before it runs?
     *  Deterministic safe commands auto-run (Skydive-fast); anything
     *  the parser doesn't recognize (model task) or that needs a
     *  confirmation gate gets an edit/run step first, so a misheard
     *  word never silently drives the phone. Pure. */
    public static boolean needsTranscriptConfirm(String command) {
        if (command == null || command.trim().isEmpty()) return true;
        java.util.List<CommandParser.Step> steps =
                CommandParser.parse(command);
        for (CommandParser.Step s : steps)
            if (s.kind == CommandParser.Kind.UNKNOWN) return true;
        return ConfirmGate.requiredForCommand(command, null, false) > 0;
    }

    /** Latency line for the fixed panel: voice + execution measured
     *  on this phone, never estimated. -1 = not measured yet. */
    public static String latencyLine(long sttMs, long execMs) {
        if (sttMs < 0 && execMs < 0) return "";
        StringBuilder b = new StringBuilder();
        if (sttMs >= 0) b.append("Voice ").append(formatMs(sttMs));
        if (execMs >= 0) {
            if (b.length() > 0) b.append(" · ");
            b.append("Done in ").append(formatMs(execMs));
        }
        if (sttMs >= 0 && execMs >= 0)
            b.append(" · total ").append(formatMs(sttMs + execMs));
        return b.toString();
    }
    static String formatMs(long ms) {
        return ms < 1000 ? ms + "ms"
                : String.format(java.util.Locale.ROOT, "%.1fs", ms / 1000.0);
    }
}
