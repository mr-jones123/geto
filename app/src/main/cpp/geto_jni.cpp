#include <jni.h>
#include <android/log.h>
#include <atomic>
#include <cstdint>
#include <cstdlib>
#include <chrono>
#include <cstring>
#include <mutex>
#include <string>
#include <vector>

#include "llama.h"
#include "ggml.h"
#include "ggml-backend.h"
#include "chat.h"
#include "common.h"
#include "sampling.h"
#include "speculative.h"

#define LOG_TAG "geto"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

struct Session {
    llama_model * model = nullptr;
    llama_context * ctx = nullptr;
    const llama_vocab * vocab = nullptr;
    llama_sampler * sampler = nullptr;
    // The model's own chat template, and the parser for its native tool call format that
    // common_chat_templates_apply builds for the prompt it was last given.
    common_chat_templates_ptr chat_templates;
    common_chat_params chat_params;
    bool has_chat_params = false;
    // The tokens whose KV entries are in the cache, in order. The next prompt is compared
    // against this so a follow-up turn only prefills what changed.
    std::vector<llama_token> cached;
    int n_batch = 512;
    // Speculative decoding: a DFlash2 draft model and its driver, when one is attached.
    common_speculative_init_result_ptr spec_init;
    common_speculative_ptr spec;
    common_sampler * spec_sampler = nullptr;
    int32_t spec_n_max = 3;
    long long spec_drafted = 0;
    long long spec_accepted = 0;
    long long spec_steps = 0;
    // The tokens of the last generation, piece and id, so the PEG parser matches
    // special tokens by id (llama.cpp v1.2.0 matches p.token(...) against token ids, and
    // Nanbeige's tokenizer does not round-trip back from text alone).
    common_chat_input last_reply;
    std::atomic<bool> cancel{false};
    std::mutex mu;
};

std::string fromJava(JNIEnv * env, jstring s) {
    if (s == nullptr) return "";
    const jchar * chars = env->GetStringChars(s, nullptr);
    jsize n = env->GetStringLength(s);
    std::string out;
    out.reserve(static_cast<size_t>(n));
    for (jsize i = 0; i < n; i++) {
        uint32_t cp = static_cast<uint32_t>(chars[i]);
        if (cp >= 0xD800 && cp <= 0xDBFF && i + 1 < n) {
            uint32_t lo = static_cast<uint32_t>(chars[i + 1]);
            if (lo >= 0xDC00 && lo <= 0xDFFF) {
                cp = 0x10000 + ((cp - 0xD800) << 10) + (lo - 0xDC00);
                i++;
            }
        }
        if (cp < 0x80) {
            out.push_back(static_cast<char>(cp));
        } else if (cp < 0x800) {
            out.push_back(static_cast<char>(0xC0 | (cp >> 6)));
            out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
        } else if (cp < 0x10000) {
            out.push_back(static_cast<char>(0xE0 | (cp >> 12)));
            out.push_back(static_cast<char>(0x80 | ((cp >> 6) & 0x3F)));
            out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
        } else {
            out.push_back(static_cast<char>(0xF0 | (cp >> 18)));
            out.push_back(static_cast<char>(0x80 | ((cp >> 12) & 0x3F)));
            out.push_back(static_cast<char>(0x80 | ((cp >> 6) & 0x3F)));
            out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
        }
    }
    env->ReleaseStringChars(s, chars);
    return out;
}

