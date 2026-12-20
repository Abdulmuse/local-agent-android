package com.abdul.localagent;

import java.util.Arrays;
import java.util.List;

/** Model catalog data. Scores are PUBLISHER-REPORTED, measured on servers
 *  (BF16/vLLM, varying harnesses/step budgets/Pass@k, some trained on or
 *  near the benchmark) — NOT on-phone Q4 results. Treat ±10 pts as noise.
 *  Sizes are Q4 GGUF estimates (weights + mmproj) unless noted.
 *  Source: expanded catalog research, 20 Dec 2026. Verify license at a
 *  pinned revision before shipping any model commercially. */
public final class ModelCatalog {
    private ModelCatalog() {}

    public static final class Model {
        public final String id, name, role, params, quant, size, ram, score,
                license, url, badge, adapter, note;
        // Objective metrics (filled in METRICS below). Intelligence =
        // benchmark + publisher-reported; cross-benchmark NOT comparable.
        // Speed = estimate unless a device/backend is named; never
        // device-measured yet. Hardware = download / resident RAM / thermal.
        public String intel = "N/A (no published benchmark)";
        public String speed = "estimate: see tier";
        public String thermal = "";
        public boolean balanced = false;   // 0.8-4.5B effective shortlist
        public double intelNum = -1;       // AndroidWorld % if known (sort)
        public double ramNum = 99;         // resident GB midpoint (sort)
        public int speedRank = 9;          // 1 fastest (sort)
        /** runnable = GGUF arch supported by the in-app llama.cpp/mtmd engine
         *  (Qwen3-VL/Qwen3.5 family) once files are imported. Anything else is
         *  labelled honestly so nobody thinks it runs offline in-app. */
        public String runnable = "runnable";
        Model(String id, String name, String role, String params, String size,
              String ram, String score, String license, String url,
              String badge, String adapter, String note) {
            this.id = id; this.name = name; this.role = role; this.params = params;
            this.quant = "Q4_0 (Hexagon) / Q4_K_M (CPU-GPU) + mmproj Q8";
            this.size = size; this.ram = ram; this.score = score;
            this.license = license; this.url = url; this.badge = badge;
            this.adapter = adapter; this.note = note;
        }
    }

