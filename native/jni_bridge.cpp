// JNI bridge: llama.cpp + libmtmd, fully on-device. No network code.
// CPU backend first (arm64-v8a). GPU/Hexagon backends are a later,
// separately-audited step — see README. Model files are user-imported
// GGUF + mmproj from app-private storage; nothing is downloaded here.
#include <jni.h>
#include <cstring>
#include <string>
#include <vector>
#include <cstdio>

#include "llama.h"
#include "mtmd.h"
#include "mtmd-helper.h"

namespace {
std::string g_error;
// Last-run native diagnostics (audio/image token counts, first token,
// raw output length) surfaced in Test voice so an empty ASR result is
// diagnosable on-device instead of a mystery.
std::string g_diag;

struct Engine {
    llama_model * model = nullptr;
    llama_context * ctx = nullptr;
    mtmd_context * mtmd = nullptr;
    int n_threads = 4;
};

void set_error(const char * msg) { g_error = msg ? msg : "unknown error"; }

// Apply the model's own chat template when present; ChatML fallback.
std::string apply_template(Engine * e, const char * prompt_c) {
    std::string full;
    const char * tmpl = llama_model_chat_template(e->model, nullptr);
    if (tmpl) {
        llama_chat_message msgs[1] = {{"user", prompt_c}};
        std::vector<char> buf(strlen(prompt_c) + 4096);
        int32_t n = llama_chat_apply_template(tmpl, msgs, 1, true,
                                              buf.data(), (int32_t) buf.size());
        if (n > (int32_t) buf.size()) {
            buf.resize(n);
            n = llama_chat_apply_template(tmpl, msgs, 1, true,
                                          buf.data(), (int32_t) buf.size());
        }
        if (n > 0) full.assign(buf.data(), n);
    }
    if (full.empty()) {
        full = "<|im_start|>user\n";
        full += prompt_c;
        full += "<|im_end|>\n<|im_start|>assistant\n";
    }
    return full;
}

// Shared mtmd eval + greedy decode. Takes ownership of bitmap (may be null).
// Returns false with g_error set on failure.
bool run_mtmd(Engine * e, const std::string & full, mtmd_bitmap * bitmap,
              const char * grammar_c, int max_tokens, std::string & out,
              bool add_special = true) {
    llama_memory_clear(llama_get_memory(e->ctx), true);
    mtmd_input_chunks * chunks = mtmd_input_chunks_init();
    mtmd_input_text text{full.c_str(), full.size(), add_special, true};
    const mtmd_bitmap * bitmaps[1] = {bitmap};
    int32_t rc = mtmd_tokenize(e->mtmd, chunks, &text,
                               bitmap ? bitmaps : nullptr, bitmap ? 1 : 0);
    if (rc != 0) {
        set_error(rc == 1 ? "media marker/bitmap count mismatch"
                          : "mtmd_tokenize preprocessing error");
        mtmd_input_chunks_free(chunks);
        if (bitmap) mtmd_bitmap_free(bitmap);
        return false;
    }
    {
        size_t media_tokens = 0, text_tokens = 0;
        for (size_t i = 0; i < mtmd_input_chunks_size(chunks); i++) {
            const mtmd_input_chunk * ch =
                    mtmd_input_chunks_get(chunks, i);
            if (mtmd_input_chunk_get_type(ch)
                    == MTMD_INPUT_CHUNK_TYPE_TEXT)
                text_tokens += mtmd_input_chunk_get_n_tokens(ch);
            else
                media_tokens += mtmd_input_chunk_get_n_tokens(ch);
        }
        char buf[256];
        snprintf(buf, sizeof(buf),
                 "native: chunks=%zu media_tokens=%zu text_tokens=%zu",
                 mtmd_input_chunks_size(chunks), media_tokens,
                 text_tokens);
        g_diag = buf;
    }
    llama_pos n_past = 0;
    rc = mtmd_helper_eval_chunks(e->mtmd, e->ctx, chunks, 0, 0,
                                 1024, true, &n_past);
    mtmd_input_chunks_free(chunks);
    if (bitmap) mtmd_bitmap_free(bitmap);
    if (rc != 0) {
        set_error("mtmd_helper_eval_chunks failed (context overflow?)");
        return false;
    }
    llama_sampler * smpl = llama_sampler_chain_init(
            llama_sampler_chain_default_params());
    if (grammar_c && grammar_c[0]) {
        llama_sampler_chain_add(smpl, llama_sampler_init_grammar(
                llama_model_get_vocab(e->model), grammar_c, "root"));
    }
    llama_sampler_chain_add(smpl, llama_sampler_init_greedy());
    const llama_vocab * vocab = llama_model_get_vocab(e->model);
    out.clear();
    int gen_tokens = 0;
    for (int i = 0; i < max_tokens; i++) {
        llama_token tok = llama_sampler_sample(smpl, e->ctx, -1);
        if (i == 0) {
            char piece[128];
            int32_t pn = llama_token_to_piece(vocab, tok, piece,
                    sizeof(piece), 0, true);
            float * logits = llama_get_logits_ith(e->ctx, -1);
            char buf[320];
            snprintf(buf, sizeof(buf),
                     ", n_past=%d, first_tok=%d [%.*s] logit=%.2f eog=%d",
                     (int) n_past, (int) tok, pn > 0 ? pn : 0, piece,
                     logits ? logits[tok] : 0.0f,
                     (int) llama_vocab_is_eog(vocab, tok));
            g_diag += buf;
        }
        if (llama_vocab_is_eog(vocab, tok)) break;
        gen_tokens++;
        char piece[256];
        int32_t n = llama_token_to_piece(vocab, tok, piece, sizeof(piece), 0, true);
        if (n > 0) out.append(piece, n);
        llama_batch batch = llama_batch_get_one(&tok, 1);
        if (llama_decode(e->ctx, batch) != 0) {
            set_error("llama_decode failed during generation");
            llama_sampler_free(smpl);
            return false;
        }
    }
    llama_sampler_free(smpl);
    {
        char buf[160];
        snprintf(buf, sizeof(buf), ", gen_tokens=%d, raw_len=%zu",
                 gen_tokens, out.size());
        g_diag += buf;
    }
    return true;
}

Engine * load_engine(const char * mp, const char * pp, int n_ctx,
                     int n_threads, bool audio) {
    llama_backend_init();
    llama_model_params mparams = llama_model_default_params();
    mparams.n_gpu_layers = 0; // CPU first; auditable, no closed GPU blobs
    llama_model * model = llama_model_load_from_file(mp, mparams);
    if (!model) {
        set_error("llama_model_load_from_file failed (bad/unsupported GGUF?)");
        return nullptr;
    }
    llama_context_params cparams = llama_context_default_params();
    cparams.n_ctx = n_ctx > 0 ? (uint32_t) n_ctx : 4096;
    cparams.n_batch = 1024;
    cparams.n_ubatch = 512;
    cparams.n_threads = n_threads;
    cparams.n_threads_batch = n_threads;
    llama_context * ctx = llama_init_from_model(model, cparams);
    if (!ctx) {
        set_error("llama_init_from_model failed (out of memory?)");
        llama_model_free(model);
        return nullptr;
    }
    mtmd_context_params vparams = mtmd_context_params_default();
    vparams.use_gpu = false;
    vparams.n_threads = n_threads;
    vparams.print_timings = false;
    vparams.warmup = false;
    mtmd_context * mtmd = mtmd_init_from_file(pp, model, vparams);
    if (!mtmd) {
        set_error("mtmd_init_from_file failed (mmproj mismatch with model?)");
        llama_free(ctx); llama_model_free(model);
        return nullptr;
    }
    if (audio ? !mtmd_support_audio(mtmd) : !mtmd_support_vision(mtmd)) {
        set_error(audio ? "mmproj does not support audio input "
                          "(need an ASR/audio mmproj, e.g. Qwen3-ASR)"
                        : "mmproj does not support vision input");
        mtmd_free(mtmd); llama_free(ctx); llama_model_free(model);
        return nullptr;
    }
    Engine * e = new Engine();
    e->model = model; e->ctx = ctx; e->mtmd = mtmd; e->n_threads = n_threads;
    return e;
}
} // namespace