jstring toJava(JNIEnv * env, const std::string & s) {
    std::vector<jchar> out;
    out.reserve(s.size());
    size_t i = 0;
    while (i < s.size()) {
        unsigned char c = static_cast<unsigned char>(s[i]);
        uint32_t cp = 0;
        size_t extra = 0;
        if (c < 0x80) { cp = c; extra = 0; }
        else if ((c & 0xE0) == 0xC0) { cp = c & 0x1F; extra = 1; }
        else if ((c & 0xF0) == 0xE0) { cp = c & 0x0F; extra = 2; }
        else if ((c & 0xF8) == 0xF0) { cp = c & 0x07; extra = 3; }
        else { i++; continue; }
        bool ok = i + extra < s.size();
        for (size_t k = 1; ok && k <= extra; k++) {
            unsigned char cc = static_cast<unsigned char>(s[i + k]);
            if ((cc & 0xC0) != 0x80) ok = false;
            else cp = (cp << 6) | (cc & 0x3F);
        }
        if (!ok) { i++; continue; }
        if (cp >= 0x10000) {
            cp -= 0x10000;
            out.push_back(static_cast<jchar>(0xD800 + (cp >> 10)));
            out.push_back(static_cast<jchar>(0xDC00 + (cp & 0x3FF)));
        } else {
            out.push_back(static_cast<jchar>(cp));
        }
        i += extra + 1;
    }
    return env->NewString(out.data(), static_cast<jsize>(out.size()));
}

} // namespace

namespace {

void log_to_android(enum ggml_log_level level, const char * text, void * /*user*/) {
    int priority = ANDROID_LOG_INFO;
    if (level == GGML_LOG_LEVEL_ERROR) priority = ANDROID_LOG_ERROR;
    else if (level == GGML_LOG_LEVEL_WARN) priority = ANDROID_LOG_WARN;
    __android_log_print(priority, "ggml", "%s", text);
}

} // namespace

extern "C" JNIEXPORT void JNICALL
Java_io_github_mrjones123_geto_llm_NativeLlama_nativeInit(
        JNIEnv * env, jobject /*thiz*/, jstring libDir) {
    static std::once_flag once;
    std::call_once(once, [&]() {
        ggml_log_set(log_to_android, nullptr);
        llama_backend_init();
        std::string dir = fromJava(env, libDir);
        if (!dir.empty()) {
            // The DSP loads the Hexagon skeleton by name and searches ADSP_LIBRARY_PATH,
            // which an app does not have set: the app's native lib dir holds the skels.
            std::string adsp = dir +
                ";/vendor/dsp/cdsp;/vendor/lib/rfsa/adsp;/system/lib/rfsa/adsp;/dsp";
            setenv("ADSP_LIBRARY_PATH", adsp.c_str(), 1);
            ggml_backend_load_all_from_path(dir.c_str());
        }
        LOGI("backends loaded: %zu, devices: %zu", ggml_backend_reg_count(), ggml_backend_dev_count());
    });
}

extern "C" JNIEXPORT jstring JNICALL
Java_io_github_mrjones123_geto_llm_NativeLlama_nativeDevices(
        JNIEnv * env, jobject /*thiz*/) {
    static std::once_flag once;
    std::call_once(once, []() { llama_backend_init(); });
    std::string out;
    const size_t count = ggml_backend_dev_count();
    for (size_t i = 0; i < count; i++) {
        ggml_backend_dev_t dev = ggml_backend_dev_get(i);
        if (dev == nullptr) continue;
        const char * name = ggml_backend_dev_name(dev);
        if (name == nullptr) continue;
        const char * kind = "cpu";
        switch (ggml_backend_dev_type(dev)) {
            case GGML_BACKEND_DEVICE_TYPE_GPU: kind = "gpu"; break;
            case GGML_BACKEND_DEVICE_TYPE_IGPU: kind = "gpu"; break;
            case GGML_BACKEND_DEVICE_TYPE_ACCEL: kind = "accel"; break;
            default: break;
        }
        if (!out.empty()) out += ",";
        out += name;
        out += ":";
        out += kind;
    }
    return toJava(env, out);
}

