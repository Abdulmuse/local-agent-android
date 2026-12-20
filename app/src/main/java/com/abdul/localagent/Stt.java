package com.abdul.localagent;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;

import java.util.ArrayList;

/** Push-to-talk speech-to-text interface.
 *  Fallback implementation: Android ON-DEVICE recognizer only
 *  (createOnDeviceSpeechRecognizer, API 31+). The cloud-capable
 *  createSpeechRecognizer path is deliberately never used. Note honestly:
 *  the recognizer is a system service; we cannot audit the OEM service
 *  (this app's internet is only for user-tapped model downloads). On many HyperOS builds
 *  there is NO working on-device recognizer at all — that is reported in
 *  plain language (never silently) with one-tap Install offline voice,
 *  the primary fully in-app STT (SpeechEngine). No wake word.
 *  SpeechRecognizer MUST be created/used/destroyed on the main
 *  thread (Android throws otherwise) — listen() may be called from
 *  the speech worker thread (bubble fallback), so everything here
 *  is posted to the main looper. */
public interface Stt {
    void listen(Callback cb);
    interface Callback { void onText(String text); void onError(String msg); }

    /** Diagnostics for Setup/Agent "why does voice not work?" — checked
     *  live, never assumed. */
    final class Diagnostics {
        public final boolean recognitionAvailable;
        public final boolean onDeviceAvailable;
        Diagnostics(boolean r, boolean o) {
            recognitionAvailable = r; onDeviceAvailable = o;
        }
        public String describe() {
            if (onDeviceAvailable)
                return "Android on-device recognizer: available on this phone "
                        + "(fallback until offline voice is installed).";
            if (recognitionAvailable)
                return "Android on-device recognizer: NOT available on this "
                        + "phone (only a cloud-capable recognizer exists, "
                        + "which this app refuses to use). Voice needs the "
                        + "in-app Qwen3-ASR model — see below.";
            return "Android speech recognizer: none found on this phone "
                    + "(common on HyperOS). Voice needs the in-app "
                    + "Qwen3-ASR model — see below.";
        }
    }

    static Diagnostics diagnostics(Context ctx) {
        boolean rec = false, onDev = false;
        try { rec = SpeechRecognizer.isRecognitionAvailable(ctx); }
        catch (Exception ignored) {}
        try { onDev = SpeechRecognizer.isOnDeviceRecognitionAvailable(ctx); }
        catch (Exception ignored) {}
        return new Diagnostics(rec, onDev);
    }

    final class AndroidOnDevice implements Stt {
        private final Context ctx;
        public AndroidOnDevice(Context ctx) {
            this.ctx = ctx.getApplicationContext();
        }
        public void listen(Callback cb) {
            // SpeechRecognizer is main-thread-only; the bubble calls
            // this from the ASR worker thread after an empty result.
            if (Looper.myLooper() != Looper.getMainLooper()) {
                new Handler(Looper.getMainLooper())
                        .post(() -> listen(cb));
                return;
            }
            Diagnostics d = diagnostics(ctx);
            if (!d.onDeviceAvailable) {
                cb.onError("Voice can't work yet: " + d.describe() + " "
                        + SpeechLogic.ASR_INSTALL_HELP);
                return;
            }
            final SpeechRecognizer sr;
            try {
                sr = SpeechRecognizer.createOnDeviceSpeechRecognizer(ctx);
            } catch (Exception e) {
                cb.onError("Voice failed to start: " + e.getMessage() + ". "
                        + SpeechLogic.ASR_INSTALL_HELP);
                return;
            }
            final boolean[] done = {false};
            sr.setRecognitionListener(new RecognitionListener() {
                public void onResults(Bundle b) {
                    if (done[0]) return; done[0] = true;
                    ArrayList<String> r = b.getStringArrayList(
                            SpeechRecognizer.RESULTS_RECOGNITION);
                    try { sr.destroy(); } catch (Exception ignored) {}
                    if (r != null && !r.isEmpty()
                            && !r.get(0).trim().isEmpty())
                        cb.onText(r.get(0).trim());
                    else cb.onError(SpeechLogic.recognizerError(7));
                }
                public void onError(int e) {
                    if (done[0]) return; done[0] = true;
                    try { sr.destroy(); } catch (Exception ignored) {}
                    cb.onError(SpeechLogic.recognizerError(e));
                }
                public void onReadyForSpeech(Bundle b) {}
                public void onBeginningOfSpeech() {}
                public void onRmsChanged(float v) {}
                public void onBufferReceived(byte[] b) {}
                public void onEndOfSpeech() {}
                public void onPartialResults(Bundle b) {}
                public void onEvent(int t, Bundle b) {}
            });
            try {
                Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                        .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                        .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false);
                sr.startListening(i);
            } catch (Exception e) {
                if (!done[0]) {
                    done[0] = true;
                    try { sr.destroy(); } catch (Exception ignored) {}
                    cb.onError("Voice failed to start: " + e.getMessage()
                            + ". " + SpeechLogic.ASR_INSTALL_HELP);
                }
            }
        }
    }
}