// Qwen3-ASR exact prompt (llama.cpp common_chat_get_asr_prompt +
// models/templates/Qwen3-ASR.jinja): conditioning context in the SYSTEM
// turn, user turn is AUDIO ONLY, generation prompt is the assistant
// header. Putting instruction text after the audio (previous behaviour)
// made the model echo "assistant" into the transcript.
std::string apply_asr_template(Engine * e, const char * context_c) {
    const char * tmpl = llama_model_chat_template(e->model, nullptr);
    bool is_asr = tmpl && std::string(tmpl).find("<asr_text>") != std::string::npos;
    if (!is_asr) {
        // Generic audio model: marker + context as a normal user turn.
        std::string p = "<__media__>";
        if (context_c && context_c[0]) { p += "\n"; p += context_c; }
        return apply_template(e, p.c_str());
    }
    std::string full;
    if (context_c && context_c[0]) {
        full += "<|im_start|>system\n";
        full += context_c;
        full += "<|im_end|>\n";
    }
    full += "<|im_start|>user\n<__media__><|im_end|>\n<|im_start|>assistant\n";
    return full;
}

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_abdul_localagent_LlamaEngine_nativeLoad(
        JNIEnv * env, jclass, jstring model_path, jstring mmproj_path,
        jint n_ctx, jint n_threads) {
    const char * mp = env->GetStringUTFChars(model_path, nullptr);
    const char * pp = env->GetStringUTFChars(mmproj_path, nullptr);
    Engine * e = load_engine(mp, pp, n_ctx, n_threads, false);
    env->ReleaseStringUTFChars(model_path, mp);
    env->ReleaseStringUTFChars(mmproj_path, pp);
    return (jlong) (intptr_t) e;
}