extern "C" JNIEXPORT jlong JNICALL
Java_io_github_mrjones123_geto_llm_NativeLlama_nativeLoad(
        JNIEnv * env, jobject /*thiz*/, jstring path, jint nCtx, jint nThreads,
        jint gpuLayers, jstring device, jstring draftPath) {
    static std::once_flag once;
    std::call_once(once, []() { llama_backend_init(); });
    std::string file = fromJava(env, path);
    std::string draftFile = draftPath != nullptr ? fromJava(env, draftPath) : "";
    llama_model_params mp = llama_model_default_params();
    mp.n_gpu_layers = gpuLayers;
    // Three target placements. Null or "CPU": everything on the CPU. "Hybrid": nothing pinned,
    // so llama.cpp's scheduler assigns each tensor to the offload backend (ggml-hexagon) or the
    // CPU. Any other name (HTP0 and the like) pins the offload to that ggml device. Note
    // ggml_backend_dev_by_name("Hybrid") returns null, so a name no backend registered also
    // leaves mp.devices null, the same no pin state as hybrid.
    ggml_backend_dev_t chosen[2] = {nullptr, nullptr};
    ggml_backend_dev_t pin = nullptr;
    std::string pinName;
    bool hybrid = false;
    bool offloadRequested = false;
    if (device != nullptr) {
        std::string dev = fromJava(env, device);
        if (dev == "Hybrid") {
            hybrid = true;
            offloadRequested = true;
        } else if (!dev.empty() && dev != "CPU") {
            offloadRequested = true;
            ggml_backend_dev_t found = ggml_backend_dev_by_name(dev.c_str());
            if (found != nullptr) {
                pin = found;
                pinName = dev;
                chosen[0] = found;
                mp.devices = chosen;
            }
        }
    }
    llama_model * model = llama_model_load_from_file(file.c_str(), mp);
    if (model == nullptr) {
        LOGE("could not load the model from %s", file.c_str());
        return 0;
    }
    llama_context_params cp = llama_context_default_params();
    cp.n_ctx = static_cast<uint32_t>(nCtx);
    cp.n_batch = 512;
    cp.n_ubatch = 512;
    cp.n_seq_max = 1;
    cp.n_threads = nThreads;
    cp.n_threads_batch = nThreads;
    if (!draftFile.empty()) {
        // Recurrent-state snapshots so a rejected draft suffix can be rolled back.
        cp.n_rs_seq = 3;
    }
    llama_context * ctx = llama_init_from_model(model, cp);
    if (ctx == nullptr) {
        LOGE("could not create a context");
        llama_model_free(model);
        return 0;
    }
    auto * s = new Session();
    s->model = model;
    s->ctx = ctx;
    s->vocab = llama_model_get_vocab(model);
    s->sampler = llama_sampler_chain_init(llama_sampler_chain_default_params());
    llama_sampler_chain_add(s->sampler, llama_sampler_init_top_k(64));
    llama_sampler_chain_add(s->sampler, llama_sampler_init_top_p(0.95f, 1));
    llama_sampler_chain_add(s->sampler, llama_sampler_init_temp(0.2f));
    llama_sampler_chain_add(s->sampler, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));

    if (!draftFile.empty()) {
        try {
            common_params cparams;
            cparams.n_ctx = nCtx;
            cparams.n_batch = 512;
            cparams.n_ubatch = 512;
            cparams.n_parallel = 1;
            cparams.n_outputs_max = 1;
            cparams.n_outputs_max_per_seq = 1;
            // The draft follows the target. common_speculative_init_result builds the draft's
            // llama_model_params from the top level common_params (common_model_params_to_llama),
            // so cparams.n_gpu_layers and cparams.devices are what place the draft; an empty
            // devices vector leaves the draft's mparams.devices null, which is hybrid placement.
            std::string draftDevice = "cpu";
            if (gpuLayers > 0 && offloadRequested) {
                cparams.n_gpu_layers = gpuLayers;
                if (pin != nullptr && !hybrid) {
                    // the draft is pinned to the resolved target device
                    cparams.devices = { pin, nullptr };
                    draftDevice = pinName;
                } else {
                    draftDevice = "hybrid";
                }
            } else {
                cparams.n_gpu_layers = 0;
                if (ggml_backend_dev_t cpu = ggml_backend_dev_by_type(GGML_BACKEND_DEVICE_TYPE_CPU)) {
                    // common's device lists are null-terminated, a single device is two entries
                    cparams.devices = { cpu, nullptr };
                }
            }
            LOGI("draft device: %s", draftDevice.c_str());
            cparams.cpuparams.n_threads = nThreads;
            cparams.cpuparams_batch.n_threads = nThreads;
            cparams.speculative.types = { COMMON_SPECULATIVE_TYPE_DRAFT_DFLASH2 };
            cparams.speculative.draft.mparams.path = draftFile;
            cparams.speculative.draft.n_max = 3;
            cparams.speculative.draft.n_min = 0;
            cparams.speculative.draft.probabilistic = true;
            cparams.speculative.draft.n_gpu_layers = cparams.n_gpu_layers;
            s->spec_init = common_speculative_init_from_params(cparams, model, ctx);
            llama_model * dmodel = s->spec_init ? s->spec_init->model() : nullptr;
            llama_context * dctx = s->spec_init ? s->spec_init->context() : nullptr;
            if (dmodel != nullptr && dctx != nullptr && common_speculative_are_compatible(model, dmodel)) {
                cparams.speculative.draft.ctx_tgt = ctx;
                cparams.speculative.draft.ctx_dft = dctx;
                s->spec = common_speculative_ptr(common_speculative_init(cparams.speculative, 1));
                common_params_sampling sp;
                sp.seed = LLAMA_DEFAULT_SEED;
                sp.temp = 1.0f;
                sp.top_k = 20;
                sp.top_p = 0.95f;
                sp.min_p = 0.0f;
                sp.penalty_repeat = 1.0f;
                sp.samplers = {
                    COMMON_SAMPLER_TYPE_TOP_K,
                    COMMON_SAMPLER_TYPE_TOP_P,
                    COMMON_SAMPLER_TYPE_TEMPERATURE,
                };
                s->spec_sampler = common_sampler_init(model, sp);
                if (s->spec_sampler == nullptr) s->spec.reset();
                LOGI("speculative draft attached: %s", draftFile.c_str());
            } else {
                LOGE("draft model refused: not loadable or incompatible");
                s->spec_init.reset();
            }
        } catch (const std::exception & e) {
            LOGE("speculative init failed: %s", e.what());
            s->spec.reset();
            s->spec_init.reset();
        }
    }
    return reinterpret_cast<jlong>(s);
}