    public static final List<Model> MODELS = Arrays.asList(
        new Model("holo31-4b", "Holo3.1-4B", "Full GUI agent", "4B", "~3.1 GB",
            "~3.9-5.0 GB", "AndroidWorld ~71-72 (publisher)",
            "Apache-2.0", "https://huggingface.co/Hcompany/Holo-3.1-4B",
            "Clean-license alternative", "holo-json",
            "JSON + native function-calling, mobile+desktop+web training. Best shippable default for 16GB."),
        new Model("guiowl15-4b", "GUI-Owl-1.5-4B-Instruct", "Full GUI agent", "4.4B", "~3.3 GB",
            "~3.9-5.0 GB", "AndroidWorld 69.8 (publisher)",
            "MIT", "https://huggingface.co/mPLUG/GUI-Owl-1.5-4B-Instruct",
            "Clean-license alternative", "guiowl-xml",
            "No-thinking fast actions, broad benchmark table. Close second to Holo."),
        new Model("guiowl15-2b", "GUI-Owl-1.5-2B-Instruct", "Full GUI agent", "2B", "~1.7 GB",
            "~2.3-3.2 GB", "AndroidWorld 67.9 (publisher)",
            "MIT", "https://huggingface.co/mPLUG/GUI-Owl-1.5-2B-Instruct",
            "DEFAULT - #1 Balance, fastest usable", "guiowl-xml",
            "Best battery/heat vs capability. Good everyday pick."),
        new Model("phonebuddy-4b", "PhoneBuddy-4B", "Full GUI agent", "4B", "~3.1 GB",
            "~3.9-5.0 GB", "AndroidWorld 83.2 claimed; real-phone 45.3%, cross-app 18%",
            "UNVERIFIED - do not ship until LICENSE checked",
            "https://huggingface.co/PhoneBuddyAI/PhoneBuddy-4B",
            "LICENSE-GATED / experimental", "guiowl-xml",
            "Highest claimed 4B score, weak cross-app. License not stated on card."),
        new Model("ui-voyager-4b", "UI-Voyager-4B", "Full GUI agent", "4B", "~3.1 GB",
            "~3.9-5.0 GB", "AndroidWorld 81.0 Pass@1 (publisher)",
            "MIT", "https://huggingface.co/MarsXL/UI-Voyager",
            "Benchmark/research - contamination flag", "guiowl-xml",
            "Trained on AndroidWorld expanded to 7k+ tasks; score least transferable."),
        new Model("gelab-zero-4b", "GELab-Zero-4B-preview (Step-GUI)", "Full GUI agent", "4B", "~3.1 GB Q4 (Q8 4.28+0.84 mmproj)",
            "~3.9-5.0 GB", "AndroidWorld 63.9 Pass@1 / 75.8 Pass@3 (publisher)",
            "Apache-2.0", "https://huggingface.co/stepfun-ai/GELab-Zero-4B-preview",
            "", "guiowl-xml", "Headline 75.86 conflates Pass@k; use 63.9 Pass@1."),
        new Model("whisper-small-asr", "Whisper Small (speech, default)", "Speech-to-text (voice commands)",
            "244M", "int8 ONNX encoder 112 MB + decoder 262 MB; runtime bundled in APK",
            "~0.6-1.0 GB est.", "English strong; Arabic short commands (beta); auto language ID",
            "MIT (Whisper) / Apache-2.0 (sherpa-onnx runtime)", "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-small",
            "VOICE - default push-to-talk STT", "asr",
            "Proven sherpa-onnx runtime bundled in the APK; one-tap model download, hash-verified, then fully offline."),
        new Model("qwen3-asr-06b", "Qwen3-ASR-0.6B (speech)", "Speech-to-text (voice commands)",
            "0.6B", "Q8_0 805 MB + mmproj-Q8_0 214 MB (ggml-org); lighter Q4_K_M 484 MB (mradermacher)",
            "~1.2-1.6 GB est.", "30 languages incl. Arabic + English, auto language ID (publisher)",
            "Apache-2.0", "https://huggingface.co/ggml-org/Qwen3-ASR-0.6B-GGUF/tree/main",
            "VOICE - push-to-talk STT", "asr",
            "Runs in-app via llama.cpp audio (libmtmd). Import GGUF + mmproj here; "
            + "it is the speech model, separate from the active GUI model. "
            + "Files: Qwen3-ASR-0.6B-Q8_0.gguf + mmproj-Qwen3-ASR-0.6B-Q8_0.gguf."),
        new Model("deixis-08b", "Deixis-0.8B-GGUF", "Grounding-only helper", "0.8B", "0.5-1.5 GB (official GGUF)",
            "~1.2-1.8 GB", "Grounding + not_found refusal (own bench)",
            "Apache-2.0", "https://huggingface.co/eschatialabs/Deixis-0.8B-GGUF",
            "Grounding helper", "deixis-json",
            "Click/box/drag/not_found JSON 0-1000. Pair with rules; no Arabic."),
        new Model("deixis-4b", "Deixis-4B-GGUF", "Grounding-only helper", "4B", "2.3-8.4 GB (official GGUF)",
            "~3.9-5.0 GB", "Grounding (own bench)",
            "Apache-2.0", "https://huggingface.co/eschatialabs/Deixis-4B-GGUF",
            "", "deixis-json", "Stronger grounder; still not a planner."),
        new Model("manina-4b", "Manina-4B-HD-1.0", "Grounding-only helper", "4B + custom head", "n/a (not GGUF)",
            "~4-5 GB est.", "ScreenSpot-v2 mobile 96.81 (publisher)",
            "Open research weights - verify", "https://huggingface.co/manina-ai/Manina-4B-HD-1.0",
            "Custom runtime needed", "custom-head",
            "Custom locator head, not llama.cpp. Needs ONNX/ExecuTorch port."),
        new Model("goclick-l", "GoClick-L 0.8B", "Grounding-only helper", "0.8B", "small (Florence-2)",
            "~1-1.5 GB est.", "ScreenSpot-v2 81.1 (publisher)",
            "MIT", "https://huggingface.co/HongxinLi/GoClick-Base",
            "", "custom-head", "Tiny/fast; needs ExecuTorch/ONNX port."),
        new Model("guiowl15-8b-think", "GUI-Owl-1.5-8B-Think", "Full GUI agent (max)", "8.8B", "~5.9 GB",
            "~6.5-8.2 GB - thermal warning", "AndroidWorld 71.6 (publisher)",
            "MIT", "https://huggingface.co/mPLUG/GUI-Owl-1.5-8B-Think",
            "Max quality 8B", "guiowl-xml",
            "Multi-second steps, heat on long tasks. Q4 only, cap ctx 4k."),
        new Model("uivenus15-8b", "UI-Venus-1.5-8B", "Full GUI agent (max)", "8B", "~5.7 GB",
            "~6.5-8.2 GB - thermal warning", "ScreenSpot-Pro 68.4; AW ~73.7 (3rd-party table)",
            "Apache-2.0", "https://huggingface.co/inclusionAI/UI-Venus-1.5-8B",
            "Max quality 8B", "guiowl-xml", "Best clean-license grounding+agent 8B."),
        new Model("maiui-8b", "MAI-UI-8B", "Full GUI agent (max)", "8.77B", "~5.9 GB",
            "~6.5-8.2 GB - thermal warning", "AndroidWorld 70.7 (publisher)",
            "Apache-2.0", "https://huggingface.co/Tongyi-MAI/MAI-UI-8B",
            "Max quality 8B", "guiowl-xml", "Alibaba Tongyi-MAI (not Microsoft)."),
        new Model("maiui-2b", "MAI-UI-2B", "Full GUI agent", "2.13B", "~1.7 GB",
            "~2.3-3.2 GB", "AndroidWorld 49.1 (publisher)",
            "Apache-2.0", "https://huggingface.co/Tongyi-MAI/MAI-UI-2B",
            "", "guiowl-xml", "Much weaker than GUI-Owl-2B."),
        new Model("sico-2b", "Sico-GUI-2B", "Full GUI agent", "2B", "~1.6 GB",
            "~2.3-3.2 GB", "AndroidWorld 41.1 (Microsoft, mean of 3)",
            "MIT", "https://huggingface.co/microsoft/Sico-GUI-2B",
            "Research/reproducibility", "sico-xml",
            "Mid-pack; trained on synthesized AndroidWorld-app tasks, English only."),
        new Model("sico-4b", "Sico-GUI-4B", "Full GUI agent", "4B", "~3.1 GB (Q4_K_M 2.7 + mmproj)",
            "~3.9-5.0 GB", "AndroidWorld 54.3 (Microsoft, mean of 3)",
            "MIT", "https://huggingface.co/microsoft/Sico-GUI-4B",
            "Research/reproducibility", "sico-xml",
            "Weakest 4B in catalog; keep only for comparison."),
        new Model("sico-9b", "Sico-GUI-9B", "Full GUI agent (max)", "9B", "~6.5 GB (Q4 5.8 + mmproj)",
            "~6.5-8.2 GB - thermal warning", "AndroidWorld 61.5 (Microsoft)",
            "MIT", "https://huggingface.co/microsoft/Sico-GUI-9B",
            "", "sico-xml", "Dominated by other 8/9B options."),
        new Model("uitars15-7b", "UI-TARS-1.5-7B", "Full GUI agent", "8.29B total", "~5.5 GB",
            "~6.5-8.2 GB - thermal warning", "Released 7B: OSWorld 27.5, SS-Pro 49.6",
            "Apache-2.0", "https://huggingface.co/ByteDance-Seed/UI-TARS-1.5-7B",
            "Legacy", "guiowl-xml",
            "Headline AW 64.2 belongs to unreleased full model. UI-TARS-2 is closed 230B - excluded."),
        new Model("qwen35-4b", "Qwen3.5-4B (general)", "General VLM / screen Q&A", "4B", "~3.4 GB w/ mmproj-F16",
            "~3.9-5.0 GB", "Base AW ~37.4 - not an agent",
            "Apache-2.0", "https://huggingface.co/Qwen/Qwen3.5-4B",
            "Screen Q&A / Arabic planner", "json",
            "201 languages; safer Arabic Q&A/drafting than GUI fine-tunes."),
        new Model("qwen35-9b", "Qwen3.5-9B (general)", "General VLM / screen Q&A", "9B", "~6.6 GB w/ mmproj-F16",
            "~6.5-8.2 GB - thermal warning", "Base AW 45.4-57.8 by harness",
            "Apache-2.0", "https://huggingface.co/Qwen/Qwen3.5-9B",
            "", "json", "Max generalist; slow."),
        new Model("qwen3vl-2b", "Qwen3-VL-2B-Instruct", "General VLM / screen Q&A", "2.1B", "Q4_K_M 1.11 + mmproj-Q8 0.445 GB (official)",
            "~2.3-3.2 GB", "General VLM, strong OCR/grounding",
            "Apache-2.0", "https://huggingface.co/Qwen/Qwen3-VL-2B-Instruct-GGUF",
            "", "json", "Official GGUF, mature llama.cpp."),
        new Model("qwen3vl-4b", "Qwen3-VL-4B-Instruct", "General VLM / screen Q&A", "4.4B", "~3.3 GB",
            "~3.9-5.0 GB", "General VLM",
            "Apache-2.0", "https://huggingface.co/Qwen/Qwen3-VL-4B-Instruct",
            "", "json", "Base of many GUI fine-tunes."),
        new Model("qwen3vl-8b", "Qwen3-VL-8B-Instruct", "General VLM / screen Q&A", "8.8B", "Q4_K_M ~5.0 + mmproj 0.75-1.16 GB",
            "~6.5-8.2 GB - thermal warning", "General VLM",
            "Apache-2.0", "https://huggingface.co/Qwen/Qwen3-VL-8B-Instruct",
            "", "json", ""),
        new Model("gemma4-e2b", "Gemma 4 E2B", "General VLM / screen Q&A", "5.1B total / 2.3B eff.", "mobile LiteRT ~1.1 GB; Q4_0 2.9 GB",
            "~2.5-3.5 GB", "No GUI benchmark",
            "Apache-2.0", "https://huggingface.co/google/gemma-4-E2B-it",
            "NPU/audio path", "json",
            "First-class LiteRT-LM + QNN NPU on SM8850, audio input. Weak GUI grounding."),
        new Model("gemma4-e4b", "Gemma 4 E4B", "General VLM / screen Q&A", "8B total / 4.5B eff.", "mobile LiteRT ~2.5 GB; Q4_0 ~4.5 GB",
            "~4-5.5 GB", "No GUI benchmark",
            "Apache-2.0", "https://huggingface.co/google/gemma-4-E4B-it",
            "NPU/audio/Arabic Q&A", "json",
            "Best NPU efficiency story; planner/Q&A, not primary actuator."),
        new Model("minicpmv46", "MiniCPM-V-4.6-1.3B", "General VLM / OCR", "1.3B", "Q4_K_M 0.53 + mmproj 1.11 GB",
            "~2-2.8 GB", "Fast OCR/Q&A",
            "Apache-2.0", "https://huggingface.co/openbmb/MiniCPM-V-4.6",
            "Fast OCR helper", "json", "mmproj bigger than LM."),
        new Model("minicpmv45", "MiniCPM-V-4.5-8B", "General VLM / OCR", "8.7B", "Q4_K_M 5.03 + mmproj 1.10 GB",
            "~6.5-8.2 GB - thermal warning", "Strong OCR generalist",
            "Apache-2.0 (verify card)", "https://huggingface.co/openbmb/MiniCPM-V-4_5",
            "", "json", ""),
        new Model("internvl35-4b", "InternVL3.5-4B", "General VLM / screen Q&A", "4.7B", "~3.4 GB est.",
            "~3.9-5.0 GB", "Good reasoning/OCR",
            "Apache-2.0 weights (verify)", "https://huggingface.co/OpenGVLab/InternVL3_5-4B",
            "", "json", "Community GGUF only; llama.cpp support less proven."),
        new Model("glm46v-flash", "GLM-4.6V-Flash", "General VLM / planner", "9.4B", "Q4_K_M 5.74 GiB",
            "~6.5-8.2 GB - thermal warning", "Native function-calling VLM",
            "MIT", "https://huggingface.co/zai-org/GLM-4.6V-Flash",
            "", "json", "llama.cpp Glm4vMoe support recent - test first."),
        new Model("smolvlm2-22b", "SmolVLM2-2.2B-Instruct", "Tiny VLM helper", "2.2B", "Q4_K_M 1.04 GiB + mmproj-Q8 565 MiB",
            "~2.3-3.2 GB", "Too weak for reliable screen QA",
            "Apache-2.0", "https://huggingface.co/HuggingFaceTB/SmolVLM2-2.2B-Instruct",
            "Smoke-test only", "json", "Official ggml GGUF."),
        new Model("moondream2", "Moondream2", "Tiny VLM helper", "1.86B", "~1.2 GB INT4 est.",
            "~2-2.8 GB", "Pointing/caption helper",
            "Apache-2.0-era (Moondream3 is BSL-1.1 - excluded)",
            "https://huggingface.co/vikhyatk/moondream2",
            "Legacy", "json", "llama.cpp mmproj quirks reported."),
        new Model("gemma4-12b", "Gemma 4 12B", "General VLM / screen Q&A (heavy)", "12B dense", "Q4_0 ~6.7 GB",
            "~7.5-9 GB - thermal warning", "No GUI benchmark",
            "Apache-2.0", "https://huggingface.co/google/gemma-4-12B-it",
            "Heavy - deprioritized", "json",
            "Fits weights on 16GB but slow/heat, no GUI training. Not recommended."),
        new Model("gemini-nano", "Gemini Nano (AICore)", "General on-device AI (system)", "system-managed", "0 GB download (system)",
            "system-managed", "No GUI benchmark; general tasks only",
            "Google AICore terms", "https://developer.android.com/ai/gemini-nano",
            "System model - check availability", "json",
            "Via Android AICore/ML Kit GenAI if the device/HyperOS build exposes it. "
            + "Not a GUI agent, cannot be imported/pinned, availability varies by device/region. "
            + "Rules agent does not depend on it."),
        new Model("gemma3n-e2b", "Gemma 3n E2B (legacy)", "General VLM / screen Q&A", "5B total / 2B eff.", "~3 GB class",
            "~3-4 GB", "No GUI benchmark",
            "Gemma Terms (not Apache)", "https://huggingface.co/google/gemma-3n-E2B-it",
            "Legacy - superseded by Gemma 4 E2B", "json", ""),
        new Model("gemma3n-e4b", "Gemma 3n E4B (legacy)", "General VLM / screen Q&A", "8B total / 4B eff.", "~4.5 GB class",
            "~4.5-5.5 GB", "No GUI benchmark",
            "Gemma Terms (not Apache)", "https://huggingface.co/google/gemma-3n-E4B-it",
            "Legacy - superseded by Gemma 4 E4B", "json", "")
    );

