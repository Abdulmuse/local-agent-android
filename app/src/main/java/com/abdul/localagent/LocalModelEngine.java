package com.abdul.localagent;

import java.io.File;

/** Pluggable ON-DEVICE inference. No implementation may touch the network:
 *  model inference is on-device; internet is only for user-tapped downloads. Model files
 *  are imported by the user (SAF) and SHA-256 pinned; never downloaded. */
public interface LocalModelEngine {
    boolean isReady();
    String status();
    /** One vision step. rgb = packed RGBRGB... bytes (w*h*3) or null for
     *  text-only. grammar = GBNF constraint or null. Returns raw model text
     *  for the family adapter to parse + Safety-validate. Never fakes output:
     *  throws with an honest reason when unavailable. */
    String infer(String systemPrompt, String goal, String screenTreeSummary,
                 byte[] rgb, int w, int h, String grammar) throws Exception;
    void unload();

    final class Unavailable implements LocalModelEngine {
        private final String reason;
        public Unavailable(String reason) { this.reason = reason; }
        public boolean isReady() { return false; }
        public String status() { return reason; }
        public String infer(String s, String g, String t, byte[] r, int w, int h, String gr) {
            throw new IllegalStateException(reason);
        }
        public void unload() {}
    }

    static File modelFile(File filesDir, String modelId) {
        return new File(new File(filesDir, "models"), modelId + ".gguf");
    }
    static File mmprojFile(File filesDir, String modelId) {
        return new File(new File(filesDir, "models"), modelId + "-mmproj.gguf");
    }
}
