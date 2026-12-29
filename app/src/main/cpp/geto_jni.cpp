#include <jni.h>
#include <android/log.h>
#include <array>
#include <atomic>
#include <cstdint>
#include <cstdlib>
#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstring>
#include <deque>
#include <map>
#include <mutex>
#include <stdexcept>
#include <string>
#include <thread>
#include <unordered_map>
#include <utility>
#include <vector>

#include "llama.h"
#include "ggml.h"
#include "ggml-backend.h"
#include "chat.h"
#include "common.h"
#include "sampling.h"
#include "speculative.h"

const std::vector<std::pair<std::string, ggml_tensor *>> & llama_internal_get_tensor_map(const llama_model * model);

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
    // Lookahead replay verification: 0 keeps plain decoding. Otherwise this is the total
    // row budget per verification step, including the root.
    int32_t lookahead_rows = 0;
    bool greedy = false;
    // Per-generation token ids and window accounting, for UiBench traces and the
    // context-exhaustion guard.
    std::vector<llama_token> last_ids;
    std::vector<llama_token> last_prompt_ids;
    long long last_prompt_tokens = 0;
    long long last_context_tokens = 0;
    long long last_output_budget = 0;
    long long last_generated_tokens = 0;
    bool last_truncated = false;
    bool last_context_limited = false;
    // Lookahead source/table options (L5). Mode: 0 replay, 1 prediction, 2 hybrid.
    int32_t lookahead_mode = 0;
    int32_t lookahead_top_k = 4;
    int32_t lookahead_table_entries = 65536;
    bool lookahead_tree = false;
    bool capture_predictions = false;
    // First-pass capture (Nanbeige loop 1): hidden state at the start of loop 2, projected by
    // the model's own output head on the CPU. Set up lazily only for prediction/hybrid modes.
    bool first_pass_checked = false;
    bool first_pass_available = false;
    bool first_pass_enabled = false;
    uint32_t first_pass_layer = 0;
    int first_pass_n_embd = 0;
    int first_pass_n_vocab = 0;
    size_t first_pass_row_bytes = 0;
    ggml_type first_pass_type = GGML_TYPE_COUNT;
    const uint8_t * first_pass_weight = nullptr;
    std::vector<uint8_t> first_pass_weight_copy;
    double first_pass_setup_ms = 0.0;
    int last_decode_tokens = 0;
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
Java_io_github_mrjones123_geto_llm_NativeLlama_nativeSetEnv(
        JNIEnv * env, jclass /*clazz*/, jstring key, jstring value) {
    const std::string k = fromJava(env, key);
    const std::string v = fromJava(env, value);
    if (!k.empty()) {
        setenv(k.c_str(), v.c_str(), 1);
        LOGI("ENV %s=%s", k.c_str(), v.c_str());
    }
}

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
            // Cap each Hexagon static/dynamic buffer at 512 MiB (the default 1 GiB + 4 KiB
            // alignment rounds to 0x40001000, which SM8650 v75 FastRPC rejects with -EINVAL).
            setenv("GGML_HEXAGON_MBUF", "512M,512M", 0);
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
    if (offloadRequested) {
        // Avoid mapping large host weight buffers into Hexagon's 32-bit FastRPC IOVA space (SM8650 v75).
        mp.no_host = true;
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
    const int32_t trainCtx = llama_model_n_ctx_train(model);
    uint32_t effectiveCtx = (nCtx > 0)
        ? static_cast<uint32_t>(nCtx)
        : static_cast<uint32_t>(trainCtx > 0 ? trainCtx : 4096);
    const int32_t modelLayers = llama_model_n_layer(model);
    const int loopCount = std::atoi(metaStr(model, "nanbeige.loop_count").c_str());

    // RAM-aware KV cache sizing: on 8-12 GB Android phones, requesting a 128K trained context
    // triggers Android's lmkd SIGKILL before llama_init_from_model can return nullptr.
    if (!is_decision) {
        uint64_t memAvailBytes = 0;
        if (FILE * f = std::fopen("/proc/meminfo", "r")) {
            char line[256];
            while (std::fgets(line, sizeof(line), f)) {
                unsigned long long kb = 0;
                if (std::sscanf(line, "MemAvailable: %llu kB", &kb) == 1) {
                    memAvailBytes = kb * 1024ULL;
                    break;
                }
            }
            std::fclose(f);
        }
        if (memAvailBytes > 0) {
            const int32_t nHead = std::max(1, llama_model_n_head(model));
            const int32_t nHeadKv = std::max(1, llama_model_n_head_kv(model));
            const int32_t nEmbd = std::max(64, llama_model_n_embd(model));
            const int32_t headDim = std::max(64, nEmbd / nHead);
            const uint64_t effLayers = static_cast<uint64_t>(std::max(1, modelLayers))
                * static_cast<uint64_t>(std::max(1, loopCount));
            // K + V in fp16 (2 bytes each) per token across all logical layers.
            const uint64_t bytesPerTok = effLayers * 2ULL * static_cast<uint64_t>(nHeadKv)
                * static_cast<uint64_t>(headDim) * 2ULL;
            // Reserve at most 30% of currently available RAM for KV cache (and leave >= 1.2 GB headroom).
            const uint64_t headroom = 1200ULL * 1024ULL * 1024ULL;
            const uint64_t safeBudget = (memAvailBytes > headroom)
                ? std::min<uint64_t>((memAvailBytes * 30ULL) / 100ULL, memAvailBytes - headroom)
                : (256ULL * 1024ULL * 1024ULL);
            uint32_t ramMaxCtx = static_cast<uint32_t>(std::min<uint64_t>(
                32768ULL, safeBudget / std::max<uint64_t>(1ULL, bytesPerTok)));
            // Round down to a clean multiple of 512, minimum 2048.
            ramMaxCtx = std::max<uint32_t>(2048u, (ramMaxCtx / 512u) * 512u);
            if (effectiveCtx > ramMaxCtx) {
                LOGI("RAM-aware cap: n_ctx %u -> %u (MemAvail=%.0fMB, bytesPerTok=%llu, effLayers=%llu)",
                     effectiveCtx, ramMaxCtx, memAvailBytes / (1024.0 * 1024.0),
                     (unsigned long long) bytesPerTok, (unsigned long long) effLayers);
                effectiveCtx = ramMaxCtx;
            }
        }
    }

    if (offloadRequested && !is_decision && (modelLayers >= 64 || loopCount >= 4) && effectiveCtx > 2048) {
        LOGI("capping n_ctx %u -> 2048 for %d-layer (%d-loop) offloaded model to fit DSP IOVA",
             effectiveCtx, modelLayers, loopCount);
        effectiveCtx = 2048;
    }
    cp.n_ctx = effectiveCtx;
    cp.n_batch = is_decision ? effectiveCtx : 512;
    cp.n_ubatch = is_decision ? effectiveCtx : 512;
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
                cparams.no_host = true;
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

static long long nowMicros() {
    return std::chrono::duration_cast<std::chrono::microseconds>(
               std::chrono::steady_clock::now().time_since_epoch())
        .count();
}

static llama_token argmaxLogits(const llama_vocab * vocab, llama_context * ctx, int32_t index) {
    const float * logits = llama_get_logits_ith(ctx, index);
    if (logits == nullptr) return -1;
    const int n = llama_vocab_n_tokens(vocab);
    llama_token best = 0;
    float bestValue = logits[0];
    for (int i = 1; i < n; i++) {
        if (logits[i] > bestValue) {
            bestValue = logits[i];
            best = i;
        }
    }
    return best;
}

static jstring clearAndError(JNIEnv * env, Session * s, const std::string & message) {
    llama_memory_clear(llama_get_memory(s->ctx), true);
    s->cached.clear();
    return toJava(env, message);
}

static int decodeTokenAt(Session * s, llama_token tok, int pos, double & msBatch) {
    common_batch cb(s->ctx);
    cb.add(tok, static_cast<llama_pos>(pos), 0, true);
    const long long t0 = nowMicros();
    const int rc = llama_process(s->ctx, LLAMA_PROCESS_TYPE_DECODE, cb.get());
    msBatch += static_cast<double>(nowMicros() - t0) / 1000.0;
    if (rc == 0) s->last_decode_tokens = 1;
    return rc;
}

static int decodeChunks(Session * s, const std::vector<llama_token> & tokens, size_t from, bool & decodedAny) {
    size_t i = from;
    while (i < tokens.size()) {
        const size_t chunk = std::min(static_cast<size_t>(s->n_batch), tokens.size() - i);
        llama_batch batch = llama_batch_get_one(const_cast<llama_token *>(tokens.data() + i), static_cast<int32_t>(chunk));
        const int rc = llama_decode(s->ctx, batch);
        if (rc != 0) return rc;
        decodedAny = true;
        s->last_decode_tokens = static_cast<int>(chunk);
        i += chunk;
    }
    return 0;
}

static int prefillFromScratch(Session * s, const std::vector<llama_token> & tokens) {
    llama_memory_clear(llama_get_memory(s->ctx), true);
    s->cached.clear();
    bool decodedAny = false;
    const int rc = decodeChunks(s, tokens, 0, decodedAny);
    if (rc != 0) return rc;
    s->cached = tokens;
    return 0;
}

static int ensurePlainPromptLogits(Session * s, const std::vector<llama_token> & tokens) {
    if (tokens.empty()) return 0;
    llama_memory_t mem = llama_get_memory(s->ctx);
    const size_t keep = tokens.size() - 1;
    if (!llama_memory_seq_rm(mem, 0, static_cast<llama_pos>(keep), -1)) {
        return prefillFromScratch(s, tokens);
    }
    s->cached.resize(keep);
    llama_token last = tokens.back();
    llama_batch batch = llama_batch_get_one(&last, 1);
    const int rc = llama_decode(s->ctx, batch);
    if (rc != 0) return rc;
    s->cached.push_back(last);
    s->last_decode_tokens = 1;
    return 0;
}

static int prefillPrompt(Session * s, const std::vector<llama_token> & tokens, double & msPrefill, bool & decodedAny) {
    llama_memory_t mem = llama_get_memory(s->ctx);
    size_t common = 0;
    while (common < tokens.size() && common < s->cached.size() && tokens[common] == s->cached[common]) common++;
    if (common < s->cached.size()) {
        if (llama_memory_seq_rm(mem, 0, static_cast<llama_pos>(common), -1)) {
            s->cached.resize(common);
        } else {
            llama_memory_clear(mem, true);
            s->cached.clear();
            common = 0;
        }
    }
    const long long t0 = nowMicros();
    decodedAny = false;
    int rc = decodeChunks(s, tokens, common, decodedAny);
    if (rc != 0) {
        llama_memory_clear(mem, true);
        s->cached.clear();
        return rc;
    }
    if (!decodedAny && !tokens.empty()) {
        rc = prefillFromScratch(s, tokens);
        if (rc != 0) {
            llama_memory_clear(mem, true);
            s->cached.clear();
            return rc;
        }
    } else {
        s->cached = tokens;
    }
    msPrefill += static_cast<double>(nowMicros() - t0) / 1000.0;
    return 0;
}

static int restoreKv(Session * s, const std::vector<llama_token> & keep, double & msPrefill, long long & prefillTokens) {
    const long long t0 = nowMicros();
    llama_memory_t mem = llama_get_memory(s->ctx);
    if (llama_memory_seq_rm(mem, 0, static_cast<llama_pos>(keep.size()), -1)) {
        s->cached = keep;
        msPrefill += static_cast<double>(nowMicros() - t0) / 1000.0;
        return 0;
    }
    llama_memory_clear(mem, true);
    s->cached.clear();
    bool refilled = false;
    const int err = decodeChunks(s, keep, 0, refilled);
    msPrefill += static_cast<double>(nowMicros() - t0) / 1000.0;
    if (err != 0) {
        llama_memory_clear(mem, true);
        s->cached.clear();
        return err;
    }
    s->cached = keep;
    prefillTokens += static_cast<long long>(keep.size());
    return 0;
}

static void timedRollback(
        Session * s, const std::vector<llama_token> & keep, double & msRollback, double & msPrefill, long long & prefillTokens) {
    const long long t0 = nowMicros();
    restoreKv(s, keep, msPrefill, prefillTokens);
    msRollback += static_cast<double>(nowMicros() - t0) / 1000.0;
}

static int metaInt(Session * s, const std::string & key, int fallback) {
    const std::string value = metaStr(s->model, key);
    if (value.empty()) return fallback;
    try {
        return std::stoi(value);
    } catch (const std::exception &) {
        return fallback;
    }
}

static const ggml_tensor * findOutputTensor(Session * s) {
    const auto & tensors = llama_internal_get_tensor_map(s->model);
    for (const auto & item : tensors) {
        if (item.first == "output.weight") return item.second;
    }
    return nullptr;
}

static bool copyOutputWeight(Session * s, const ggml_tensor * output) {
    const size_t nbytes = ggml_nbytes(output);
    const long long t0 = nowMicros();
    if (output->buffer != nullptr && output->data != nullptr && ggml_backend_buffer_is_host(output->buffer)) {
        s->first_pass_weight = static_cast<const uint8_t *>(output->data);
        s->first_pass_setup_ms = static_cast<double>(nowMicros() - t0) / 1000.0;
        LOGI("PREDICTION head host layer=%u n_embd=%d n_vocab=%d type=%s bytes=%zu ms=%.1f",
             s->first_pass_layer, s->first_pass_n_embd, s->first_pass_n_vocab,
             ggml_type_name(output->type), nbytes, s->first_pass_setup_ms);
        return true;
    }
    s->first_pass_weight_copy.resize(nbytes);
    ggml_backend_tensor_get(output, s->first_pass_weight_copy.data(), 0, nbytes);
    s->first_pass_weight = s->first_pass_weight_copy.data();
    s->first_pass_setup_ms = static_cast<double>(nowMicros() - t0) / 1000.0;
    LOGI("PREDICTION head copied layer=%u n_embd=%d n_vocab=%d type=%s bytes=%zu ms=%.1f",
         s->first_pass_layer, s->first_pass_n_embd, s->first_pass_n_vocab,
         ggml_type_name(output->type), nbytes, s->first_pass_setup_ms);
    return true;
}

static bool configureFirstPass(Session * s, const ggml_tensor * output, int blocks) {
    const ggml_type_traits * traits = ggml_get_type_traits(output->type);
    if (traits == nullptr || traits->to_float == nullptr) return false;
    if (output->ne[0] <= 0 || output->ne[1] <= 0) return false;
    const size_t nbytes = ggml_nbytes(output);
    s->first_pass_type = output->type;
    s->first_pass_n_embd = static_cast<int>(output->ne[0]);
    s->first_pass_n_vocab = static_cast<int>(output->ne[1]);
    s->first_pass_row_bytes = nbytes / static_cast<size_t>(s->first_pass_n_vocab);
    s->first_pass_layer = static_cast<uint32_t>(blocks);
    return copyOutputWeight(s, output);
}

static bool ensureFirstPass(Session * s) {
    if (s->first_pass_checked) return s->first_pass_available;
    s->first_pass_checked = true;
    if (metaStr(s->model, "general.architecture") != "nanbeige") return false;
    const int loops = metaInt(s, "nanbeige.num_loops", 1);
    const int blocks = metaInt(s, "nanbeige.block_count", 0);
    if (loops < 2 || blocks <= 0) return false;
    const ggml_tensor * output = findOutputTensor(s);
    if (output == nullptr) return false;
    s->first_pass_available = configureFirstPass(s, output, blocks);
    return s->first_pass_available;
}

static bool enableFirstPass(Session * s) {
    if (s->first_pass_enabled) return s->first_pass_available;
    if (!ensureFirstPass(s)) {
        LOGI("PREDICTION unavailable: this backend cannot expose first-pass logits");
        return false;
    }
    llama_set_embeddings_layer_inp(s->ctx, s->first_pass_layer, true);
    s->first_pass_enabled = true;
    return true;
}

static bool copyHiddenRow(Session * s, int row, std::vector<float> & out) {
    if (!s->first_pass_enabled || row < 0 || row >= s->last_decode_tokens) return false;
    const float * base = llama_get_embeddings_layer_inp(s->ctx, s->first_pass_layer);
    if (base == nullptr) return false;
    const size_t offset = static_cast<size_t>(row) * static_cast<size_t>(s->first_pass_n_embd);
    out.assign(base + offset, base + offset + s->first_pass_n_embd);
    return true;
}

static std::vector<std::pair<llama_token, int>> headTopK(
        Session * s, const std::vector<float> & hidden, double & msHead) {
    const int vocab = s->first_pass_n_vocab;
    const int nEmbd = s->first_pass_n_embd;
    const int topK = std::max(1, std::min(s->lookahead_top_k, vocab));
    std::vector<float> scores(static_cast<size_t>(vocab));
    const int threads = std::max(1, std::min(4, static_cast<int>(std::thread::hardware_concurrency())));
    const ggml_type_traits * traits = ggml_get_type_traits(s->first_pass_type);
    const long long t0 = nowMicros();
    auto worker = [&](int id) {
        std::vector<float> row(static_cast<size_t>(nEmbd));
        for (int v = id; v < vocab; v += threads) {
            const uint8_t * ptr = s->first_pass_weight + static_cast<size_t>(v) * s->first_pass_row_bytes;
            traits->to_float(ptr, row.data(), nEmbd);
            float acc = 0.0f;
            for (int j = 0; j < nEmbd; j++) acc += row[static_cast<size_t>(j)] * hidden[static_cast<size_t>(j)];
            scores[static_cast<size_t>(v)] = acc;
        }
    };
    std::vector<std::thread> pool;
    for (int i = 1; i < threads; i++) pool.emplace_back(worker, i);
    worker(0);
    for (auto & thread : pool) thread.join();
    msHead += static_cast<double>(nowMicros() - t0) / 1000.0;
    std::vector<int> idx(static_cast<size_t>(vocab));
    for (int i = 0; i < vocab; i++) idx[static_cast<size_t>(i)] = i;
    std::partial_sort(
        idx.begin(), idx.begin() + topK, idx.end(), [&](int a, int b) {
            const float sa = scores[static_cast<size_t>(a)];
            const float sb = scores[static_cast<size_t>(b)];
            if (sa != sb) return sa > sb;
            return a < b;
        });
    std::vector<std::pair<llama_token, int>> out;
    out.reserve(static_cast<size_t>(topK));
    for (int i = 0; i < topK; i++) out.emplace_back(static_cast<llama_token>(idx[static_cast<size_t>(i)]), i + 1);
    return out;
}

static constexpr int LOOK_SUFFIX = 16;

struct SuffixKey {
    std::array<llama_token, LOOK_SUFFIX> tok{};
    uint8_t len = 0;

    bool operator==(const SuffixKey & other) const {
        if (len != other.len) return false;
        for (uint8_t i = 0; i < len; i++) {
            if (tok[i] != other.tok[i]) return false;
        }
        return true;
    }
};

struct SuffixKeyHash {
    size_t operator()(const SuffixKey & key) const {
        uint64_t h = 1469598103934665603ULL;
        for (uint8_t i = 0; i < key.len; i++) {
            h ^= static_cast<uint32_t>(key.tok[i]);
            h *= 1099511628211ULL;
        }
        return static_cast<size_t>(h);
    }
};

struct ReplayEntry {
    llama_token next = -1;
    bool has = false;
};

struct PredictionEntry {
    std::vector<std::pair<llama_token, int>> topk;
};

template <typename V>
class BoundedTable {
public:
    BoundedTable() = default;

    void reset(size_t capacity) {
        map_.clear();
        order_.clear();
        capacity_ = capacity == 0 ? 1 : capacity;
    }

    void put(const SuffixKey & key, const V & value) {
        auto it = map_.find(key);
        if (it != map_.end()) {
            it->second = value;
            return;
        }
        if (map_.size() >= capacity_) {
            map_.erase(order_.front());
            order_.pop_front();
        }
        map_.emplace(key, value);
        order_.push_back(key);
    }

    const V * get(const SuffixKey & key) const {
        auto it = map_.find(key);
        return it == map_.end() ? nullptr : &it->second;
    }

    size_t size() const { return map_.size(); }

    size_t bytes() const {
        return map_.size() * (sizeof(SuffixKey) + sizeof(V) + 32) + order_.size() * sizeof(SuffixKey);
    }

private:
    std::unordered_map<SuffixKey, V, SuffixKeyHash> map_;
    std::deque<SuffixKey> order_;
    size_t capacity_ = 1;
};

struct BucketRef {
    int source = 0;
    int matchLen = 0;
    int rank = 0;
};

struct BucketCount {
    long long hits = 0;
    long long trials = 0;
};

struct PendingPrediction {
    size_t pos = 0;
    std::vector<SuffixKey> keys;
    std::vector<std::pair<llama_token, int>> topk;
};

struct DraftNode {
    llama_token token = -1;
    double score = 0.0;
    std::vector<BucketRef> buckets;
};

struct DraftChoice {
    llama_token token = -1;
    double score = 0.0;
    bool valid = false;
    std::vector<BucketRef> buckets;
};

struct LookaheadRun {
    int mode = 0;
    int topK = 4;
    int emitted = 0;
    long long steps = 0;
    long long batchCalls = 0;
    long long gatedSerialCalls = 0;
    long long rollbacks = 0;
    double minExpected = 0.0;
    int minSuffix = 0;
    long long rowsSpent = 0;
    long long acceptedTotal = 0;
    long long rejectedTotal = 0;
    long long draftsTotal = 0;
    long long predictionsCaptured = 0;
    long long predictionsPublished = 0;
    double msLookup = 0.0;
    double msBatch = 0.0;
    double msLogits = 0.0;
    double msRollback = 0.0;
    double msPrefill = 0.0;
    double msHead = 0.0;
    double msHidden = 0.0;
    double msSetup = 0.0;
    long long prefillTokens = 0;
    bool cancelled = false;
    bool hitEog = false;
    bool sinkFailed = false;
    BoundedTable<ReplayEntry> replayTable;
    BoundedTable<PredictionEntry> predictionTable;
    std::vector<PendingPrediction> pending;
    std::vector<BucketCount> counts;

    void init(int modeIn, int topKIn, int entries) {
        mode = modeIn;
        topK = std::max(1, std::min(topKIn, 16));
        replayTable.reset(static_cast<size_t>(std::max(1, entries)));
        predictionTable.reset(static_cast<size_t>(std::max(1, entries)));
        counts.assign(static_cast<size_t>(2 * (LOOK_SUFFIX + 1) * (topK + 1)), BucketCount{});
    }

    int bucketIndex(const BucketRef & b) const {
        return (b.source * (LOOK_SUFFIX + 1) + b.matchLen) * (topK + 1) + b.rank;
    }

    double rate(const BucketRef & b) const {
        const BucketCount & c = counts[static_cast<size_t>(bucketIndex(b))];
        return static_cast<double>(c.hits + 1) / static_cast<double>(c.trials + 2);
    }

    void record(const BucketRef & b, bool hit) {
        BucketCount & c = counts[static_cast<size_t>(bucketIndex(b))];
        c.trials += 1;
        if (hit) c.hits += 1;
    }
};

struct LookaheadIo {
    JNIEnv * env;
    Session * s;
    jobject sink;
    jmethodID onToken;
    std::string out;
    std::vector<char> piece = std::vector<char>(256);

    bool appendToken(llama_token id) {
        int np = llama_token_to_piece(s->vocab, id, piece.data(), static_cast<int32_t>(piece.size()), 0, true);
        if (np < 0) {
            piece.resize(static_cast<size_t>(-np));
            np = llama_token_to_piece(s->vocab, id, piece.data(), static_cast<int32_t>(piece.size()), 0, true);
        }
        s->last_ids.push_back(id);
        if (np <= 0) return true;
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
        return true;
    }
};

static SuffixKey suffixKey(const std::vector<llama_token> & tail, int len) {
    SuffixKey key;
    key.len = static_cast<uint8_t>(len);
    const size_t start = tail.size() - static_cast<size_t>(len);
    for (int i = 0; i < len; i++) key.tok[static_cast<size_t>(i)] = tail[start + static_cast<size_t>(i)];
    return key;
}

static void buildContextTail(
        const std::vector<llama_token> & committed, const std::vector<llama_token> & path,
        std::vector<llama_token> & tail) {
    tail.clear();
    const size_t want = static_cast<size_t>(LOOK_SUFFIX);
    if (path.size() >= want) {
        tail.assign(path.end() - static_cast<long>(want), path.end());
        return;
    }
    const size_t need = want - path.size();
    const size_t take = std::min(need, committed.size());
    tail.assign(committed.end() - static_cast<long>(take), committed.end());
    tail.insert(tail.end(), path.begin(), path.end());
}

static void putReplayTail(LookaheadRun & run, const std::vector<llama_token> & tail, llama_token next) {
    if (tail.empty()) return;
    for (int len = 1; len <= static_cast<int>(tail.size()); len++) {
        run.replayTable.put(suffixKey(tail, len), ReplayEntry{next, true});
    }
}

static void putReplayPrefix(
        LookaheadRun & run, const std::vector<llama_token> & seq, size_t prefixLen, llama_token next) {
    const int maxLen = std::min(LOOK_SUFFIX, static_cast<int>(prefixLen));
    for (int len = 1; len <= maxLen; len++) {
        SuffixKey key;
        key.len = static_cast<uint8_t>(len);
        const size_t start = prefixLen - static_cast<size_t>(len);
        for (int i = 0; i < len; i++) key.tok[static_cast<size_t>(i)] = seq[start + static_cast<size_t>(i)];
        run.replayTable.put(key, ReplayEntry{next, true});
    }
}

static void initReplayPrompt(LookaheadRun & run, const std::vector<llama_token> & tokens) {
    for (size_t e = 0; e + 1 < tokens.size(); e++) {
        putReplayPrefix(run, tokens, e + 1, tokens[e + 1]);
    }
}

static void buildPrefixKeys(
        const std::vector<llama_token> & seq, size_t prefixLen, std::vector<SuffixKey> & keys) {
    keys.clear();
    const int maxLen = std::min(LOOK_SUFFIX, static_cast<int>(prefixLen));
    for (int len = maxLen; len >= 1; len--) {
        SuffixKey key;
        key.len = static_cast<uint8_t>(len);
        const size_t start = prefixLen - static_cast<size_t>(len);
        for (int i = 0; i < len; i++) key.tok[static_cast<size_t>(i)] = seq[start + static_cast<size_t>(i)];
        keys.push_back(key);
    }
}

static void logPrediction(size_t pos, const std::vector<std::pair<llama_token, int>> & topk) {
    std::string logged;
    for (const auto & item : topk) {
        if (!logged.empty()) logged += ",";
        logged += std::to_string(item.first) + ":" + std::to_string(item.second);
    }
    LOGI("PREDICT pos=%zu topk=%s", pos, logged.c_str());
}

static void addHiddenSnapshot(
        LookaheadIo & io, LookaheadRun & run, const std::vector<llama_token> & seq,
        size_t prefixLen, const std::vector<float> & hidden) {
    if (hidden.empty() || prefixLen == 0) return;
    PendingPrediction pending;
    pending.pos = prefixLen;
    pending.topk = headTopK(io.s, hidden, run.msHead);
    if (pending.topk.empty()) return;
    buildPrefixKeys(seq, prefixLen, pending.keys);
    logPrediction(prefixLen, pending.topk);
    run.pending.push_back(std::move(pending));
    run.predictionsCaptured += 1;
}

static void capturePlainPrediction(Session * s, int row, size_t pos, double & msHead, double & msHidden) {
    std::vector<float> hidden;
    const long long t0 = nowMicros();
    const bool ok = copyHiddenRow(s, row, hidden);
    msHidden += static_cast<double>(nowMicros() - t0) / 1000.0;
    if (!ok) return;
    const auto topk = headTopK(s, hidden, msHead);
    if (!topk.empty()) logPrediction(pos, topk);
}

static void captureHiddenRow(LookaheadIo & io, LookaheadRun & run, int row) {
    if (run.mode == 0 || !io.s->first_pass_enabled) return;
    std::vector<float> hidden;
    const long long t0 = nowMicros();
    const bool ok = copyHiddenRow(io.s, row, hidden);
    run.msHidden += static_cast<double>(nowMicros() - t0) / 1000.0;
    if (ok) addHiddenSnapshot(io, run, io.s->cached, io.s->cached.size(), hidden);
}

static void publishPredictions(LookaheadIo & io, LookaheadRun & run) {
    const size_t committed = io.s->cached.size();
    for (auto it = run.pending.begin(); it != run.pending.end();) {
        if (it->pos >= committed) {
            ++it;
            continue;
        }
        PredictionEntry entry;
        entry.topk = it->topk;
        for (const SuffixKey & key : it->keys) run.predictionTable.put(key, entry);
        run.predictionsPublished += it->keys.size();
        it = run.pending.erase(it);
    }
}

static void addChoice(
        std::map<llama_token, DraftChoice> & choices, llama_token token, double parentScore,
        const LookaheadRun & run, const BucketRef & bucket) {
    const double score = parentScore * run.rate(bucket);
    auto it = choices.find(token);
    if (it == choices.end()) {
        DraftChoice choice;
        choice.token = token;
        choice.score = score;
        choice.valid = true;
        choice.buckets.push_back(bucket);
        choices.emplace(token, choice);
        return;
    }
    it->second.score = std::max(it->second.score, score);
    for (const BucketRef & existing : it->second.buckets) {
        if (existing.source == bucket.source && existing.matchLen == bucket.matchLen && existing.rank == bucket.rank) return;
    }
    it->second.buckets.push_back(bucket);
}

static void addReplayChoices(
        const LookaheadRun & run, const llama_vocab * vocab, const std::vector<llama_token> & tail,
        double parentScore, std::map<llama_token, DraftChoice> & choices) {
    const int maxLen = std::min(LOOK_SUFFIX, static_cast<int>(tail.size()));
    for (int len = maxLen; len >= 1; len--) {
        const ReplayEntry * entry = run.replayTable.get(suffixKey(tail, len));
        if (entry == nullptr || !entry->has) continue;
        if (entry->next >= 0 && !llama_vocab_is_eog(vocab, entry->next)) {
            addChoice(choices, entry->next, parentScore, run, BucketRef{0, len, 0});
        }
        return;
    }
}

static void addPredictionChoices(
        const LookaheadRun & run, const llama_vocab * vocab, const std::vector<llama_token> & tail,
        double parentScore, std::map<llama_token, DraftChoice> & choices) {
    const int maxLen = std::min(LOOK_SUFFIX, static_cast<int>(tail.size()));
    for (int len = maxLen; len >= 1; len--) {
        const PredictionEntry * entry = run.predictionTable.get(suffixKey(tail, len));
        if (entry == nullptr || entry->topk.empty()) continue;
        for (const auto & candidate : entry->topk) {
            if (candidate.first < 0 || llama_vocab_is_eog(vocab, candidate.first)) continue;
            const int rank = std::min(candidate.second, run.topK);
            addChoice(choices, candidate.first, parentScore, run, BucketRef{1, len, rank});
        }
        return;
    }
}

static DraftChoice pickBestChoice(const std::map<llama_token, DraftChoice> & choices) {
    DraftChoice best;
    for (const auto & item : choices) {
        const DraftChoice & choice = item.second;
        if (!best.valid || choice.score > best.score) best = choice;
    }
    return best;
}

static DraftChoice chooseChild(
        const LookaheadRun & run, const llama_vocab * vocab, const std::vector<llama_token> & tail,
        double parentScore) {
    std::map<llama_token, DraftChoice> choices;
    if (run.mode != 1) addReplayChoices(run, vocab, tail, parentScore, choices);
    if (run.mode != 0) addPredictionChoices(run, vocab, tail, parentScore, choices);
    return pickBestChoice(choices);
}

static std::vector<DraftNode> proposeChainAfter(
        LookaheadIo & io, LookaheadRun & run, llama_token anchor, int maxDrafts) {
    std::vector<DraftNode> nodes;
    std::vector<llama_token> path;
    path.push_back(anchor);
    std::vector<llama_token> tail;
    double parentScore = 1.0;
    for (int depth = 0; depth < maxDrafts; depth++) {
        buildContextTail(io.s->cached, path, tail);
        DraftChoice choice = chooseChild(run, io.s->vocab, tail, parentScore);
        if (!choice.valid) break;
        nodes.push_back(DraftNode{choice.token, choice.score, choice.buckets});
        path.push_back(choice.token);
        parentScore = choice.score;
    }
    return nodes;
}

static int decodeDraftBatch(
        Session * s, const std::vector<llama_token> & draft, int n,
        std::vector<llama_token> & predicted, double & msBatch, double & msLogits) {
    common_batch cb(s->ctx);
    for (size_t j = 0; j < draft.size(); j++) {
        cb.add(draft[j], static_cast<llama_pos>(n + static_cast<int>(j)), 0, true);
    }
    const long long batchStart = nowMicros();
    const int rc = llama_process(s->ctx, LLAMA_PROCESS_TYPE_DECODE, cb.get());
    msBatch += static_cast<double>(nowMicros() - batchStart) / 1000.0;
    if (rc != 0) return rc;
    s->last_decode_tokens = static_cast<int>(draft.size());
    predicted.assign(draft.size(), 0);
    const long long logitsStart = nowMicros();
    for (size_t j = 0; j < draft.size(); j++) {
        predicted[j] = argmaxLogits(s->vocab, s->ctx, static_cast<int32_t>(j));
    }
    msLogits += static_cast<double>(nowMicros() - logitsStart) / 1000.0;
    return 0;
}

static bool lookaheadSerialStep(
        LookaheadIo & io, LookaheadRun & run, llama_token greedy, int n, std::string & error) {
    if (greedy < 0) {
        error = "Error: the logits were unavailable.";
        return false;
    }
    if (llama_vocab_is_eog(io.s->vocab, greedy)) {
        run.hitEog = true;
        return true;
    }
    if (!io.appendToken(greedy)) {
        run.sinkFailed = true;
        return true;
    }
    std::vector<llama_token> tail;
    buildContextTail(io.s->cached, {}, tail);
    putReplayTail(run, tail, greedy);
    run.emitted++;
    io.s->cached.push_back(greedy);
    const int rc = decodeTokenAt(io.s, greedy, n, run.msBatch);
    run.rowsSpent++;
    if (rc != 0) {
        error = "Error: the token could not be processed (code " + std::to_string(rc) + ").";
        return false;
    }
    captureHiddenRow(io, run, 0);
    return true;
}

static std::vector<llama_token> nodeTokens(const std::vector<DraftNode> & nodes) {
    std::vector<llama_token> out;
    out.reserve(nodes.size());
    for (const DraftNode & node : nodes) out.push_back(node.token);
    return out;
}

static void recordBucketOutcomes(LookaheadRun & run, const std::vector<DraftNode> & nodes, int accepted, bool mismatch) {
    for (int j = 0; j < accepted; j++) {
        for (const BucketRef & bucket : nodes[static_cast<size_t>(j)].buckets) run.record(bucket, true);
    }
    if (mismatch && accepted < static_cast<int>(nodes.size())) {
        for (const BucketRef & bucket : nodes[static_cast<size_t>(accepted)].buckets) run.record(bucket, false);
    }
}

static void learnAcceptedReplay(
        LookaheadIo & io, LookaheadRun & run, const std::vector<llama_token> & draft, int accepted) {
    std::vector<llama_token> path;
    std::vector<llama_token> tail;
    for (int j = 0; j < accepted; j++) {
        buildContextTail(io.s->cached, path, tail);
        putReplayTail(run, tail, draft[static_cast<size_t>(j)]);
        path.push_back(draft[static_cast<size_t>(j)]);
    }
}

static bool applyVerifiedState(
        LookaheadIo & io, LookaheadRun & run, const std::vector<llama_token> & draft,
        int accepted) {
    learnAcceptedReplay(io, run, draft, accepted);
    std::vector<llama_token> kept(io.s->cached.begin(), io.s->cached.end());
    kept.insert(kept.end(), draft.begin(), draft.begin() + accepted);
    if (accepted < static_cast<int>(draft.size())) {
        run.rollbacks++;
        timedRollback(io.s, kept, run.msRollback, run.msPrefill, run.prefillTokens);
    } else {
        io.s->cached = kept;
    }
    // Row 0 is the already-verified anchor token; drafts are indices 1..draft.size()-1.
    run.acceptedTotal += static_cast<long long>(accepted - 1);
    run.rejectedTotal += static_cast<long long>(draft.size()) - accepted;
    run.rowsSpent += static_cast<long long>(draft.size());
    return true;
}

static void emitVerified(
        LookaheadIo & io, LookaheadRun & run, const std::vector<llama_token> & draft,
        int accepted, int budget) {
    for (int j = 0; j < accepted && run.emitted < budget; j++) {
        if (!io.appendToken(draft[static_cast<size_t>(j)])) {
            run.sinkFailed = true;
            return;
        }
        run.emitted++;
    }
}

static int acceptDraftPrefix(
        const llama_vocab * vocab, const std::vector<llama_token> & draft,
        const std::vector<llama_token> & predicted) {
    int accepted = 1;
    const int drafts = static_cast<int>(draft.size());
    while (accepted < drafts) {
        const llama_token nextPredicted = predicted[static_cast<size_t>(accepted - 1)];
        if (llama_vocab_is_eog(vocab, nextPredicted)) break;
        if (draft[static_cast<size_t>(accepted)] != nextPredicted) break;
        accepted++;
    }
    return accepted;
}

static void captureAcceptedHidden(
        LookaheadIo & io, LookaheadRun & run, int accepted, std::vector<std::vector<float>> & hiddenAccepted) {
    if (run.mode == 0 || !io.s->first_pass_enabled) return;
    hiddenAccepted.resize(static_cast<size_t>(accepted));
    const long long t0 = nowMicros();
    for (int j = 0; j < accepted; j++) copyHiddenRow(io.s, j, hiddenAccepted[static_cast<size_t>(j)]);
    run.msHidden += static_cast<double>(nowMicros() - t0) / 1000.0;
}

static void addAcceptedSnapshots(
        LookaheadIo & io, LookaheadRun & run, int n, int accepted,
        const std::vector<std::vector<float>> & hiddenAccepted) {
    if (run.mode == 0 || !io.s->first_pass_enabled) return;
    for (int j = 0; j < accepted; j++) {
        const auto & hidden = hiddenAccepted[static_cast<size_t>(j)];
        if (!hidden.empty()) addHiddenSnapshot(io, run, io.s->cached, static_cast<size_t>(n + j + 1), hidden);
    }
}

static bool lookaheadOneStep(
        LookaheadIo & io, LookaheadRun & run, int lookaheadRows, int budget,
        llama_token & pending, std::string & error) {
    publishPredictions(io, run);
    if (pending < 0) {
        error = "Error: the logits were unavailable.";
        return false;
    }
    if (llama_vocab_is_eog(io.s->vocab, pending)) {
        run.hitEog = true;
        return true;
    }
    const int n = static_cast<int>(io.s->cached.size());
    const int maxDrafts = std::max(0, std::min(lookaheadRows - 1, budget - run.emitted - 1));
    const long long lookupStart = nowMicros();
    std::vector<DraftNode> nodes = maxDrafts > 0 ? proposeChainAfter(io, run, pending, maxDrafts) : std::vector<DraftNode>{};
    if (!nodes.empty()) {
        bool gated = false;
        if (run.minSuffix > 0) {
            int firstMatchLen = 0;
            for (const BucketRef & b : nodes[0].buckets) firstMatchLen = std::max(firstMatchLen, b.matchLen);
            if (firstMatchLen < run.minSuffix || static_cast<int>(nodes.size()) < run.minSuffix) {
                gated = true;
            }
        }
        if (!gated && run.minExpected > 1.0) {
            double expected = 1.0;
            for (const DraftNode & node : nodes) expected += node.score;
            if (expected < run.minExpected) gated = true;
        }
        if (gated) {
            nodes.clear();
            run.gatedSerialCalls++;
        }
    }
    run.msLookup += static_cast<double>(nowMicros() - lookupStart) / 1000.0;
    run.steps++;

    // Build anchored batch: [pending, draft_1, ..., draft_k]. No separate decode for extra token.
    std::vector<llama_token> draft;
    draft.reserve(1 + nodes.size());
    draft.push_back(pending);
    for (const DraftNode & node : nodes) draft.push_back(node.token);
    run.draftsTotal += static_cast<long long>(nodes.size());

    std::vector<llama_token> predicted;
    run.batchCalls++;
    const int rc = decodeDraftBatch(io.s, draft, n, predicted, run.msBatch, run.msLogits);
    if (rc != 0) {
        error = "Error: the draft batch could not be processed (code " + std::to_string(rc) + ").";
        return false;
    }
    if (io.s->cancel.load()) {
        run.rollbacks++;
        timedRollback(io.s, io.s->cached, run.msRollback, run.msPrefill, run.prefillTokens);
        run.cancelled = true;
        return true;
    }

    const int accepted = acceptDraftPrefix(io.s->vocab, draft, predicted);
    const int draftsAccepted = accepted - 1;
    const llama_token nextPending = predicted[static_cast<size_t>(accepted - 1)];

    std::vector<std::vector<float>> hiddenAccepted;
    captureAcceptedHidden(io, run, accepted, hiddenAccepted);
    applyVerifiedState(io, run, draft, accepted);
    addAcceptedSnapshots(io, run, n, accepted, hiddenAccepted);
    if (!nodes.empty()) {
        recordBucketOutcomes(run, nodes, draftsAccepted, draftsAccepted < static_cast<int>(nodes.size()));
    }
    emitVerified(io, run, draft, accepted, budget);
    pending = nextPending;
    if (llama_vocab_is_eog(io.s->vocab, pending)) {
        run.hitEog = true;
    }
    return true;
}

static bool runLookaheadLoop(
        LookaheadIo & io, LookaheadRun & run, int lookaheadRows, int budget, std::string & error) {
    llama_token pending = argmaxLogits(io.s->vocab, io.s->ctx, -1);
    while (run.emitted < budget && !run.hitEog && !run.sinkFailed) {
        if (io.s->cancel.load()) {
            run.cancelled = true;
            return true;
        }
        if (!lookaheadOneStep(io, run, lookaheadRows, budget, pending, error)) return false;
    }
    return true;
}

static void prepareLookaheadRun(LookaheadRun & run, Session * s) {
    if (s->lookahead_tree) LOGI("LOOKAHEAD tree=1 not implemented; chain path kept");
    run.init(s->lookahead_mode, s->lookahead_top_k, s->lookahead_table_entries);
    if (const char * gateEnv = getenv("GETO_LOOKAHEAD_MIN_EXP")) {
        run.minExpected = std::strtod(gateEnv, nullptr);
    }
    if (const char * sufEnv = getenv("GETO_LOOKAHEAD_MIN_SUFFIX")) {
        run.minSuffix = std::atoi(sufEnv);
    }
    const long long setupStart = nowMicros();
    if (run.mode != 0 && !enableFirstPass(s)) run.mode = run.mode == 1 ? 0 : run.mode;
    run.msSetup = static_cast<double>(nowMicros() - setupStart) / 1000.0;
}

static void seedLookaheadTables(
        LookaheadIo & io, LookaheadRun & run, Session * s, const std::vector<llama_token> & tokens) {
    initReplayPrompt(run, tokens);
    if (run.mode == 0 || !s->first_pass_enabled) return;
    std::vector<float> hidden;
    if (!copyHiddenRow(s, s->last_decode_tokens - 1, hidden)) return;
    addHiddenSnapshot(io, run, s->cached, s->cached.size(), hidden);
}

static void logLookahead(const LookaheadRun & run, int lookaheadRows, double msTotal) {
    const size_t tableBytes = run.replayTable.bytes() + run.predictionTable.bytes();
    LOGI("LOOKAHEAD rows=%d mode=%d k=%d gate=%.2f steps=%lld batchCalls=%lld gatedSerial=%lld rollbacks=%lld committed=%d drafts=%lld accepted=%lld rejected=%lld "
         "rowsSpent=%lld prefillTokens=%lld msLookup=%.1f msBatch=%.1f msLogits=%.1f msRollback=%.1f "
         "msPrefill=%.1f msHead=%.1f msHidden=%.1f msSetup=%.1f msTotal=%.1f entries=%zu tableBytes=%zu "
         "predictions=%lld published=%lld",
         lookaheadRows, run.mode, run.topK, run.minExpected, run.steps, run.batchCalls, run.gatedSerialCalls, run.rollbacks, run.emitted, run.draftsTotal, run.acceptedTotal,
         run.rejectedTotal, run.rowsSpent, run.prefillTokens, run.msLookup, run.msBatch, run.msLogits,
         run.msRollback, run.msPrefill, run.msHead, run.msHidden, run.msSetup, msTotal,
         run.replayTable.size() + run.predictionTable.size(), tableBytes,
         run.predictionsCaptured, run.predictionsPublished);
}

static void finishLookahead(Session * s, const LookaheadRun & run, int lookaheadRows, int budget, long long wallStart) {
    s->last_generated_tokens = run.emitted;
    s->last_truncated = run.emitted >= budget && !run.hitEog && !run.cancelled;
    logLookahead(run, lookaheadRows, static_cast<double>(nowMicros() - wallStart) / 1000.0);
}

static jstring generate_lookahead(
        JNIEnv * env, Session * s, const std::vector<llama_token> & tokens, int budget, jobject sink) {
    const int lookaheadRows = s->lookahead_rows;
    LookaheadRun run;
    prepareLookaheadRun(run, s);
    bool decodedAny = false;
    const int prefillRc = prefillPrompt(s, tokens, run.msPrefill, decodedAny);
    if (prefillRc != 0) {
        return clearAndError(env, s, "Error: the prompt could not be processed (code " + std::to_string(prefillRc) + ").");
    }
    LookaheadIo io{
        env, s, sink, env->GetMethodID(env->GetObjectClass(sink), "onToken", "(Ljava/lang/String;)V"),
        std::string(), std::vector<char>(256)};
    seedLookaheadTables(io, run, s, tokens);
    const long long wallStart = nowMicros();
    std::string error;
    if (!runLookaheadLoop(io, run, lookaheadRows, budget, error)) return clearAndError(env, s, error);
    finishLookahead(s, run, lookaheadRows, budget, wallStart);
    return toJava(env, io.out);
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
        s->last_ids.push_back(id);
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
    s->last_generated_tokens = emitted;
    s->last_truncated = emitted >= budget;
    LOGI("spec tokens=%d drafted=%lld accepted=%lld steps=%lld ms draft=%lld verify=%lld process=%lld accept=%lld",
         emitted, s->spec_drafted, s->spec_accepted, s->spec_steps,
         t_draft / 1000, t_verify / 1000, t_process / 1000, t_accept / 1000);
    return toJava(env, out);
}

extern "C" JNIEXPORT jstring JNICALL
Java_io_github_mrjones123_geto_llm_NativeLlama_nativeGenerate(
        JNIEnv * env, jobject /*thiz*/, jlong handle, jstring prompt, jint maxTokens, jobject sink,
        jboolean greedy, jint lookaheadRows, jint lookaheadMode, jint lookaheadTopK,
        jint lookaheadTableEntries, jboolean lookaheadTree, jboolean capturePredictions) {
    auto * s = reinterpret_cast<Session *>(handle);
    if (s == nullptr || s->ctx == nullptr) return toJava(env, "Error: no model is loaded.");
    std::lock_guard<std::mutex> lock(s->mu);
    s->cancel.store(false);
    s->greedy = greedy == JNI_TRUE;
    s->lookahead_rows = lookaheadRows;
    s->lookahead_mode = lookaheadMode;
    s->lookahead_top_k = std::max(1, static_cast<int>(lookaheadTopK));
    s->lookahead_table_entries = std::max(1, static_cast<int>(lookaheadTableEntries));
    s->lookahead_tree = lookaheadTree == JNI_TRUE;
    s->capture_predictions = capturePredictions == JNI_TRUE;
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
    s->last_prompt_ids = tokens;
    s->last_ids.clear();
    s->last_prompt_tokens = n;
    s->last_context_tokens = nCtx;
    s->last_output_budget = budget;
    s->last_generated_tokens = 0;
    s->last_truncated = false;
    s->last_context_limited = (nCtx - n) < maxTokens;
    try {
    if (s->spec) {
        return generate_speculative(env, s, tokens, budget, sink);
    }
    if (s->lookahead_rows > 1) {
        return generate_lookahead(env, s, tokens, budget, sink);
    }
    bool captureActive = false;
    double captureHeadMs = 0.0;
    double captureHiddenMs = 0.0;
    if (s->capture_predictions && !s->spec) captureActive = enableFirstPass(s);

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
    bool decodedAny = false;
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
        s->last_decode_tokens = static_cast<int>(chunk);
        decodedAny = true;
        i += chunk;
    }
    s->cached = tokens;
    if (!decodedAny && !tokens.empty()) {
        const int rc = ensurePlainPromptLogits(s, tokens);
        if (rc != 0) {
            llama_memory_clear(llama_get_memory(s->ctx), true);
            s->cached.clear();
            return toJava(env, "Error: the prompt could not be processed (code " +
                                   std::to_string(rc) + ").");
        }
    }
    if (captureActive && s->last_decode_tokens > 0) {
        capturePlainPrediction(s, s->last_decode_tokens - 1, s->cached.size(),
                               captureHeadMs, captureHiddenMs);
    }

    jclass sinkClass = env->GetObjectClass(sink);
    jmethodID onToken = env->GetMethodID(sinkClass, "onToken", "(Ljava/lang/String;)V");
    std::string out;
    std::vector<char> piece(256);
    int generatedCount = 0;
    bool sawEog = false;
    bool wasCancelled = false;
    for (int generated = 0; generated < budget; generated++) {
        if (s->cancel.load()) {
            wasCancelled = true;
            break;
        }
        llama_token id = s->greedy ? argmaxLogits(s->vocab, s->ctx, -1)
                                  : llama_sampler_sample(s->sampler, s->ctx, -1);
        if (id < 0) break;
        if (llama_vocab_is_eog(s->vocab, id)) {
            sawEog = true;
            break;
        }
        if (!s->greedy) llama_sampler_accept(s->sampler, id);
        s->last_ids.push_back(id);
        generatedCount++;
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
        s->last_decode_tokens = 1;
        if (captureActive) {
            capturePlainPrediction(s, 0, s->cached.size(), captureHeadMs, captureHiddenMs);
        }
    }
    if (captureActive) {
        LOGI("CAPTURE mode=capture-only committed=%d msHead=%.1f msHidden=%.1f msSetup=%.1f",
             generatedCount, captureHeadMs, captureHiddenMs, s->first_pass_setup_ms);
    }
    s->last_generated_tokens = generatedCount;
    s->last_truncated = generatedCount >= budget && !sawEog && !wasCancelled;
    return toJava(env, out);
    } catch (const std::exception & e) {
        LOGE("nativeGenerate exception: %s", e.what());
        llama_memory_clear(llama_get_memory(s->ctx), true);
        s->cached.clear();
        return toJava(env, std::string("Error: ") + e.what());
    } catch (...) {
        LOGE("nativeGenerate unknown native exception");
        llama_memory_clear(llama_get_memory(s->ctx), true);
        s->cached.clear();
        return toJava(env, "Error: native inference failed.");
    }
}