extern "C" JNIEXPORT void JNICALL
Java_io_github_mrjones123_geto_llm_NativeLlama_nativeFree(
        JNIEnv * /*env*/, jobject /*thiz*/, jlong handle) {
    auto * s = reinterpret_cast<Session *>(handle);
    if (s == nullptr) return;
    if (s->spec_sampler != nullptr) common_sampler_free(s->spec_sampler);
    s->spec.reset();
    s->spec_init.reset();
    if (s->sampler != nullptr) llama_sampler_free(s->sampler);
    if (s->ctx != nullptr) llama_free(s->ctx);
    if (s->model != nullptr) llama_model_free(s->model);
    delete s;
}

extern "C" JNIEXPORT void JNICALL
Java_io_github_mrjones123_geto_llm_NativeLlama_nativeCancel(
        JNIEnv * /*env*/, jobject /*thiz*/, jlong handle) {
    auto * s = reinterpret_cast<Session *>(handle);
    if (s != nullptr) s->cancel.store(true);
}

extern "C" JNIEXPORT jstring JNICALL
Java_io_github_mrjones123_geto_llm_NativeLlama_nativeChatPrompt(
        JNIEnv * env, jobject /*thiz*/, jlong handle, jstring messagesJson,
        jstring toolsJson, jboolean enableThinking) {
    auto * s = reinterpret_cast<Session *>(handle);
    if (s == nullptr || s->model == nullptr) return toJava(env, "");
    std::lock_guard<std::mutex> lock(s->mu);
    s->has_chat_params = false;
    try {
        common_json jmessages = common_json::parse(fromJava(env, messagesJson));
        common_json jtools = common_json::parse(fromJava(env, toolsJson));
        common_chat_templates_inputs inputs;
        inputs.messages = common_chat_msgs_parse_oaicompat(jmessages);
        inputs.tools = common_chat_tools_parse_oaicompat(jtools);
        inputs.add_generation_prompt = true;
        inputs.use_jinja = true;
        inputs.enable_thinking = enableThinking == JNI_TRUE;
        inputs.reasoning_format = COMMON_REASONING_FORMAT_AUTO;
        inputs.parallel_tool_calls = false;
        inputs.tool_choice = COMMON_CHAT_TOOL_CHOICE_AUTO;
        if (!s->chat_templates) {
            s->chat_templates = common_chat_templates_init(s->model, "");
        }
        s->chat_params = common_chat_templates_apply(s->chat_templates.get(), inputs);
        s->has_chat_params = true;
        return toJava(env, s->chat_params.prompt.str());
    } catch (const std::exception & e) {
        LOGE("chat prompt failed: %s", e.what());
        return toJava(env, "");
    }
}