    // id -> {intel, speed, thermal, balanced, intelNum, ramNum, speedRank}
    private static void m(String id, String intel, String speed, String thermal,
                          boolean bal, double inum, double ram, int sr) {
        Model mod = byId(id); if (mod == null) return;
        mod.intel = intel; mod.speed = speed; mod.thermal = thermal;
        mod.balanced = bal; mod.intelNum = inum; mod.ramNum = ram; mod.speedRank = sr;
    }
    private static final String SP4 = "estimate: ~25-40 tok/s decode (Hexagon Q4_0 class; Qwen3.5-4B vendor 37-39 tok/s on v85 ref), ~1-3 s/action step incl. screenshot prefill";
    private static final String SP2 = "estimate: ~40-60 tok/s decode, ~0.6-1.5 s/action step";
    private static final String SP1 = "estimate: ~60-90 tok/s decode, ~0.3-0.8 s/action step";
    private static final String SP8 = "estimate: ~12-20 tok/s decode, ~3-8 s/action step, throttles on long tasks";
    static {
        m("holo31-4b","AndroidWorld ~71-72% (publisher, server)",""+SP4,"moderate",true,71.5,4.5,3);
        m("guiowl15-4b","AndroidWorld 69.8% (publisher, server)",SP4,"moderate",true,69.8,4.5,3);
        m("guiowl15-2b","AndroidWorld 67.9% (publisher, server)",SP2,"low-moderate",true,67.9,2.8,2);
        m("phonebuddy-4b","AndroidWorld 83.2% claimed; real-phone 45.3%, cross-app 18% (publisher)",SP4,"moderate",true,83.2,4.5,3);
        m("ui-voyager-4b","AndroidWorld 81.0% Pass@1 (publisher; trained on expanded AndroidWorld)",SP4,"moderate",true,81.0,4.5,3);
        m("gelab-zero-4b","AndroidWorld 63.9% Pass@1 / 75.8% Pass@3 (publisher)",SP4,"moderate",true,63.9,4.5,3);
        m("qwen3-asr-06b","ASR only - no AndroidWorld; 30 langs incl. Arabic (publisher)","estimate: faster-than-realtime class on flagship CPU for short commands; not device-measured","low",true,-1,1.4,1);
        m("deixis-08b","Grounding only - no AndroidWorld; refusal of absent elements 63-71% (publisher)",SP1,"low",true,-1,1.5,1);
        m("deixis-4b","Grounding only - no AndroidWorld (publisher bench)",SP4,"moderate",true,-1,4.5,3);
        m("manina-4b","ScreenSpot-v2 mobile 96.81% grounding (publisher); no AndroidWorld","estimate: single-pass locator, fast in principle; custom runtime","moderate",true,-1,4.5,2);
        m("goclick-l","ScreenSpot-v2 81.1% grounding (publisher); no AndroidWorld",SP1,"low",true,-1,1.2,1);
        m("guiowl15-8b-think","AndroidWorld 71.6% (publisher, Think = slower)",SP8,"high - heavy",false,71.6,7.4,5);
        m("uivenus15-8b","AndroidWorld ~73.7% (3rd-party table); ScreenSpot-Pro 68.4%",SP8,"high - heavy",false,73.7,7.4,5);
        m("maiui-8b","AndroidWorld 70.7% (publisher)",SP8,"high - heavy",false,70.7,7.4,5);
        m("maiui-2b","AndroidWorld 49.1% (publisher)",SP2,"low-moderate",true,49.1,2.8,2);
        m("sico-2b","AndroidWorld 41.1% (Microsoft, mean of 3, server)",SP2,"low-moderate",true,41.1,2.8,2);
        m("sico-4b","AndroidWorld 54.3% (Microsoft, mean of 3, server)",SP4,"moderate",true,54.3,4.5,3);
        m("sico-9b","AndroidWorld 61.5% (Microsoft, server)",SP8,"high - heavy",false,61.5,7.4,5);
        m("uitars15-7b","OSWorld 27.5% / ScreenSpot-Pro 49.6% released-7B (publisher)",SP8,"high - heavy",false,-1,7.4,5);
        m("qwen35-4b","General VLM; base AndroidWorld ~37.4% (not an agent); 201 languages",SP4,"moderate",true,37.4,4.5,3);
        m("qwen35-9b","General VLM; base AndroidWorld 45.4-57.8% by harness",SP8,"high - heavy",false,45.4,7.4,5);
        m("qwen3vl-2b","General VLM - no AndroidWorld headline",SP2,"low-moderate",true,-1,2.8,2);
        m("qwen3vl-4b","General VLM - no AndroidWorld headline",SP4,"moderate",true,-1,4.5,3);
        m("qwen3vl-8b","General VLM - no AndroidWorld headline",SP8,"high - heavy",false,-1,7.4,5);
        m("gemma4-e2b","MMMU-Pro 44.2 (publisher, general - NOT comparable to AndroidWorld); no GUI score","estimate: LiteRT-LM/QNN NPU; secondary claim ~52 tok/s GPU on Galaxy S26 Ultra (E2B), TTFT ~0.3s - not device-measured","low-moderate",true,-1,3.0,2);
        m("gemma4-e4b","MMMU-Pro 52.6 (publisher, general - NOT comparable to AndroidWorld); no GUI score","estimate: LiteRT-LM/QNN NPU; secondary claim ~22 tok/s GPU on Galaxy S26 Ultra (E4B), TTFT ~0.8s - not device-measured","moderate",true,-1,4.8,3);
        m("gemma4-12b","General VLM - no GUI score (publisher MMMU-class only)",SP8,"high - heavy",false,-1,8.2,6);
        m("gemini-nano","General on-device model - no GUI/AndroidWorld score; N/A","system-managed (AICore NPU); no download, no pinning","low (system)",true,-1,0,2);
        m("gemma3n-e2b","General VLM legacy - no GUI score","estimate: LiteRT-LM NPU class, slower than Gemma 4","low-moderate",false,-1,3.5,3);
        m("gemma3n-e4b","General VLM legacy - no GUI score","estimate: LiteRT-LM NPU class, slower than Gemma 4","moderate",false,-1,5.0,4);
        m("minicpmv46","General VLM/OCR - no GUI score",SP1,"low",true,-1,2.4,1);
        m("minicpmv45","General VLM/OCR - no GUI score",SP8,"high - heavy",false,-1,7.4,5);
        m("internvl35-4b","General VLM - no GUI score",SP4,"moderate",false,-1,4.5,3);
        m("glm46v-flash","General VLM - no GUI score",SP8,"high - heavy",false,-1,7.4,5);
        m("smolvlm2-22b","Tiny VLM - no GUI score; weak screen QA",SP2,"low",false,-1,2.8,2);
        m("moondream2","Tiny VLM - no GUI score",SP2,"low",false,-1,2.4,2);
        // Honest runnability in THIS app (llama.cpp/mtmd GGUF engine only):
        r("gemini-nano","not-runnable-here: system AICore model, foreground-only API, "
            + "cannot be imported/pinned; not a GUI agent");
        r("manina-4b","not-runnable-here: custom locator head, no llama.cpp/GGUF runtime");
        r("goclick-l","not-runnable-here: Florence-2, needs ONNX/ExecuTorch port");
        r("phonebuddy-4b","experimental: license unverified - do not use until LICENSE checked");
        r("gemma4-e2b","experimental: Google planner/voice; needs LiteRT-LM runtime "
            + "(not bundled) or verified Gemma GGUF arch - not runnable in this build yet");
        r("gemma4-e4b","experimental: Google planner/voice; needs LiteRT-LM runtime "
            + "(not bundled) or verified Gemma GGUF arch - not runnable in this build yet");
        r("gemma4-12b","experimental: heavy + LiteRT runtime not bundled");
        r("gemma3n-e2b","experimental: legacy, LiteRT runtime not bundled");
        r("gemma3n-e4b","experimental: legacy, LiteRT runtime not bundled");
        r("sico-2b","experimental: Sico prompt/action format adapter not pinned; JSON fallback only");
        r("sico-4b","experimental: Sico prompt/action format adapter not pinned; JSON fallback only");
        r("sico-9b","experimental: Sico adapter not pinned + heavy");
        r("minicpmv46","experimental: MiniCPM GGUF arch in llama.cpp unverified in this build");
        r("minicpmv45","experimental: unverified arch + heavy");
        r("internvl35-4b","experimental: community GGUF, arch support unproven");
        r("glm46v-flash","experimental: Glm4v support recent, unverified + heavy");
        r("smolvlm2-22b","experimental: tiny helper, not a GUI agent");
        r("moondream2","experimental: legacy helper, mmproj quirks");
    }
    private static void r(String id, String runnable) {
        Model mod = byId(id); if (mod != null) mod.runnable = runnable;
    }

    public static Model byId(String id) {
        for (Model m : MODELS) if (m.id.equals(id)) return m;
        return null;
    }
}
