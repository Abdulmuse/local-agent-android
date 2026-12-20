package com.abdul.localagent;

/** One-tap install specs for EVERY catalog model: either a pinned
 *  GGUF+mmproj download spec, or an explicit not-installable reason.
 *  URLs/sizes/SHA-256 are HuggingFace LFS metadata fetched at build
 *  time (2026-12-20) and pinned here; ModelDownloader fails closed
 *  on hash mismatch. Internet is used ONLY for user-tapped downloads
 *  from allow-listed HuggingFace hosts (see DownloadPolicy).
 *  Completeness is unit-tested: every ModelCatalog card must resolve
 *  to exactly one of spec() / notInstallableReason(). */
public final class InstallCatalog {
    private InstallCatalog() {}

    public static final class Spec {
        public final String repo, ggufFile, ggufUrl, ggufSha256,
                mmprojFile, mmprojUrl, mmprojSha256;
        public final long ggufBytes, mmprojBytes;
        Spec(String repo, String gf, String gs, long gb,
             String mf, String ms, long mb) {
            this.repo = repo;
            ggufFile = gf; ggufSha256 = gs; ggufBytes = gb;
            mmprojFile = mf; mmprojSha256 = ms; mmprojBytes = mb;
            ggufUrl = "https://huggingface.co/" + repo
                    + "/resolve/main/" + gf;
            mmprojUrl = "https://huggingface.co/" + repo
                    + "/resolve/main/" + mf;
        }
        public long totalBytes() { return ggufBytes + mmprojBytes; }
    }

