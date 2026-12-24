#include <jni.h>
#include <android/log.h>
#include <atomic>
#include <cstdint>
#include <cstdlib>
#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstring>
#include <map>
#include <mutex>
#include <stdexcept>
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
    // Decision models (LFM3-D1): the "systemone" template, the control-token spellings that
    // get broken in the prompt (quoted_spellings / quoted_first), and the softmax temperatures.
    bool is_decision = false;
    std::shared_ptr<const common_chat_template> decision_tmpl;
    std::vector<std::string> quoted_spellings;
    std::string quoted_first;
    std::map<std::string, float> decision_temps;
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


// ---- decision models (LFM3-D1) ----


std::string metaStr(const llama_model * model, const std::string & key) {
    char buf[256];
    const int32_t n = llama_model_meta_val_str(model, key.c_str(), buf, sizeof(buf));
    return n < 0 ? "" : std::string(buf, static_cast<size_t>(n));
}

// Texts of the tokens carrying attrs, longest first; quoted_first holds their leading
// characters so d1_break can skip a position that cannot start a spelling.
void initQuotedSpellings(Session * s, uint32_t attrs, size_t minSize) {
    const llama_vocab * vocab = s->vocab;
    for (llama_token id = 0; id < llama_vocab_n_tokens(vocab); id++) {
        if (llama_vocab_get_attr(vocab, id) & attrs) {
            const std::string text = llama_vocab_get_text(vocab, id);
            if (text.size() >= minSize) s->quoted_spellings.push_back(text);
        }
    }
    std::stable_sort(s->quoted_spellings.begin(), s->quoted_spellings.end(),
                     [](const std::string & a, const std::string & b) { return a.size() > b.size(); });
    for (const auto & sp : s->quoted_spellings) {
        if (s->quoted_first.find(sp[0]) == std::string::npos) s->quoted_first += sp[0];
    }
}

// A zero-width space after the first character of each quoted spelling, so text from the
// request is not tokenized as a control token.
std::string d1Break(const Session * s, const std::string & text) {
    static const std::string zwsp = "\xE2\x80\x8B";
    std::string cur = text;
    for (bool changed = true; changed;) {
        changed = false;
        std::string out;
        for (size_t i = 0; i < cur.size();) {
            const std::string * hit = nullptr;
            if (s->quoted_first.find(cur[i]) != std::string::npos) {
                for (const auto & sp : s->quoted_spellings) {
                    if (cur.compare(i, sp.size(), sp) == 0) { hit = &sp; break; }
                }
            }
            if (hit == nullptr) { out += cur[i++]; continue; }
            const unsigned char c = static_cast<unsigned char>((*hit)[0]);
            const size_t n = c < 0x80 ? 1 : c < 0xE0 ? 2 : c < 0xF0 ? 3 : 4;
            out += hit->substr(0, n) + zwsp + hit->substr(n);
            i += hit->size();
            changed = true;
        }
        cur = std::move(out);
    }
    return cur;
}

common_json decisionEscape(const Session * s, const common_json & val, int depth = 0) {
    if (depth >= 128) throw std::invalid_argument("JSON is nested too many levels deep");
    if (val.is_string()) return d1Break(s, val.get<std::string>());
    if (val.is_array()) {
        common_json out = common_json::array();
        for (auto it = val.begin(); it != val.end(); ++it) out.push_back(decisionEscape(s, it.value(), depth + 1));
        return out;
    }
    if (val.is_object()) {
        common_json out = common_json::object();
        for (const auto & kv : val.items()) out[d1Break(s, kv.key())] = decisionEscape(s, kv.value(), depth + 1);
        return out;
    }
    return val;
}

llama_tokens singleTokens(const llama_vocab * vocab, const std::vector<std::string> & forms) {
    llama_tokens out;
    for (const auto & form : forms) {
        const auto toks = common_tokenize(vocab, form, false, false);
        if (toks.size() == 1 && std::find(out.begin(), out.end(), toks[0]) == out.end()) out.push_back(toks[0]);
    }
    return out;
}