extern "C" JNIEXPORT jstring JNICALL
Java_io_github_mrjones123_geto_llm_NativeLlama_nativeChatParse(
        JNIEnv * env, jobject /*thiz*/, jlong handle, jstring reply) {
    auto * s = reinterpret_cast<Session *>(handle);
    if (s == nullptr || !s->has_chat_params) return toJava(env, "{}");
    std::lock_guard<std::mutex> lock(s->mu);
    try {
        std::string text = fromJava(env, reply);
        // Some templates prefill the assistant header (e.g. "<think>"), and the model then
        // writes that header again; the parser expects the text after it.
        const std::string & gen = s->chat_params.generation_prompt;
        if (!gen.empty() && text.compare(0, gen.size(), gen) == 0) {
            text = text.substr(gen.size());
        }
        common_chat_input input = s->last_reply.text == text ? s->last_reply : common_chat_input(text);
        common_chat_parser_params parser_params(s->chat_params);
        parser_params.parser = s->chat_params.parser;
        parser_params.generation_prompt = common_chat_input_tokenize(s->vocab, s->chat_params.generation_prompt);
        common_chat_msg msg = common_chat_parse(input, false, parser_params);
        common_json out = common_json::object();
        out["content"] = msg.content;
        out["reasoning"] = msg.reasoning_content;
        common_json calls = common_json::array();
        for (const auto & tc : msg.tool_calls) {
            common_json call = common_json::object();
            call["name"] = tc.name;
            call["arguments"] = tc.arguments;
            call["id"] = tc.id;
            calls.push_back(call);
        }
        out["tool_calls"] = calls;
        return toJava(env, out.dump());
    } catch (const std::exception & e) {
        LOGE("chat parse failed: %s", e.what());
        return toJava(env, "{}");
    }
}

/**
 * Speculative generation with the attached DFlash2 draft: the draft proposes up to 7 tokens
 * per step, the target verifies them in one forward pass and the accepted prefix is kept.
 *
 * The prompt is always prefilled from scratch (no KV prefix reuse): the draft reads target
 * layer features produced on every prompt position, so a cached prefix would leave the
 * draft blind to it.
 */