static jintArray toJIntArray(JNIEnv * env, const std::vector<llama_token> & ids) {
    jintArray arr = env->NewIntArray(static_cast<jsize>(ids.size()));
    if (arr == nullptr) return nullptr;
    std::vector<jint> values(ids.begin(), ids.end());
    env->SetIntArrayRegion(arr, 0, static_cast<jsize>(values.size()), values.data());
    return arr;
}

extern "C" JNIEXPORT jintArray JNICALL
Java_io_github_mrjones123_geto_llm_NativeLlama_nativeLastTokenIds(
        JNIEnv * env, jobject /*thiz*/, jlong handle) {
    auto * s = reinterpret_cast<Session *>(handle);
    if (s == nullptr) return toJIntArray(env, {});
    std::lock_guard<std::mutex> lock(s->mu);
    return toJIntArray(env, s->last_ids);
}

extern "C" JNIEXPORT jintArray JNICALL
Java_io_github_mrjones123_geto_llm_NativeLlama_nativeLastPromptIds(
        JNIEnv * env, jobject /*thiz*/, jlong handle) {
    auto * s = reinterpret_cast<Session *>(handle);
    if (s == nullptr) return toJIntArray(env, {});
    std::lock_guard<std::mutex> lock(s->mu);
    return toJIntArray(env, s->last_prompt_ids);
}