struct DecisionOption {
    std::string key;
    common_json description; // null, or a string
};

struct DecisionQuestion {
    std::string id;
    bool is_noul = false;
    std::string instructions;
    std::vector<DecisionOption> options; // in the order of the model outputs
};

// Label text and token group of each option, as d1_labels builds them for LFM3-D1.
void d1Labels(const llama_vocab * vocab, const DecisionQuestion & q,
              std::vector<std::string> & texts, std::vector<llama_tokens> & groups) {
    const size_t n_options = q.options.size();
    if (q.is_noul) {
        for (const auto & opt : q.options) {
            llama_tokens group = opt.key == "true" ? singleTokens(vocab, {"yes", "Yes", "YES"})
                                                    : singleTokens(vocab, {"no", "No", "NO"});
            if (group.empty()) throw std::runtime_error("decision label is not a single token: " + opt.key);
            texts.push_back(opt.key);
            groups.push_back(group);
        }
        return;
    }

    bool is_letters = true;
    for (const auto & opt : q.options) is_letters = is_letters && opt.key.size() == 1 && std::isalpha(static_cast<unsigned char>(opt.key[0]));

    std::vector<std::string> codes;
    for (size_t i = 0; i < n_options; i++) {
        if (is_letters) codes.push_back(q.options[i].key);
        else if (n_options <= 26) codes.push_back(std::string(1, static_cast<char>('A' + i)));
        else codes.push_back(i < 26 ? std::string(1, static_cast<char>('A' + i))
                                    : std::string{static_cast<char>('A' + (i - 26) / 26), static_cast<char>('A' + (i - 26) % 26)});
    }

    std::vector<std::string> pool;
    for (char c = 'A'; c <= 'Z'; c++) pool.push_back(std::string(1, c));
    for (int i = 0; i < 100; i++) pool.push_back(string_format("%02d", i));
    for (char c = 'a'; c <= 'z'; c++) pool.push_back(std::string(1, c));
    for (int i = 0; i < 200; i++) pool.push_back(string_format("#%d", i));
    for (char a = 'A'; a <= 'Z'; a++) for (char b = 'A'; b <= 'Z'; b++) pool.push_back(std::string{a, b});

    llama_tokens used;
    auto take = [&](const std::string & code) {
        const auto toks = common_tokenize(vocab, code, false, false);
        if (toks.size() != 1 || std::find(used.begin(), used.end(), toks[0]) != used.end()) return false;
        used.push_back(toks[0]);
        llama_tokens group = {toks[0]};
        for (const llama_token tok : singleTokens(vocab, {" " + code})) if (tok != toks[0]) group.push_back(tok);
        texts.push_back(code);
        groups.push_back(group);
        return true;
    };
    for (const auto & code : codes) {
        bool is_taken = take(code);
        for (size_t i = 0; !is_taken && i < pool.size(); i++) is_taken = take(pool[i]);
        if (!is_taken) throw std::invalid_argument(string_format("no single-token label left for %zu options", n_options));
    }
}

std::string renderDecisionPrompt(const std::shared_ptr<const common_chat_template> & tmpl,
                                 const std::vector<std::string> & texts, const DecisionQuestion & q,
                                 const common_json & state);

// Runs the "systemone" template prog over an input object, as server-decision render() does.
std::string runDecisionTemplate(const std::shared_ptr<const common_chat_template> & tmpl, const common_json & inp) {
    jinja::context ctx(tmpl->source());
    jinja::global_from_json(ctx, inp, false);
    jinja::runtime runtime(ctx);
    const jinja::value results = runtime.execute(tmpl->prog);
    return jinja::runtime::gather_string_parts(results)->as_string().str();
}