    public static Spec spec(String modelId) {
        if (modelId == null) return null;
        switch (modelId) {
            case "holo31-4b":
                return new Spec("prithivMLmods/Holo-3.1-4B-GGUF",
                    "Holo-3.1-4B.Q4_0.gguf",
                    "fb0fa2d1b901f15e378a80df434cd118159e83f762a791ed5f5b7e0036a25950", 2901481056L,
                    "Holo-3.1-4B.mmproj-q8_0.gguf",
                    "5118fd0455a94250a52ef741d5c3c836a6187e0ca18f851caf4abd746769aeac", 366895424L);
            case "guiowl15-4b":
                return new Spec("mradermacher/GUI-Owl-1.5-4B-Instruct-GGUF",
                    "GUI-Owl-1.5-4B-Instruct.Q4_K_M.gguf",
                    "8e1793b69bb4064671ab6529b43f5b943850f73a9244ad139c16e93a44709232", 2497282208L,
                    "GUI-Owl-1.5-4B-Instruct.mmproj-Q8_0.gguf",
                    "b705d940e9b7f212235a16c9c4b8cc9dd9053a1ccf549b99fc069a0ae694b073", 453974336L);
            case "guiowl15-2b":
                return new Spec("mradermacher/GUI-Owl-1.5-2B-Instruct-GGUF",
                    "GUI-Owl-1.5-2B-Instruct.Q4_K_M.gguf",
                    "5fd2c77781a14a91128928b5bd313252aab076b44682396af4bb2c99667f5ef5", 1107410432L,
                    "GUI-Owl-1.5-2B-Instruct.mmproj-Q8_0.gguf",
                    "16748786911f630d0c14869ac28999f77715053a62b2a00d2327021bd6d2afb7", 445053216L);
            case "ui-voyager-4b":
                return new Spec("mradermacher/UI-Voyager-GGUF",
                    "UI-Voyager.Q4_K_M.gguf",
                    "020bf80ff88b13a0048268e735c86b8ecf685a0044bb4c203cf41c0fe79d752a", 2497282464L,
                    "UI-Voyager.mmproj-Q8_0.gguf",
                    "7b0fab1531da1862da39194d7a0620fcbff0dca3d951fe2c5817831b4868c7d6", 453974656L);
            case "gelab-zero-4b":
                return new Spec("bartowski/stepfun-ai_GELab-Zero-4B-preview-GGUF",
                    "stepfun-ai_GELab-Zero-4B-preview-Q4_K_M.gguf",
                    "ae0be20ad0b49c1d891063ce3714afd475681ba848a9bb4c1751d6651ba66f0c", 2497282528L,
                    "mmproj-stepfun-ai_GELab-Zero-4B-preview-f16.gguf",
                    "325eb407e2649bb2565f5000a74230b1bab5d387fa927c11e77189883c359300", 836180768L);
            case "qwen3-asr-06b":
                return new Spec("ggml-org/Qwen3-ASR-0.6B-GGUF",
                    "Qwen3-ASR-0.6B-Q8_0.gguf",
                    "05c9e10cecb37f6fc0cac0e786195dba82f12c15021f0b8a09473dbf3b6f090d", 804749536L,
                    "mmproj-Qwen3-ASR-0.6B-Q8_0.gguf",
                    "3b5e371a03e7d14bc1b5a66f38ff3c5eec3a99b3f96deb72b3814da9adafb16d", 214392544L);
            case "whisper-small-asr":
                // Encoder+decoder int8 ONNX (sherpa-onnx runtime is
                // bundled in the APK; tokens.txt in assets). Stored
                // in the gguf/mmproj slots by the generic installer.
                return new Spec("csukuangfj/sherpa-onnx-whisper-small",
                    "small-encoder.int8.onnx",
                    "4cbe7b22fa9026b843b60a68640c747de05bafb1a11b57edc0e66c232d9f33a9", 112442483L,
                    "small-decoder.int8.onnx",
                    "acad50b5c782696e91b55914cc5ab4f756f1532f76e22aa6fc615f39fb69a8ee", 262226114L);
            case "deixis-08b":
                return new Spec("eschatialabs/Deixis-0.8B-GGUF",
                    "Deixis-0.8B-Q4_K_M.gguf",
                    "bb1a5330b13f2731e3e4629ba6aa53fabe8d14d3cb6edc0911a19157d74b7254", 534702848L,
                    "mmproj-Deixis-0.8B-Q8_0.gguf",
                    "c087549b656520c17c9b2e09c04db73d21b37a55ea277dadc3c8fb33c97341e7", 115924320L);
            case "deixis-4b":
                return new Spec("eschatialabs/Deixis-4B-GGUF",
                    "Deixis-4B-Q4_K_M.gguf",
                    "71e0277105cc83bdd83621f646b9e41cd12e158161f654d975e4f5116f163307", 2741242976L,
                    "mmproj-Deixis-4B-Q8_0.gguf",
                    "36278f2c438159c860f7f6b971e7cf3f69508bc40e5447b30702cbf59eef1c3c", 366895424L);
            case "guiowl15-8b-think":
                return new Spec("mradermacher/GUI-Owl-1.5-8B-Think-GGUF",
                    "GUI-Owl-1.5-8B-Think.Q4_K_M.gguf",
                    "8703df54863af8d68018e1dd7cb9f7a0e7db9bf8f5378b4be5d1ca88db512a50", 5027785408L,
                    "GUI-Owl-1.5-8B-Think.mmproj-Q8_0.gguf",
                    "533160bfa1758ea251c6c1dd5f10e6ae790092c61b235cca6fe854aafcd9cbdc", 752289888L);
            case "uivenus15-8b":
                return new Spec("mradermacher/UI-Venus-1.5-8B-GGUF",
                    "UI-Venus-1.5-8B.Q4_K_M.gguf",
                    "77e55f01b00f13a32c630fc02d39d15b27842dfd0fa6bfa99983787677b741c6", 5027785472L,
                    "UI-Venus-1.5-8B.mmproj-Q8_0.gguf",
                    "094afe9d1056eda8686e89a6449247f793ae6e0d2d06e259fe1385aceccdea17", 752289984L);
            case "maiui-8b":
                return new Spec("mradermacher/MAI-UI-8B-GGUF",
                    "MAI-UI-8B.Q4_K_M.gguf",
                    "508f91f843f611ff94700ceb3ebc0a1e7a53daa65c70e94705015d756ddca11d", 5027785216L,
                    "MAI-UI-8B.mmproj-Q8_0.gguf",
                    "2018d80ffc7b6bc5502766e95e373205ac731254ca9f320162645c2537be3f4b", 752289760L);
            case "maiui-2b":
                return new Spec("mradermacher/MAI-UI-2B-GGUF",
                    "MAI-UI-2B.Q4_K_M.gguf",
                    "b94cb3016fba2a47ea8de73e2dd647e47547d9367bf40c45118350ad50554784", 1107410400L,
                    "MAI-UI-2B.mmproj-Q8_0.gguf",
                    "abeaacca571eeaf59ff193d3485025d0e532cd9c04501ef6779a685182fe561e", 445053216L);
            case "qwen35-4b":
                return new Spec("ggml-org/Qwen3.5-4B-GGUF",
                    "Qwen3.5-4B-Q4_K_M.gguf",
                    "217002fa8008ef4fc6d548353a3aebef055a96e6ff8e0e2c0953ef8254a89c14", 3032091584L,
                    "mmproj-Qwen3.5-4B-Q8_0.gguf",
                    "5a5ba634d46f9888599963bfc52194eadf099e1efdbee46d71957d911cf62654", 366894560L);
            case "qwen35-9b":
                return new Spec("unsloth/Qwen3.5-9B-GGUF",
                    "Qwen3.5-9B-Q4_K_M.gguf",
                    "03b74727a860a56338e042c4420bb3f04b2fec5734175f4cb9fa853daf52b7e8", 5680522464L,
                    "mmproj-F16.gguf",
                    "f70dc3509053962b0d0d3ee8a7eacebf5d60aa560cad78254ae8698516ae029f", 918166080L);
            case "qwen3vl-2b":
                return new Spec("Qwen/Qwen3-VL-2B-Instruct-GGUF",
                    "Qwen3VL-2B-Instruct-Q4_K_M.gguf",
                    "089d75c52f4b7ffc56ba998ffc50aae89fcafc755f9e7208aacca281dca6c2ae", 1107409952L,
                    "mmproj-Qwen3VL-2B-Instruct-Q8_0.gguf",
                    "f9a68fabba69c3b81e153367b2c7521030b0fa8bb0de400c9599c8e6725f9c82", 445053216L);
            case "qwen3vl-4b":
                return new Spec("Qwen/Qwen3-VL-4B-Instruct-GGUF",
                    "Qwen3VL-4B-Instruct-Q4_K_M.gguf",
                    "66358cb18bb6b3b1b6675aa412c7a88ef01d228f481184d13668e5201c730a0a", 2497281664L,
                    "mmproj-Qwen3VL-4B-Instruct-Q8_0.gguf",
                    "30ba2c7dd3127a4561b6cba9d13d0f711c91bdb38742e2f56d73c8cb596bd06d", 453974304L);
            case "qwen3vl-8b":
                return new Spec("Qwen/Qwen3-VL-8B-Instruct-GGUF",
                    "Qwen3VL-8B-Instruct-Q4_K_M.gguf",
                    "67d1659bfe71b89d50b45a4ad1a9e5b997e5bb16ce5da66a6a6167abd569e9e2", 5027784800L,
                    "mmproj-Qwen3VL-8B-Instruct-Q8_0.gguf",
                    "c6ba85508d82f42590e6eb77d5340369ab6fecf107a7561d809523d8aa5f3bfd", 752289728L);
            case "uitars15-7b":
                return new Spec("mradermacher/UI-TARS-1.5-7B-GGUF",
                    "UI-TARS-1.5-7B.Q4_K_M.gguf",
                    "3233f143243135ef458a3e18894c4d6883d384abcef23367a538a3a78003009b", 4683073856L,
                    "UI-TARS-1.5-7B.mmproj-Q8_0.gguf",
                    "31492401b0da4d2fc68e353c66bdcf3837818c68abb5265207ec1923abf738d3", 856130240L);
            default:
                return null;
        }
    }