// Speech model load: same engine, but mmproj must support AUDIO input
// (e.g. Qwen3-ASR-0.6B GGUF + mmproj-Q8_0). Fully on-device.
JNIEXPORT jlong JNICALL
Java_com_abdul_localagent_LlamaEngine_nativeLoadAudio(
        JNIEnv * env, jclass, jstring model_path, jstring mmproj_path,
        jint n_ctx, jint n_threads) {
    const char * mp = env->GetStringUTFChars(model_path, nullptr);
    const char * pp = env->GetStringUTFChars(mmproj_path, nullptr);
    Engine * e = load_engine(mp, pp, n_ctx, n_threads, true);
    env->ReleaseStringUTFChars(model_path, mp);
    env->ReleaseStringUTFChars(mmproj_path, pp);
    return (jlong) (intptr_t) e;
}

JNIEXPORT jstring JNICALL
Java_com_abdul_localagent_LlamaEngine_nativeInfer(
        JNIEnv * env, jclass, jlong handle, jstring prompt,
        jbyteArray rgb, jint w, jint h, jstring grammar, jint max_tokens) {
    Engine * e = (Engine *) (intptr_t) handle;
    if (!e) { set_error("engine not loaded"); return nullptr; }
    const char * prompt_c = env->GetStringUTFChars(prompt, nullptr);
    const char * grammar_c = grammar ? env->GetStringUTFChars(grammar, nullptr) : "";
    std::string full = apply_template(e, prompt_c);
    mtmd_bitmap * bitmap = nullptr;
    std::vector<unsigned char> pixels;
    bool ok = true;
    if (rgb && w > 0 && h > 0) {
        jsize len = env->GetArrayLength(rgb);
        pixels.resize(len);
        env->GetByteArrayRegion(rgb, 0, len, (jbyte *) pixels.data());
        bitmap = mtmd_bitmap_init((uint32_t) w, (uint32_t) h, pixels.data());
        if (!bitmap) { set_error("mtmd_bitmap_init failed"); ok = false; }
    }
    std::string out;
    if (ok) ok = run_mtmd(e, full, bitmap, grammar_c, max_tokens, out);
    env->ReleaseStringUTFChars(prompt, prompt_c);
    if (grammar) env->ReleaseStringUTFChars(grammar, grammar_c);
    return ok ? env->NewStringUTF(out.c_str()) : nullptr;
}

// Transcribe 16kHz mono float PCM (range -1..1) with the audio model.
// Prompt is optional conditioning context (may be empty = auto language).
// Greedy decode, capped.
JNIEXPORT jstring JNICALL
Java_com_abdul_localagent_LlamaEngine_nativeTranscribe(
        JNIEnv * env, jclass, jlong handle, jstring prompt,
        jfloatArray pcm, jint max_tokens) {
    Engine * e = (Engine *) (intptr_t) handle;
    if (!e) { set_error("speech engine not loaded"); return nullptr; }
    if (!pcm) { set_error("no audio"); return nullptr; }
    const char * prompt_c = env->GetStringUTFChars(prompt, nullptr);
    std::string full = apply_asr_template(e, prompt_c);
    jsize len = env->GetArrayLength(pcm);
    std::vector<float> samples(len);
    env->GetFloatArrayRegion(pcm, 0, len, samples.data());
    mtmd_bitmap * bitmap = mtmd_bitmap_init_from_audio(
            (size_t) len, samples.data());
    std::string out;
    bool ok = bitmap != nullptr;
    if (!ok) set_error("mtmd_bitmap_init_from_audio failed");
    if (ok) ok = run_mtmd(e, full, bitmap, "", max_tokens, out,
                          /*add_special=*/false);
    env->ReleaseStringUTFChars(prompt, prompt_c);
    return ok ? env->NewStringUTF(out.c_str()) : nullptr;
}

JNIEXPORT void JNICALL
Java_com_abdul_localagent_LlamaEngine_nativeFree(JNIEnv *, jclass, jlong handle) {
    Engine * e = (Engine *) (intptr_t) handle;
    if (!e) return;
    if (e->mtmd) mtmd_free(e->mtmd);
    if (e->ctx) llama_free(e->ctx);
    if (e->model) llama_model_free(e->model);
    delete e;
}

JNIEXPORT jstring JNICALL
Java_com_abdul_localagent_LlamaEngine_nativeLastError(JNIEnv * env, jclass) {
    return env->NewStringUTF(g_error.c_str());
}

JNIEXPORT jstring JNICALL
Java_com_abdul_localagent_LlamaEngine_nativeLastDiag(JNIEnv * env, jclass) {
    return env->NewStringUTF(g_diag.c_str());
}

} // extern "C"