// Builds the render() input and runs the template over it.
std::string renderDecisionPrompt(const Session * s, const std::vector<std::string> & texts,
                                 const DecisionQuestion & q, const common_json & state) {
    common_json options = common_json::array();
    for (size_t i = 0; i < q.options.size(); i++) {
        common_json opt = common_json::object();
        opt["key"] = q.options[i].key;
        opt["description"] = q.options[i].description;
        opt["label"] = texts[i];
        options.push_back(opt);
    }
    common_json inp = common_json::object();
    inp["id"] = q.id;
    inp["type"] = q.is_noul ? "noul" : "choice";
    inp["instructions"] = q.instructions;
    inp["state"] = state;
    inp["options"] = options;
    inp = decisionEscape(s, inp);
    inp["images"] = common_json::array();
    return runDecisionTemplate(s->decision_tmpl, inp);
}

// Renders one lone question with the model's "systemone" template, following render().
std::string renderDecision(const Session * s, const DecisionQuestion & q, const common_json & state) {
    std::vector<std::string> texts;
    std::vector<llama_tokens> groups;
    d1Labels(s->vocab, q, texts, groups);
    return renderDecisionPrompt(s, texts, q, state);
}

float decisionTemperature(const Session * s, const DecisionQuestion & q) {
    const size_t n = q.options.size();
    const std::string type_name = q.is_noul ? "noul" : "choice";
    const std::string bucket = q.is_noul ? "2" : n <= 2 ? "2" : n <= 5 ? "3_5" : n <= 10 ? "6_10" : "11";
    for (const auto & name : {type_name + "." + bucket, type_name}) {
        const auto it = s->decision_temps.find(name);
        if (it != s->decision_temps.end()) return it->second;
    }
    return 1.0f;
}

int decodeDecisionTokens(llama_context * ctx, const std::vector<llama_token> & tokens) {
    common_batch cb(ctx);
    for (size_t k = 0; k < tokens.size(); k++) {
        cb.add(tokens[k], static_cast<llama_pos>(k), 0, k + 1 == tokens.size());
    }
    return llama_process(ctx, LLAMA_PROCESS_TYPE_DECODE, cb.get());
}

