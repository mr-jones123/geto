#include <jni.h>
#include <android/log.h>
#include <algorithm>
#include <cmath>
#include <cstdlib>
#include <cstring>
#include <mutex>
#include <string>
#include <vector>

#include "llama.h"
#include "ggml.h"
#include "ggml-backend.h"
#include "common.h"

#define SLOGI(...) __android_log_print(ANDROID_LOG_INFO, "GetoSpotlight", __VA_ARGS__)
#define SLOGE(...) __android_log_print(ANDROID_LOG_ERROR, "GetoSpotlight", __VA_ARGS__)

namespace {

std::string jniStr(JNIEnv * env, jstring s) {
    if (s == nullptr) return "";
    const char * p = env->GetStringUTFChars(s, nullptr);
    std::string out(p ? p : "");
    if (p) env->ReleaseStringUTFChars(s, p);
    return out;
}

std::string modelMeta(const llama_model * model, const char * key) {
    char buf[256];
    int n = llama_model_meta_val_str(model, key, buf, sizeof(buf));
    return n > 0 ? std::string(buf, static_cast<size_t>(std::min<int>(n, sizeof(buf) - 1))) : "";
}

struct SpotlightSession {
    llama_model * model = nullptr;
    llama_context * ctx = nullptr;
    const llama_vocab * vocab = nullptr;
    int nLayer = 0;
    int nHead = 0;
    int nHeadKv = 0;
    int headDim = 0;
    int nBatch = 512;
    std::vector<int> readLayers;
    std::mutex mu;
    bool capturingPrefix = false;
    bool capturingSuffix = false;
    std::vector<std::vector<float>> prefixK;
    std::vector<std::vector<float>> suffixQ;
    std::vector<std::vector<float>> suffixK;
};

int readLayerSlot(const SpotlightSession * s, int layer) {
    for (size_t i = 0; i < s->readLayers.size(); i++) {
        if (s->readLayers[i] == layer) return static_cast<int>(i);
    }
    return -1;
}

bool parseTensorTag(const char * name, bool & isQ, int & layer) {
    if (name == nullptr) return false;
    if (std::strncmp(name, "Qcur-", 5) == 0) {
        isQ = true;
    } else if (std::strncmp(name, "Kcur-", 5) == 0) {
        isQ = false;
    } else {
        return false;
    }
    const char * p = name + 5;
    if (*p == '\0') return false;
    char * end = nullptr;
    const long val = std::strtol(p, &end, 10);
    if (end == p || *end != '\0') return false;
    layer = static_cast<int>(val);
    return true;
}

bool spotlightEvalCb(struct ggml_tensor * t, bool ask, void * userData) {
    auto * s = static_cast<SpotlightSession *>(userData);
    if (s == nullptr || (!s->capturingPrefix && !s->capturingSuffix)) return false;

    bool isQ = false;
    int layer = -1;
    if (!parseTensorTag(t->name, isQ, layer)) return false;
    const int li = readLayerSlot(s, layer);
    if (li < 0) return false;

    const int expectedHeads = isQ ? s->nHead : s->nHeadKv;
    if (t->ne[0] != s->headDim || t->ne[1] != expectedHeads || t->ne[2] <= 0) return false;
    if (s->capturingPrefix && isQ) return false;
    if (ask) return true;

    static int loggedCount = 0;
    if (loggedCount < 6) {
        loggedCount++;
        SLOGI("cap %s type=%d ne=[%lld,%lld,%lld] nb=[%zu,%zu,%zu] contig=%d",
              t->name, static_cast<int>(t->type),
              (long long) t->ne[0], (long long) t->ne[1], (long long) t->ne[2],
              t->nb[0], t->nb[1], t->nb[2], ggml_is_contiguous(t) ? 1 : 0);
    }

    const size_t n0 = static_cast<size_t>(t->ne[0]);
    const size_t n1 = static_cast<size_t>(t->ne[1]);
    const size_t n2 = static_cast<size_t>(t->ne[2]);
    const size_t nElem = n0 * n1 * n2;
    std::vector<float> tmp(nElem);

    if (ggml_is_contiguous(t)) {
        if (t->type == GGML_TYPE_F32) {
            ggml_backend_tensor_get(t, tmp.data(), 0, nElem * sizeof(float));
        } else if (t->type == GGML_TYPE_F16) {
            std::vector<ggml_fp16_t> hbuf(nElem);
            ggml_backend_tensor_get(t, hbuf.data(), 0, nElem * sizeof(ggml_fp16_t));
            for (size_t i = 0; i < nElem; i++) tmp[i] = ggml_fp16_to_fp32(hbuf[i]);
        } else {
            return true;
        }
    } else {
        const size_t rowBytes = n0 * ggml_type_size(t->type);
        std::vector<ggml_fp16_t> hrow(t->type == GGML_TYPE_F16 ? n0 : 0);
        for (size_t i2 = 0; i2 < n2; i2++) {
            for (size_t i1 = 0; i1 < n1; i1++) {
                const size_t srcOff = i2 * t->nb[2] + i1 * t->nb[1];
                float * dstRow = tmp.data() + (i2 * n1 + i1) * n0;
                if (t->type == GGML_TYPE_F32) {
                    ggml_backend_tensor_get(t, dstRow, srcOff, rowBytes);
                } else if (t->type == GGML_TYPE_F16) {
                    ggml_backend_tensor_get(t, hrow.data(), srcOff, rowBytes);
                    for (size_t i0 = 0; i0 < n0; i0++) dstRow[i0] = ggml_fp16_to_fp32(hrow[i0]);
                }
            }
        }
    }

    auto & dst = s->capturingPrefix
        ? s->prefixK[static_cast<size_t>(li)]
        : (isQ ? s->suffixQ[static_cast<size_t>(li)] : s->suffixK[static_cast<size_t>(li)]);
    dst.insert(dst.end(), tmp.begin(), tmp.end());
    return true;
}

std::vector<llama_token> tokenizeText(const llama_vocab * vocab, const std::string & text, bool addSpecial) {
    std::vector<llama_token> toks(text.size() + 32);
    for (int attempt = 0; attempt < 2; attempt++) {
        int n = llama_tokenize(
            vocab, text.c_str(), static_cast<int32_t>(text.size()),
            toks.data(), static_cast<int32_t>(toks.size()), addSpecial, true);
        if (n >= 0) {
            toks.resize(static_cast<size_t>(n));
            return toks;
        }
        toks.resize(static_cast<size_t>(-n));
    }
    return {};
}

void scoreHeadForCue(
        const float * pK, const float * sQ, const float * sK,
        int nPrefix, int nCue, int nH, int nKv, int d, int h,
        double scale, std::vector<double> & logits, std::vector<float> & acc) {
    const int kvh = h / std::max(1, nH / std::max(1, nKv));
    for (int c = 0; c < nCue; c++) {
        const float * qPtr = sQ + (static_cast<size_t>(c) * nH + h) * d;
        const int validLen = nPrefix + c + 1;
        double maxL = -1e30;
        for (int t = 0; t < validLen; t++) {
            const float * kPtr = (t < nPrefix)
                ? (pK + (static_cast<size_t>(t) * nKv + kvh) * d)
                : (sK + (static_cast<size_t>(t - nPrefix) * nKv + kvh) * d);
            double dot = 0.0;
            for (int i = 0; i < d; i++) dot += static_cast<double>(qPtr[i]) * static_cast<double>(kPtr[i]);
            const double val = dot * scale;
            logits[static_cast<size_t>(t)] = val;
            if (val > maxL) maxL = val;
        }
        double sumExp = 0.0;
        for (int t = 0; t < validLen; t++) {
            const double e = std::exp(logits[static_cast<size_t>(t)] - maxL);
            logits[static_cast<size_t>(t)] = e;
            sumExp += e;
        }
        if (sumExp <= 0.0) continue;
        const double inv = 1.0 / (sumExp * static_cast<double>(nCue));
        for (int t = 0; t < nPrefix; t++) {
            acc[static_cast<size_t>(t)] += static_cast<float>(logits[static_cast<size_t>(t)] * inv);
        }
    }
}

std::vector<std::vector<float>> computeCueAttention(const SpotlightSession * s, int nPrefix, int nCue) {
    const int nL = static_cast<int>(s->readLayers.size());
    const int nH = s->nHead;
    const int nKv = s->nHeadKv;
    const int d = s->headDim;
    const double scale = 1.0 / std::sqrt(static_cast<double>(d));

    std::vector<std::vector<float>> out(static_cast<size_t>(nL * nH), std::vector<float>(static_cast<size_t>(nPrefix), 0.0f));
    std::vector<double> logits(static_cast<size_t>(nPrefix + nCue));

    for (int li = 0; li < nL; li++) {
        const auto & pK = s->prefixK[static_cast<size_t>(li)];
        const auto & sQ = s->suffixQ[static_cast<size_t>(li)];
        const auto & sK = s->suffixK[static_cast<size_t>(li)];
        const bool ok = static_cast<int>(pK.size()) >= nPrefix * nKv * d
            && static_cast<int>(sQ.size()) >= nCue * nH * d
            && static_cast<int>(sK.size()) >= nCue * nKv * d;
        if (!ok) continue;
        for (int h = 0; h < nH; h++) {
            scoreHeadForCue(
                pK.data(), sQ.data(), sK.data(),
                nPrefix, nCue, nH, nKv, d, h,
                scale, logits, out[static_cast<size_t>(li * nH + h)]);
        }
    }
    return out;
}

std::vector<int> pickReadLayers(const llama_model * model, int nLayer) {
    const int fullInterval = std::atoi(modelMeta(model, "qwen35.attention.full_attention_interval").c_str());
    const std::string arch = modelMeta(model, "general.architecture");
    std::vector<int> layers;
    if (arch.find("qwen35") != std::string::npos || fullInterval == 4) {
        const int interval = fullInterval > 0 ? fullInterval : 4;
        const int stopLayer = std::max(interval, nLayer / 2);
        for (int il = interval - 1; il < stopLayer; il += interval) layers.push_back(il);
    } else {
        layers = {std::max(0, nLayer / 3), std::max(0, (nLayer * 2) / 5), std::max(0, nLayer / 2)};
    }
    return layers;
}

std::vector<float> poolLineScores(const std::vector<float> & tokenScore, const std::vector<int> & tokenToLine, int docStart, int numLines) {
    std::vector<std::vector<float>> buckets(static_cast<size_t>(numLines));
    for (int t = docStart; t < static_cast<int>(tokenScore.size()); t++) {
        const int ln = tokenToLine[static_cast<size_t>(t)];
        if (ln >= 0 && ln < numLines) buckets[static_cast<size_t>(ln)].push_back(tokenScore[static_cast<size_t>(t)]);
    }
    std::vector<float> scores(static_cast<size_t>(numLines), 0.0f);
    float maxScore = 0.0f;
    for (int ln = 0; ln < numLines; ln++) {
        auto & v = buckets[static_cast<size_t>(ln)];
        if (v.empty()) continue;
        std::sort(v.begin(), v.end(), std::greater<float>());
        const int k = std::min(3, static_cast<int>(v.size()));
        float sum = 0.0f;
        for (int i = 0; i < k; i++) sum += v[static_cast<size_t>(i)];
        scores[static_cast<size_t>(ln)] = sum / static_cast<float>(k);
        if (scores[static_cast<size_t>(ln)] > maxScore) maxScore = scores[static_cast<size_t>(ln)];
    }
    if (maxScore > 0.0f) {
        for (float & sc : scores) sc /= maxScore;
    }
    return scores;
}

} // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_io_github_mrjones123_geto_llm_NativeSpotlight_nativeLoad(
        JNIEnv * env, jobject /*thiz*/, jstring path, jint nCtx, jint nThreads) {
    static std::once_flag once;
    std::call_once(once, []() { llama_backend_init(); });

    const std::string file = jniStr(env, path);
    llama_model_params mp = llama_model_default_params();
    mp.n_gpu_layers = 0;
    llama_model * model = llama_model_load_from_file(file.c_str(), mp);
    if (model == nullptr) {
        SLOGE("could not load model from %s", file.c_str());
        return 0;
    }

    auto * s = new SpotlightSession();
    s->model = model;
    s->vocab = llama_model_get_vocab(model);
    s->nLayer = llama_model_n_layer(model);
    s->nHead = llama_model_n_head(model);
    s->nHeadKv = llama_model_n_head_kv(model);
    const std::string arch = modelMeta(model, "general.architecture");
    const std::string keyLenKey = arch + ".attention.key_length";
    const int metaKeyLen = std::atoi(modelMeta(model, keyLenKey.c_str()).c_str());
    s->headDim = metaKeyLen > 0 ? metaKeyLen : (llama_model_n_embd(model) / std::max(1, s->nHead));
    s->readLayers = pickReadLayers(model, s->nLayer);
    s->prefixK.resize(s->readLayers.size());
    s->suffixQ.resize(s->readLayers.size());
    s->suffixK.resize(s->readLayers.size());

    llama_context_params cp = llama_context_default_params();
    const uint32_t seqCtx = nCtx > 0 ? static_cast<uint32_t>(nCtx) : 8192u;
    cp.n_ctx = seqCtx * 2u;
    cp.n_batch = 512;
    cp.n_ubatch = 512;
    cp.n_seq_max = 2;
    cp.n_threads = nThreads > 0 ? nThreads : 4;
    cp.n_threads_batch = cp.n_threads;
    cp.cb_eval = spotlightEvalCb;
    cp.cb_eval_user_data = s;

    s->ctx = llama_init_from_model(model, cp);
    if (s->ctx == nullptr) {
        SLOGE("could not create context");
        llama_model_free(model);
        delete s;
        return 0;
    }
    SLOGI("loaded %s (layers=%d heads=%d/%d d=%d readLayers=%zu ctx=%u)",
          file.c_str(), s->nLayer, s->nHead, s->nHeadKv, s->headDim, s->readLayers.size(), cp.n_ctx);
    return reinterpret_cast<jlong>(s);
}