static jstring generate_speculative(
        JNIEnv * env, Session * s, const std::vector<llama_token> & tokens,
        int budget, jobject sink) {
    jclass sinkClass = env->GetObjectClass(sink);
    jmethodID onToken = env->GetMethodID(sinkClass, "onToken", "(Ljava/lang/String;)V");
    std::string out;
    std::vector<char> piece(256);
    auto emit = [&](llama_token id) -> bool {
        if (llama_vocab_is_eog(s->vocab, id)) return false;
        int np = llama_token_to_piece(s->vocab, id, piece.data(), static_cast<int32_t>(piece.size()), 0, true);
        if (np < 0) {
            piece.resize(static_cast<size_t>(-np));
            np = llama_token_to_piece(s->vocab, id, piece.data(), static_cast<int32_t>(piece.size()), 0, true);
        }
        if (np > 0) {
            std::string tok(piece.data(), static_cast<size_t>(np));
            out += tok;
            s->last_reply.append(tok, id);
            jstring jtok = toJava(env, tok);
            env->CallVoidMethod(sink, onToken, jtok);
            env->DeleteLocalRef(jtok);
            if (env->ExceptionCheck()) {
                env->ExceptionClear();
                return false;
            }
        }
        return true;
    };

    llama_memory_t mem = llama_get_memory(s->ctx);
    llama_context * ctxDft = s->spec_init->context();
    llama_memory_clear(mem, true);
    if (ctxDft != nullptr) llama_memory_clear(llama_get_memory(ctxDft), true);
    s->cached.clear();

    const size_t total = tokens.size();
    for (size_t i = 0; i < total; ) {
        size_t chunk = static_cast<size_t>(s->n_batch);
        if (chunk > total - i) chunk = total - i;
        common_batch cb(s->ctx);
        for (size_t k = 0; k < chunk; k++) {
            cb.add(tokens[i + k], static_cast<llama_pos>(i + k), 0, i + k + 1 == total);
        }
        int rc = llama_process(s->ctx, LLAMA_PROCESS_TYPE_DECODE, cb.get());
        if (rc != 0) {
            llama_memory_clear(mem, true);
            return toJava(env, "Error: the prompt could not be processed (code " + std::to_string(rc) + ").");
        }
        if (!common_speculative_process(s->spec.get(), cb)) {
            LOGE("speculative process failed during prefill");
        }
        i += chunk;
    }

    common_sampler_reset(s->spec_sampler);
    common_speculative_begin(s->spec.get(), 0, tokens);
    s->spec_drafted = 0;
    s->spec_accepted = 0;
    s->spec_steps = 0;

    llama_token sampled = common_sampler_sample(s->spec_sampler, s->ctx, -1);
    common_sampler_accept(s->spec_sampler, sampled, true);
    int emitted = 0;
    bool stop = !emit(sampled);
    if (!stop) emitted = 1;

    llama_pos n_past = static_cast<llama_pos>(total);
    long long t_draft = 0, t_verify = 0, t_process = 0, t_accept = 0;
    auto now_us = []() { return std::chrono::duration_cast<std::chrono::microseconds>(std::chrono::steady_clock::now().time_since_epoch()).count(); };
    llama_tokens draft;
    std::vector<std::vector<llama_token_data>> draft_q;

    auto plain_step = [&]() -> bool {
        common_batch cb(s->ctx);
        cb.add(sampled, n_past, 0, true);
        int rc = llama_process(s->ctx, LLAMA_PROCESS_TYPE_DECODE, cb.get());
        if (rc != 0) return false;
        common_speculative_process(s->spec.get(), cb);
        n_past += 1;
        sampled = common_sampler_sample(s->spec_sampler, s->ctx, -1);
        common_sampler_accept(s->spec_sampler, sampled, true);
        return emit(sampled);
    };

    while (!stop && emitted < budget) {
        if (s->cancel.load()) break;
        int remaining = budget - emitted;
        int n_max = s->spec_n_max;
        if (n_max > remaining - 1) n_max = remaining - 1;
        if (n_max < 1) {
            if (!plain_step()) break;
            emitted += 1;
            continue;
        }
        draft.clear();
        draft_q.clear();
        common_speculative_draft_params & dp = common_speculative_get_draft_params(s->spec.get(), 0);
        dp = common_speculative_draft_params();
        dp.drafting = true;
        dp.n_max = n_max;
        dp.pos0 = n_past;
        dp.id_last = sampled;
        dp.prompt = &tokens;
        dp.result = &draft;
        dp.result_q = &draft_q;
        dp.temp = 1.0f;
        dp.seed = LLAMA_DEFAULT_SEED;
        // The draft block is decoded into the draft context only to be read back; its KV
        // entries must not stay, or the target features injected for the same positions
        // collide with them.
        long long a0 = now_us();
        if (ctxDft != nullptr) llama_memory_seq_rm(llama_get_memory(ctxDft), 0, n_past, -1);
        common_speculative_draft(s->spec.get());
        if (ctxDft != nullptr) llama_memory_seq_rm(llama_get_memory(ctxDft), 0, n_past, -1);
        t_draft += now_us() - a0;
        if (draft.empty()) {
            if (!plain_step()) break;
            emitted += 1;
            continue;
        }
        common_batch cb(s->ctx);
        cb.add(sampled, n_past, 0, true);
        for (size_t j = 0; j < draft.size(); j++) {
            cb.add(draft[j], n_past + 1 + static_cast<llama_pos>(j), 0, true);
        }
        long long a1 = now_us();
        int rc = llama_process(s->ctx, LLAMA_PROCESS_TYPE_DECODE, cb.get());
        if (rc != 0) break;
        long long a2 = now_us();
        common_speculative_process(s->spec.get(), cb);
        long long a3 = now_us();
        t_verify += a2 - a1;
        t_process += a3 - a2;
        std::vector<int> idxs(cb.size());
        for (size_t j = 0; j < idxs.size(); j++) idxs[j] = static_cast<int>(j);
        std::vector<llama_token> accepted;
        if (!draft_q.empty() && draft_q.size() == draft.size()) {
            accepted = common_sampler_sample_and_accept_n_rejection(s->spec_sampler, s->ctx, idxs, draft, draft_q);
        } else {
            accepted = common_sampler_sample_and_accept_n(s->spec_sampler, s->ctx, idxs, draft);
        }
        if (accepted.empty()) accepted.push_back(sampled);
        t_accept += now_us() - a3;
        s->spec_steps += 1;
        s->spec_drafted += static_cast<long long>(draft.size());
        s->spec_accepted += static_cast<long long>(accepted.size()) - 1;
        common_speculative_accept(s->spec.get(), 0, static_cast<uint16_t>(accepted.size() - 1));

        bool hit_eog = false;
        for (size_t j = 0; j < accepted.size(); j++) {
            if (emitted >= budget) {
                hit_eog = true;
                break;
            }
            if (!emit(accepted[j])) {
                hit_eog = true;
                break;
            }
            emitted += 1;
        }
        llama_pos keep = n_past + static_cast<llama_pos>(accepted.size());
        llama_memory_seq_rm(mem, 0, keep, -1);
        n_past = keep;
        sampled = accepted.back();
        if (hit_eog) break;
    }

    llama_memory_clear(mem, true);
    if (ctxDft != nullptr) llama_memory_clear(llama_get_memory(ctxDft), true);
    s->cached.clear();
    LOGI("spec tokens=%d drafted=%lld accepted=%lld steps=%lld ms draft=%lld verify=%lld process=%lld accept=%lld",
         emitted, s->spec_drafted, s->spec_accepted, s->spec_steps,
         t_draft / 1000, t_verify / 1000, t_process / 1000, t_accept / 1000);
    return toJava(env, out);
}

