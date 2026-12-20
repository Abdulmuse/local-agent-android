package com.abdul.localagent;

import android.content.Context;
import com.k2fsa.sherpa.onnx.FeatureConfig;
import com.k2fsa.sherpa.onnx.OfflineModelConfig;
import com.k2fsa.sherpa.onnx.OfflineRecognizer;
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig;
import com.k2fsa.sherpa.onnx.OfflineStream;
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;

/** Whisper-small (multilingual, int8 ONNX) via bundled sherpa-onnx
 *  runtime (Apache-2.0, v1.12.34, arm64 libs in APK). Replaces the
 *  Qwen3-ASR/llama audio path as default voice: that path returned
 *  empty on the maintainer's phone despite healthy audio (ARM numeric issue),
 *  while sherpa-onnx is the proven on-device ASR runtime.
 *  Model files (encoder+decoder, ~375MB) are one-tap downloaded,
 *  SHA-256 pinned in InstallCatalog; tokens.txt is bundled in assets.
 *  English strong; Arabic usable for short commands (beta, honest).
 *  Audio RAM-only, never stored or sent. */
public final class WhisperAsr {
    public static final String MODEL_ID = "whisper-small-asr";
    private final Context ctx;
    private OfflineRecognizer recognizer;

    public WhisperAsr(Context ctx) { this.ctx = ctx.getApplicationContext(); }

    public File encoderFile() {
        return LocalModelEngine.modelFile(ctx.getFilesDir(), MODEL_ID);
    }
    public File decoderFile() {
        return LocalModelEngine.mmprojFile(ctx.getFilesDir(), MODEL_ID);
    }
    public boolean isReady() {
        return encoderFile().length() > 10_000_000
                && decoderFile().length() > 10_000_000;
    }

    private File tokensFile() throws Exception {
        File f = new File(new File(ctx.getFilesDir(), "models"),
                "whisper-small-tokens.txt");
        if (!f.exists() || f.length() < 100_000) {
            f.getParentFile().mkdirs();
            try (InputStream in = ctx.getAssets()
                         .open("whisper-small-tokens.txt");
                 FileOutputStream out = new FileOutputStream(f)) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            }
        }
        return f;
    }

    public synchronized String transcribe(float[] pcm16k, String lang)
            throws Exception {
        if (recognizer == null) {
            OfflineWhisperModelConfig whisper =
                    new OfflineWhisperModelConfig();
            whisper.setEncoder(encoderFile().getAbsolutePath());
            whisper.setDecoder(decoderFile().getAbsolutePath());
            // "" = auto language ID (EN/AR code-switching).
            whisper.setLanguage("ar".equals(lang) ? "ar"
                    : "en".equals(lang) ? "en" : "");
            whisper.setTask("transcribe");
            whisper.setTailPaddings(1000);
            OfflineModelConfig model = new OfflineModelConfig();
            model.setWhisper(whisper);
            model.setTokens(tokensFile().getAbsolutePath());
            model.setNumThreads(4);
            model.setProvider("cpu");
            OfflineRecognizerConfig config =
                    new OfflineRecognizerConfig();
            config.setFeatConfig(new FeatureConfig(16000, 80, 0f));
            config.setModelConfig(model);
            config.setDecodingMethod("greedy_search");
            recognizer = new OfflineRecognizer(null, config);
        }
        OfflineStream stream = recognizer.createStream();
        try {
            stream.acceptWaveform(pcm16k, 16000);
            recognizer.decode(stream);
            String text = recognizer.getResult(stream).getText();
            return text == null ? "" : text.trim();
        } finally {
            stream.release();
        }
    }

    public synchronized void unload() {
        if (recognizer != null) { recognizer.release(); recognizer = null; }
    }
}