extern "C" JNIEXPORT void JNICALL
Java_io_github_mrjones123_geto_llm_NativeSpotlight_nativeFree(
        JNIEnv * /*env*/, jobject /*thiz*/, jlong handle) {
    auto * s = reinterpret_cast<SpotlightSession *>(handle);
    if (s == nullptr) return;
    if (s->ctx != nullptr) llama_free(s->ctx);
    if (s->model != nullptr) llama_model_free(s->model);
    delete s;
}

extern "C" JNIEXPORT jfloatArray JNICALL
Java_io_github_mrjones123_geto_llm_NativeSpotlight_nativeScoreLines(
        JNIEnv * env, jobject /*thiz*/, jlong handle, jstring documentStr, jobjectArray cuesArr) {
    auto * s = reinterpret_cast<SpotlightSession *>(handle);
    if (s == nullptr || s->ctx == nullptr) return env->NewFloatArray(0);

    std::lock_guard<std::mutex> lock(s->mu);
    const std::string doc = jniStr(env, documentStr);
    std::vector<std::string> cues;
    if (cuesArr != nullptr) {
        const int nCues = env->GetArrayLength(cuesArr);
        for (int i = 0; i < nCues; i++) {
            auto * js = static_cast<jstring>(env->GetObjectArrayElement(cuesArr, i));
            cues.push_back(jniStr(env, js));
            env->DeleteLocalRef(js);
        }
    }
    if (cues.empty()) cues.push_back("important requirements, decisions, tools, and errors");

    int numLines = 1;
    for (char ch : doc) if (ch == '\n') numLines++;

    const auto headerToks = tokenizeText(s->vocab, "Document:\n", true);
    const auto docToks = tokenizeText(s->vocab, doc, false);
    const int reserveSuffix = 128;
    const int maxSeqCtx = static_cast<int>(llama_n_ctx(s->ctx)) / 2;
    const int maxDocToks = std::max(1, maxSeqCtx - static_cast<int>(headerToks.size()) - reserveSuffix);
    const int useDocToks = std::min(static_cast<int>(docToks.size()), maxDocToks);

    std::vector<llama_token> prefixToks(headerToks.begin(), headerToks.end());
    prefixToks.insert(prefixToks.end(), docToks.begin(), docToks.begin() + useDocToks);
    const int nPrefix = static_cast<int>(prefixToks.size());
    const int docStart = static_cast<int>(headerToks.size());

    std::vector<int> tokenToLine(static_cast<size_t>(nPrefix), -1);
    int curLine = 0;
    char pieceBuf[256];
    for (int i = 0; i < useDocToks; i++) {
        tokenToLine[static_cast<size_t>(docStart + i)] = std::min(curLine, numLines - 1);
        const int len = llama_token_to_piece(s->vocab, docToks[static_cast<size_t>(i)], pieceBuf, sizeof(pieceBuf), 0, false);
        for (int j = 0; j < len; j++) if (pieceBuf[j] == '\n') curLine++;
    }

    llama_memory_t mem = llama_get_memory(s->ctx);
    llama_memory_clear(mem, true);
    for (auto & v : s->prefixK) v.clear();
    s->capturingPrefix = true;
    s->capturingSuffix = false;

    for (int off = 0; off < nPrefix; off += s->nBatch) {
        const int chunk = std::min(s->nBatch, nPrefix - off);
        common_batch cb(s->ctx);
        for (int i = 0; i < chunk; i++) {
            cb.add(prefixToks[static_cast<size_t>(off + i)], static_cast<llama_pos>(off + i), 0, false);
        }
        if (llama_process(s->ctx, LLAMA_PROCESS_TYPE_DECODE, cb.get()) != 0) {
            s->capturingPrefix = false;
            SLOGE("prefix prefill failed at off=%d", off);
            return env->NewFloatArray(numLines);
        }
    }
    s->capturingPrefix = false;

    auto runCue = [&](const std::string & cueText) -> std::vector<std::vector<float>> {
        const auto cueToks = tokenizeText(s->vocab, "\n\nQuery: " + cueText + "\nRelevant lines:", false);
        const int nCue = std::min(static_cast<int>(cueToks.size()), reserveSuffix);
        if (nCue <= 0) return {};

        llama_memory_seq_rm(mem, 1, -1, -1);
        llama_memory_seq_cp(mem, 0, 1, -1, -1);
        for (auto & v : s->suffixQ) v.clear();
        for (auto & v : s->suffixK) v.clear();
        s->capturingSuffix = true;

        common_batch cb(s->ctx);
        for (int i = 0; i < nCue; i++) {
            cb.add(cueToks[static_cast<size_t>(i)], static_cast<llama_pos>(nPrefix + i), 1, false);
        }
        const int rc = llama_process(s->ctx, LLAMA_PROCESS_TYPE_DECODE, cb.get());
        s->capturingSuffix = false;
        if (rc != 0) {
            SLOGE("suffix decode failed rc=%d", rc);
            return {};
        }
        return computeCueAttention(s, nPrefix, nCue);
    };

    const auto neutralAttn = runCue("general overview of the document");
    const size_t nLH = neutralAttn.size();
    std::vector<float> tokenScore(static_cast<size_t>(nPrefix), 0.0f);

    for (const auto & cue : cues) {
        const auto cueAttn = runCue(cue);
        if (cueAttn.size() != nLH || nLH == 0) continue;
        for (int t = docStart; t < nPrefix; t++) {
            double sum = 0.0;
            for (size_t lh = 0; lh < nLH; lh++) {
                const float diff = cueAttn[lh][static_cast<size_t>(t)] - neutralAttn[lh][static_cast<size_t>(t)];
                if (diff > 0.0f) sum += static_cast<double>(diff);
            }
            const float avg = static_cast<float>(sum / static_cast<double>(nLH));
            if (avg > tokenScore[static_cast<size_t>(t)]) tokenScore[static_cast<size_t>(t)] = avg;
        }
    }

    const auto lineScores = poolLineScores(tokenScore, tokenToLine, docStart, numLines);
    jfloatArray result = env->NewFloatArray(numLines);
    env->SetFloatArrayRegion(result, 0, numLines, lineScores.data());
    return result;
}