extern "C" JNIEXPORT jlongArray JNICALL
Java_io_github_mrjones123_geto_llm_NativeLlama_nativeLastGeneration(
        JNIEnv * env, jobject /*thiz*/, jlong handle) {
    auto * s = reinterpret_cast<Session *>(handle);
    jlong values[5] = {0, 0, 0, 0, 0};
    if (s != nullptr) {
        std::lock_guard<std::mutex> lock(s->mu);
        values[0] = s->last_prompt_tokens;
        values[1] = s->last_context_tokens;
        values[2] = s->last_output_budget;
        values[3] = s->last_generated_tokens;
        values[4] = (s->last_truncated ? 1 : 0) | (s->last_context_limited ? 2 : 0);
    }
    jlongArray arr = env->NewLongArray(5);
    if (arr != nullptr) env->SetLongArrayRegion(arr, 0, 5, values);
    return arr;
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

extern "C" JNIEXPORT jstring JNICALL
Java_io_github_mrjones123_geto_llm_NativeLlama_nativeRowScalingProbe(
        JNIEnv * env, jobject /*thiz*/, jlong handle, jstring promptStr, jstring widthsCsv, jint repeats) {
    auto * s = reinterpret_cast<Session *>(handle);
    if (s == nullptr || s->ctx == nullptr) return toJava(env, "Error: no model is loaded.");
    std::lock_guard<std::mutex> lock(s->mu);
    const int nCtx = static_cast<int>(llama_n_ctx(s->ctx));
    const std::string text = fromJava(env, promptStr);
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
    if (n <= 0) return toJava(env, "Error: tokenize failed");
    tokens.resize(static_cast<size_t>(n));
    if (n + 64 >= nCtx) return toJava(env, "Error: prompt too long for rowScalingProbe");

    double msPrefill = 0.0;
    bool decodedAny = false;
    llama_memory_clear(llama_get_memory(s->ctx), true);
    s->cached.clear();
    if (prefillPrompt(s, tokens, msPrefill, decodedAny) != 0) {
        return toJava(env, "Error: prefill failed");
    }
    const llama_token anchor = argmaxLogits(s->vocab, s->ctx, -1);

    std::vector<int> widths;
    {
        const std::string csv = fromJava(env, widthsCsv);
        size_t pos = 0;
        while (pos < csv.size()) {
            size_t comma = csv.find(',', pos);
            std::string part = comma == std::string::npos ? csv.substr(pos) : csv.substr(pos, comma - pos);
            int w = std::atoi(part.c_str());
            if (w >= 1 && w <= s->n_batch && n + w < nCtx) widths.push_back(w);
            if (comma == std::string::npos) break;
            pos = comma + 1;
        }
    }
    if (widths.empty()) widths = {1, 2, 4, 5, 8, 16, 32};
    const int reps = std::max(1, static_cast<int>(repeats));
    const int nVocab = llama_vocab_n_tokens(s->vocab);

    auto top2Of = [&](int32_t row, llama_token & t1, llama_token & t2, float & margin) {
        const float * lg = llama_get_logits_ith(s->ctx, row);
        t1 = -1; t2 = -1; margin = 0.0f;
        if (lg == nullptr) return;
        float v1 = -INFINITY, v2 = -INFINITY;
        for (int i = 0; i < nVocab; i++) {
            float v = lg[i];
            if (v > v1) { v2 = v1; t2 = t1; v1 = v; t1 = i; }
            else if (v > v2) { v2 = v; t2 = i; }
        }
        margin = v1 - v2;
    };

    common_json report = common_json::object();
    report["promptTokens"] = n;
    report["prefillMs"] = msPrefill;
    report["anchor"] = anchor;
    common_json rows = common_json::array();

    for (int w : widths) {
        std::vector<llama_token> batchToks;
        batchToks.reserve(static_cast<size_t>(w));
        batchToks.push_back(anchor);
        for (int j = 1; j < w; j++) {
            batchToks.push_back(tokens[static_cast<size_t>((j - 1) % n)]);
        }
        for (int r = 0; r < reps; r++) {
            common_batch cb(s->ctx);
            for (int j = 0; j < w; j++) {
                cb.add(batchToks[static_cast<size_t>(j)], static_cast<llama_pos>(n + j), 0, true);
            }
            const long long t0 = nowMicros();
            const int rc = llama_process(s->ctx, LLAMA_PROCESS_TYPE_DECODE, cb.get());
            const double msBatch = static_cast<double>(nowMicros() - t0) / 1000.0;
            llama_token t1 = -1, t2 = -1;
            float margin = 0.0f;
            if (rc == 0) top2Of(0, t1, t2, margin);
            const long long rb0 = nowMicros();
            double dummyPrefill = 0.0;
            long long dummyToks = 0;
            restoreKv(s, tokens, dummyPrefill, dummyToks);
            const double msRollback = static_cast<double>(nowMicros() - rb0) / 1000.0;
            LOGI("ROWSCALE pt=%d width=%d rep=%d rc=%d msBatch=%.2f msPerRow=%.2f msRollback=%.2f top1=%d top2=%d margin=%.5f",
                 n, w, r, rc, msBatch, msBatch / static_cast<double>(w), msRollback, t1, t2, margin);
            common_json item = common_json::object();
            item["width"] = w;
            item["rep"] = r;
            item["rc"] = rc;
            item["msBatch"] = msBatch;
            item["msPerRow"] = msBatch / static_cast<double>(w);
            item["msRollback"] = msRollback;
            item["top1"] = t1;
            item["top2"] = t2;
            item["margin"] = margin;
            rows.push_back(item);
        }
    }
    report["rows"] = rows;
    return toJava(env, report.dump());
}