extern "C" JNIEXPORT jstring JNICALL
Java_io_github_mrjones123_geto_llm_NativeLlama_nativeGenerate(
        JNIEnv * env, jobject /*thiz*/, jlong handle, jstring prompt, jint maxTokens, jobject sink) {
    auto * s = reinterpret_cast<Session *>(handle);
    if (s == nullptr || s->ctx == nullptr) return toJava(env, "Error: no model is loaded.");
    std::lock_guard<std::mutex> lock(s->mu);
    s->cancel.store(false);
    const int nCtx = static_cast<int>(llama_n_ctx(s->ctx));
    std::string text = fromJava(env, prompt);
    std::vector<llama_token> tokens(text.size() + 32);
    int n = llama_tokenize(
        s->vocab, text.c_str(), static_cast<int32_t>(text.size()),
        tokens.data(), static_cast<int32_t>(tokens.size()), true, true);
    if (n < 0) {
        tokens.resize(static_cast<size_t>(-n));
        n = llama_tokenize(
            s->vocab, text.c_str(), static_cast<int32_t>(text.size()),
            tokens.data(), static_cast<int32_t>(tokens.size()), true, true);
    }
    if (n <= 0) return toJava(env, "Error: the prompt could not be tokenized.");
    tokens.resize(static_cast<size_t>(n));
    if (n + 16 >= nCtx) {
        return toJava(env, "Error: the prompt is too long (" + std::to_string(n) +
                               " tokens for a " + std::to_string(nCtx) + " token window).");
    }
    int budget = static_cast<int>(maxTokens);
    if (budget > nCtx - n) budget = nCtx - n;
    s->last_reply = common_chat_input();
    if (s->spec) {
        return generate_speculative(env, s, tokens, budget, sink);
    }

    size_t common = 0;
    while (common < tokens.size() && common < s->cached.size() &&
           tokens[common] == s->cached[common]) {
        common++;
    }
    if (common < s->cached.size()) {
        llama_memory_t mem = llama_get_memory(s->ctx);
        // A hybrid model (shortconv / recurrent layers) refuses to cut a suffix of its state;
        // then the whole cache has to go and the prompt is prefilled again.
        if (llama_memory_seq_rm(mem, 0, static_cast<llama_pos>(common), -1)) {
            s->cached.resize(common);
        } else {
            llama_memory_clear(mem, true);
            s->cached.clear();
            common = 0;
        }
    }
    size_t i = common;
    while (i < tokens.size()) {
        size_t chunk = static_cast<size_t>(s->n_batch);
        if (chunk > tokens.size() - i) chunk = tokens.size() - i;
        llama_batch batch = llama_batch_get_one(tokens.data() + i, static_cast<int32_t>(chunk));
        int rc = llama_decode(s->ctx, batch);
        if (rc != 0) {
            llama_memory_clear(llama_get_memory(s->ctx), true);
            s->cached.clear();
            return toJava(env, "Error: the prompt could not be processed (code " +
                                   std::to_string(rc) + ").");
        }
        i += chunk;
    }
    s->cached = tokens;

    jclass sinkClass = env->GetObjectClass(sink);
    jmethodID onToken = env->GetMethodID(sinkClass, "onToken", "(Ljava/lang/String;)V");
    std::string out;
    std::vector<char> piece(256);
    for (int generated = 0; generated < budget; generated++) {
        if (s->cancel.load()) break;
        llama_token id = llama_sampler_sample(s->sampler, s->ctx, -1);
        if (llama_vocab_is_eog(s->vocab, id)) break;
        llama_sampler_accept(s->sampler, id);
        int np = llama_token_to_piece(
            s->vocab, id, piece.data(), static_cast<int32_t>(piece.size()), 0, true);
        if (np < 0) {
            piece.resize(static_cast<size_t>(-np));
            np = llama_token_to_piece(
                s->vocab, id, piece.data(), static_cast<int32_t>(piece.size()), 0, true);
        }
        if (np > 0) {
            std::string tok(piece.data(), static_cast<size_t>(np));
            out += tok;
            s->last_reply.append(tok, id);
            jstring jtok = toJava(env, tok);
            env->CallVoidMethod(sink, onToken, jtok);
            env->DeleteLocalRef(jtok);
            if (env->ExceptionCheck()) {
                env->ExceptionClear();
                break;
            }
        }
        s->cached.push_back(id);
        llama_batch batch = llama_batch_get_one(&id, 1);
        if (llama_decode(s->ctx, batch) != 0) break;
    }
    return toJava(env, out);
}