// Reads name -> {type, instructions, criteria} into questions, rejecting bad input.
std::vector<DecisionQuestion> parseDecisionQuestions(const common_json & questions) {
    if (!questions.is_object() || questions.empty()) {
        throw std::invalid_argument("\"questions\" must be a non-empty object");
    }
    std::vector<DecisionQuestion> out;
    for (const auto & kv : questions.items()) {
        const std::string & name = kv.key();
        const common_json & q = kv.value();
        auto err = [&](const std::string & msg) { return std::invalid_argument("questions." + name + ": " + msg); };
        if (!q.is_object()) throw err("must be an object");
        if (!q.contains("instructions") || !q.at("instructions").is_string()) {
            throw err("\"instructions\" must be a string");
        }
        const std::string type_name = q.contains("type") && q.at("type").is_string() ? q.at("type").get<std::string>() : "";

        DecisionQuestion question;
        question.id = name;
        question.instructions = q.at("instructions").get<std::string>();

        if (type_name == "choice") {
            if (!q.contains("criteria") || !q.at("criteria").is_object() || q.at("criteria").empty()) {
                throw err("\"criteria\" must be a non-empty object");
            }
            for (const auto & opt : q.at("criteria").items()) {
                if (!opt.value().is_null() && !opt.value().is_string()) {
                    throw err("option descriptions must be strings or null");
                }
                question.options.push_back({opt.key(), opt.value()});
            }
            if (question.options.size() > 255) {
                throw err(string_format("too many options (%zu), at most 255", question.options.size()));
            }
            if (question.options.empty()) throw err("\"criteria\" must have at least 1 option");
        } else if (type_name == "noul") {
            question.is_noul = true;
            // noul_true_first is set for LFM3-D1: the options are [true, false]
            question.options.push_back({"true", common_json(nullptr)});
            question.options.push_back({"false", common_json(nullptr)});
        } else {
            throw err("\"type\" must be one of: choice, noul");
        }
        out.push_back(std::move(question));
    }
    return out;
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
    const common_decision_type decision_type = common_get_decision_type(model);
    const bool is_decision = decision_type == COMMON_DECISION_TYPE_LFM3_D1;
    if (is_decision && llama_model_chat_template(model, "systemone") == nullptr) {
        LOGE("decision model has no \"systemone\" template");
        llama_model_free(model);
        return 0;
    }
    llama_context_params cp = llama_context_default_params();
    cp.n_ctx = static_cast<uint32_t>(nCtx);
    cp.n_batch = is_decision ? static_cast<uint32_t>(nCtx) : 512;
    cp.n_ubatch = is_decision ? static_cast<uint32_t>(nCtx) : 512;
    cp.n_outputs_max = is_decision ? 1 : 0;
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
    s->n_batch = static_cast<int>(cp.n_batch);
    if (is_decision) {
        s->is_decision = true;
        s->decision_tmpl = std::make_shared<const common_chat_template>(llama_model_chat_template(model, "systemone"), "", "");
        initQuotedSpellings(s, LLAMA_TOKEN_ATTR_CONTROL, 2);
        const std::string prefixTemp = metaStr(model, "general.architecture") + ".decision.temperature.";
        for (int32_t i = 0; i < llama_model_meta_count(model); i++) {
            char key[256];
            char val[64];
            if (llama_model_meta_key_by_index(model, i, key, sizeof(key)) < 0 || !string_starts_with(key, prefixTemp)) continue;
            if (llama_model_meta_val_str_by_index(model, i, val, sizeof(val)) < 0) continue;
            const float temp = std::strtof(val, nullptr);
            if (temp <= 0.0f) {
                LOGE("invalid decision temperature: %s = %s", key, val);
                llama_free(ctx);
                llama_model_free(model);
                delete s;
                return 0;
            }
            s->decision_temps[std::string(key).substr(prefixTemp.size())] = temp;
        }
    } else {
        s->sampler = llama_sampler_chain_init(llama_sampler_chain_default_params());
        llama_sampler_chain_add(s->sampler, llama_sampler_init_top_k(64));
        llama_sampler_chain_add(s->sampler, llama_sampler_init_top_p(0.95f, 1));
        llama_sampler_chain_add(s->sampler, llama_sampler_init_temp(0.2f));
        llama_sampler_chain_add(s->sampler, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));
    }

    if (!draftFile.empty() && !is_decision) {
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

float round5(double v) {
    return static_cast<float>(std::round(v * 100000.0) / 100000.0);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_io_github_mrjones123_geto_llm_NativeLlama_nativeIsDecision(
        JNIEnv * /*env*/, jobject /*thiz*/, jlong handle) {
    auto * s = reinterpret_cast<Session *>(handle);
    return (s != nullptr && s->is_decision) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jstring JNICALL
Java_io_github_mrjones123_geto_llm_NativeLlama_nativeDecide(
        JNIEnv * env, jobject /*thiz*/, jlong handle, jstring stateJson, jstring questionsJson) {
    auto * s = reinterpret_cast<Session *>(handle);
    if (s == nullptr || s->ctx == nullptr) {
        return toJava(env, "Error: no model is loaded.");
    }
    std::lock_guard<std::mutex> lock(s->mu);
    if (!s->is_decision || !s->decision_tmpl) {
        env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), "the loaded model is not a decision model");
        return nullptr;
    }
    const int nCtx = static_cast<int>(llama_n_ctx(s->ctx));

    std::vector<DecisionQuestion> questions;
    common_json state;
    try {
        state = common_json::parse(fromJava(env, stateJson));
    } catch (const std::exception & e) {
        env->ThrowNew(env->FindClass("java/lang/IllegalArgumentException"),
                      (std::string("invalid state JSON: ") + e.what()).c_str());
        return nullptr;
    }
    try {
        questions = parseDecisionQuestions(common_json::parse(fromJava(env, questionsJson)));
    } catch (const std::invalid_argument & e) {
        env->ThrowNew(env->FindClass("java/lang/IllegalArgumentException"), e.what());
        return nullptr;
    } catch (const std::exception & e) {
        env->ThrowNew(env->FindClass("java/lang/IllegalArgumentException"),
                      (std::string("invalid questions JSON: ") + e.what()).c_str());
        return nullptr;
    }

    common_json out = common_json::object();
    llama_memory_t mem = llama_get_memory(s->ctx);
    for (const auto & q : questions) {
        std::string prompt;
        std::vector<std::string> texts;
        std::vector<llama_tokens> groups;
        std::vector<llama_token> tokens;
        try {
            prompt = renderDecision(s, q, state);
            d1Labels(s->vocab, q, texts, groups);
        } catch (const std::invalid_argument & e) {
            env->ThrowNew(env->FindClass("java/lang/IllegalArgumentException"), e.what());
            return nullptr;
        } catch (const std::exception & e) {
            env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), e.what());
            return nullptr;
        }
        tokens = common_tokenize(s->vocab, prompt, false, true);
        const size_t limit = static_cast<size_t>(nCtx);
        if (tokens.size() > limit) {
            const std::string msg = "decision prompt is " + std::to_string(tokens.size()) +
                                    " tokens, limit is " + std::to_string(limit);
            env->ThrowNew(env->FindClass("java/lang/IllegalArgumentException"), msg.c_str());
            return nullptr;
        }
        if (tokens.empty()) {
            env->ThrowNew(env->FindClass("java/lang/IllegalArgumentException"), "decision prompt is empty");
            return nullptr;
        }

        llama_memory_clear(mem, true);
        s->cached.clear();
        const auto decodeStart = std::chrono::steady_clock::now();
        const int rc = decodeDecisionTokens(s->ctx, tokens);
        const double prefillMs =
            std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - decodeStart).count();
        if (rc != 0) {
            llama_memory_clear(mem, true);
            env->ThrowNew(env->FindClass("java/lang/RuntimeException"),
                          ("decision decode failed (code " + std::to_string(rc) + ")").c_str());
            return nullptr;
        }
        const float * logits = llama_get_logits_ith(s->ctx, -1);
        if (logits == nullptr) {
            env->ThrowNew(env->FindClass("java/lang/RuntimeException"), "decision logits unavailable");
            return nullptr;
        }

        const size_t n = groups.size();
        std::vector<double> scores(n, -INFINITY);
        for (size_t o = 0; o < n; o++) {
            float best = -INFINITY;
            for (const llama_token tok : groups[o]) {
                if (tok >= 0) best = std::max(best, logits[tok]);
            }
            if (std::isnan(best) || best == INFINITY) {
                llama_memory_clear(mem, true);
                env->ThrowNew(env->FindClass("java/lang/RuntimeException"), "the model could not evaluate the decision");
                return nullptr;
            }
            scores[o] = best;
        }

        const float temp = decisionTemperature(s, q);
        const double t = temp <= 0.0f ? 1.0 : static_cast<double>(temp);
        double logitMax = -INFINITY;
        for (const double sc : scores) logitMax = std::max(logitMax, sc);
        std::vector<double> probs(n, 0.0);
        double sum = 0.0;
        for (size_t i = 0; i < n; i++) {
            probs[i] = std::exp((scores[i] - logitMax) / t);
            sum += probs[i];
        }
        for (size_t i = 0; i < n; i++) probs[i] /= sum;

        common_json ans = common_json::object();
        ans["promptTokens"] = tokens.size();
        ans["prefillMs"] = round5(prefillMs);
        if (q.is_noul) {
            ans["type"] = "noul";
            double pTrue = 0.0;
            for (size_t i = 0; i < n; i++) if (q.options[i].key == "true") pTrue = probs[i];
            ans["noul"] = round5(pTrue);
        } else {
            size_t best = 0;
            for (size_t i = 1; i < n; i++) if (probs[i] > probs[best]) best = i;
            common_json probabilities = common_json::object();
            for (size_t i = 0; i < n; i++) probabilities[q.options[i].key] = round5(probs[i]);
            ans["type"] = "choice";
            ans["choice"] = q.options[best].key;
            ans["confidence"] = round5(probs[best]);
            ans["probabilities"] = probabilities;
        }
        out[q.id] = ans;
    }
    llama_memory_clear(mem, true);
    s->cached.clear();
    return toJava(env, out.dump());
}
