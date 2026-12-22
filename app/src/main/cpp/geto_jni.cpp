#include <jni.h>
#include <android/log.h>
#include <atomic>
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <mutex>
#include <string>
#include <vector>

#include "llama.h"
#include "ggml.h"
#include "ggml-backend.h"

#define LOG_TAG "geto"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

struct Session {
    llama_model * model = nullptr;
    llama_context * ctx = nullptr;
    const llama_vocab * vocab = nullptr;
    llama_sampler * sampler = nullptr;
    // The tokens whose KV entries are in the cache, in order. The next prompt is compared
    // against this so a follow-up turn only prefills what changed.
    std::vector<llama_token> cached;
    int n_batch = 512;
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
        jint gpuLayers, jstring device) {
    static std::once_flag once;
    std::call_once(once, []() { llama_backend_init(); });
    std::string file = fromJava(env, path);
    llama_model_params mp = llama_model_default_params();
    mp.n_gpu_layers = gpuLayers;
    // An explicit device (HTP0 and the like) pins the offload to it; null means the default,
    // which is the CPU when there is no offload device or n_gpu_layers is 0.
    ggml_backend_dev_t chosen[2] = {nullptr, nullptr};
    if (device != nullptr) {
        std::string dev = fromJava(env, device);
        if (!dev.empty()) {
            ggml_backend_dev_t found = ggml_backend_dev_by_name(dev.c_str());
            if (found != nullptr) {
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
    return reinterpret_cast<jlong>(s);
}

extern "C" JNIEXPORT void JNICALL
Java_io_github_mrjones123_geto_llm_NativeLlama_nativeFree(
        JNIEnv * /*env*/, jobject /*thiz*/, jlong handle) {
    auto * s = reinterpret_cast<Session *>(handle);
    if (s == nullptr) return;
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

/**
 * Renders the messages with the model's own chat template. An empty string back means
 * llama.cpp did not recognise the template and the caller should use its own fallback.
 */
extern "C" JNIEXPORT jstring JNICALL
Java_io_github_mrjones123_geto_llm_NativeLlama_nativeRender(
        JNIEnv * env, jobject /*thiz*/, jlong handle, jobjectArray roles, jobjectArray contents) {
    auto * s = reinterpret_cast<Session *>(handle);
    if (s == nullptr || s->model == nullptr) return toJava(env, "");
    const char * tmpl = llama_model_chat_template(s->model, nullptr);
    if (tmpl == nullptr) return toJava(env, "");
    jsize n = env->GetArrayLength(roles);
    if (n <= 0 || env->GetArrayLength(contents) != n) return toJava(env, "");
    std::vector<std::string> roleStore;
    std::vector<std::string> contentStore;
    roleStore.reserve(static_cast<size_t>(n));
    contentStore.reserve(static_cast<size_t>(n));
    for (jsize i = 0; i < n; i++) {
        auto * role = static_cast<jstring>(env->GetObjectArrayElement(roles, i));
        auto * content = static_cast<jstring>(env->GetObjectArrayElement(contents, i));
        roleStore.push_back(fromJava(env, role));
        contentStore.push_back(fromJava(env, content));
        env->DeleteLocalRef(role);
        env->DeleteLocalRef(content);
    }
    std::vector<llama_chat_message> msgs(static_cast<size_t>(n));
    for (jsize i = 0; i < n; i++) {
        msgs[static_cast<size_t>(i)].role = roleStore[static_cast<size_t>(i)].c_str();
        msgs[static_cast<size_t>(i)].content = contentStore[static_cast<size_t>(i)].c_str();
    }
    size_t cap = 8192;
    while (cap < (static_cast<size_t>(1) << 22)) {
        std::string buf(cap, '\0');
        int32_t need = llama_chat_apply_template(
            tmpl, msgs.data(), msgs.size(), true, buf.data(), static_cast<int32_t>(cap));
        if (need < 0) return toJava(env, "");
        if (static_cast<size_t>(need) <= cap) {
            buf.resize(static_cast<size_t>(need));
            return toJava(env, buf);
        }
        cap = static_cast<size_t>(need) + 1;
    }
    return toJava(env, "");
}

/**
 * Prefills whatever of the prompt is not already in the KV cache, then samples up to
 * maxTokens, calling sink.onToken for each piece. The prompt is tokenized whole and
 * compared against the cached token ids; the difference is decoded, so a turn that extends
 * the conversation only pays for the new part.
 */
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

    size_t common = 0;
    while (common < tokens.size() && common < s->cached.size() &&
           tokens[common] == s->cached[common]) {
        common++;
    }
    if (common < s->cached.size()) {
        llama_memory_seq_rm(llama_get_memory(s->ctx), 0, static_cast<llama_pos>(common), -1);
        s->cached.resize(common);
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