    /** Why a card has no Install button, or null if it is installable.
     *  Shown verbatim on the card — never a fake button. */
    public static String notInstallableReason(String modelId) {
        if (modelId == null) return "Unknown model.";
        if (spec(modelId) != null) return null;
        switch (modelId) {
            case "phonebuddy-4b":
                return "Not installable here: weight license is unverified "
                    + "(not stated on the model card). Manual import stays "
                    + "available if you verify the license yourself.";
            case "manina-4b":
                return "Not installable here: custom locator head, no "
                    + "llama.cpp/GGUF runtime in this app.";
            case "goclick-l":
                return "Not installable here: Florence-2 model, needs an "
                    + "ONNX/ExecuTorch port this app does not bundle.";
            case "gemini-nano":
                return "Not installable here: system AICore model with a "
                    + "foreground-only API; it cannot be downloaded, "
                    + "imported or hash-pinned, and is not a GUI agent.";
            case "gemma4-e2b":
            case "gemma4-e4b":
            case "gemma4-12b":
                return "Not installable here: needs Google's LiteRT-LM "
                    + "runtime, which this app does not bundle; no "
                    + "verified llama.cpp GGUF path in this build.";
            case "gemma3n-e2b":
            case "gemma3n-e4b":
                return "Not installable here: legacy Gemma 3n needs the "
                    + "LiteRT runtime (not bundled); superseded by Gemma 4.";
            case "sico-2b":
            case "sico-4b":
            case "sico-9b":
                return "Not installable here: Sico prompt/action format "
                    + "adapter is not pinned in this build, so it would "
                    + "not run reliably. Manual import remains available.";
            case "minicpmv46":
            case "minicpmv45":
                return "Not installable here: MiniCPM GGUF architecture "
                    + "support in this llama.cpp build is unverified.";
            case "internvl35-4b":
                return "Not installable here: community GGUF only, "
                    + "llama.cpp architecture support unproven.";
            case "glm46v-flash":
                return "Not installable here: GLM-4.6V llama.cpp support "
                    + "is recent and unverified in this build.";
            case "smolvlm2-22b":
                return "Not installable here: tiny helper, too weak for "
                    + "reliable screen control; not a GUI agent.";
            case "moondream2":
                return "Not installable here: legacy helper with known "
                    + "llama.cpp mmproj quirks; not a GUI agent.";
            default:
                return "Not installable here: no verified GGUF+mmproj "
                    + "download spec for this model in this build.";
        }
    }

    /** Speech/grounding helpers install but never become the GUI model. */
    public static boolean isHelper(String modelId) {
        return "qwen3-asr-06b".equals(modelId)
                || "whisper-small-asr".equals(modelId)
                || "deixis-08b".equals(modelId)
                || "deixis-4b".equals(modelId);
    }
}
