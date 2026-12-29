package io.github.mrjones123.geto

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.mrjones123.geto.agent.Message
import io.github.mrjones123.geto.agent.Role
import io.github.mrjones123.geto.agent.SpotlightCompactor
import io.github.mrjones123.geto.llm.NativeLlama
import io.github.mrjones123.geto.llm.NativeSpotlight
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.ln

/**
 * On-device compaction benchmark over 20 cases (14 coding-agent + 6 multi-turn Geto memory).
 * Compares head_tail, bm25, NativeSpotlight (Qwen3.5-0.8B Q4_K_M), and optional generative summary.
 *
 * Run via:
 *   am instrument -w -e class io.github.mrjones123.geto.SpotlightBenchTest \
 *     -e spotlight /data/data/io.github.mrjones123.geto/files/models/Qwen3.5-0.8B-Q4_K_M.gguf \
 *     [-e mainModel /data/data/io.github.mrjones123.geto/files/models/Nanbeige4.3-3B-Q4_K_M.gguf] \
 *     [-e device HTP0] [-e budget 250] \
 *     io.github.mrjones123.geto.test/androidx.test.runner.AndroidJUnitRunner
 */
@RunWith(AndroidJUnit4::class)
class SpotlightBenchTest {
    private data class EvalCase(
        val id: String,
        val category: String,
        val semantic: Boolean,
        val query: String,
        val lines: List<String>,
        val targets: Set<Int>,
    )

    private data class MethodMetrics(
        val auc: Double,
        val top5Hit: Double,
        val recall5: Double,
        val foldRecall: Double,
        val compressionPct: Double,
        val latencyMs: Double,
    )

    @Test
    fun runOnDeviceCompactionBenchmark(): Unit = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        val testCtx = InstrumentationRegistry.getInstrumentation().context
        val targetCtx = InstrumentationRegistry.getInstrumentation().targetContext
        val spotlightPath = requireNotNull(args.getString("spotlight")) { "pass -e spotlight <path>" }
        val mainModelPath = args.getString("mainModel")
        val device = args.getString("device") ?: "HTP0"
        val budget = args.getString("budget")?.toIntOrNull() ?: 250

        // Ensure ggml dynamic backends are initialized before loading NativeSpotlight
        val initLlm = NativeLlama(libDir = targetCtx.applicationInfo.nativeLibraryDir, contextTokens = 4096, threads = 6)

        val cases = loadCases(testCtx.assets.open("compaction_cases.json").bufferedReader().readText())
        val spotlight = NativeSpotlight(contextTokens = 4096, threads = 4)
        assertTrue("Failed to load spotlight model $spotlightPath", spotlight.load(spotlightPath))
        val rssAfterSpotlightMb = readVmHwmMb()

        val perMethod = linkedMapOf(
            "head_tail" to mutableListOf<MethodMetrics>(),
            "bm25" to mutableListOf<MethodMetrics>(),
            "spotlight_q4" to mutableListOf<MethodMetrics>(),
        )
        val caseJson = mutableListOf<JsonObject>()

        try {
            for (c in cases) {
                val doc = c.lines.joinToString("\n")
                val htT0 = System.nanoTime()
                val htScores = headTailScores(c.lines.size)
                val htMs = (System.nanoTime() - htT0) / 1e6
                val htM = evaluate(c, htScores, budget, htMs)

                val bmT0 = System.nanoTime()
                val bmScores = bm25Scores(c.lines, c.query)
                val bmMs = (System.nanoTime() - bmT0) / 1e6
                val bmM = evaluate(c, bmScores, budget, bmMs)

                val spT0 = System.nanoTime()
                val spScores = spotlight.scoreLines(doc, listOf(c.query))
                val spMs = (System.nanoTime() - spT0) / 1e6
                val spM = evaluate(c, spScores, budget, spMs)

                perMethod.getValue("head_tail") += htM
                perMethod.getValue("bm25") += bmM
                perMethod.getValue("spotlight_q4") += spM

                Log.i(
                    TAG,
                    "CASE ${c.id} (${c.category}) | " +
                        "HT auc=${"%.3f".format(htM.auc)} foldRec=${"%.2f".format(htM.foldRecall)} | " +
                        "BM25 auc=${"%.3f".format(bmM.auc)} foldRec=${"%.2f".format(bmM.foldRecall)} | " +
                        "SPOT auc=${"%.3f".format(spM.auc)} foldRec=${"%.2f".format(spM.foldRecall)} ms=${"%.0f".format(spM.latencyMs)}",
                )
                caseJson += buildJsonObject {
                    put("id", JsonPrimitive(c.id))
                    put("category", JsonPrimitive(c.category))
                    put("semantic", JsonPrimitive(c.semantic))
                    put("lines", JsonPrimitive(c.lines.size))
                    put("ht_auc", JsonPrimitive(htM.auc))
                    put("bm25_auc", JsonPrimitive(bmM.auc))
                    put("spot_auc", JsonPrimitive(spM.auc))
                    put("ht_fold_rec", JsonPrimitive(htM.foldRecall))
                    put("bm25_fold_rec", JsonPrimitive(bmM.foldRecall))
                    put("spot_fold_rec", JsonPrimitive(spM.foldRecall))
                    put("spot_ms", JsonPrimitive(spM.latencyMs))
                }
            }

            // Optional generative summary latency/RSS head-to-head on multi-turn cases
            var genSummaryAvgMs = -1.0
            var rssAfterMainMb = rssAfterSpotlightMb
            if (!mainModelPath.isNullOrBlank()) {
                initLlm.device = device.takeUnless { it == "CPU" }
                initLlm.gpuLayers = if (device == "CPU") 0 else 99
                initLlm.load(mainModelPath)
                rssAfterMainMb = readVmHwmMb()
                val multiCases = cases.filter { it.category == "multi_turn_agent" }.take(3)
                val times = mutableListOf<Double>()
                for (mc in multiCases) {
                    val t0 = System.nanoTime()
                    val prompt = listOf(
                        Message(Role.SYSTEM, "Summarize the following conversation concisely, preserving all requirements, ports, tags, and errors."),
                        Message(Role.USER, mc.lines.joinToString("\n")),
                    )
                    initLlm.generate(prompt, emptyList(), maxTokens = 256, enableThinking = false) {}
                    val ms = (System.nanoTime() - t0) / 1e6
                    times += ms
                    Log.i(TAG, "GEN_SUMMARY ${mc.id} device=$device ms=${"%.0f".format(ms)}")
                }
                if (times.isNotEmpty()) genSummaryAvgMs = times.average()
                initLlm.unload()
            }

            val summary = buildJsonObject {
                put("num_cases", JsonPrimitive(cases.size))
                put("budget_tokens", JsonPrimitive(budget))
                put("rss_spotlight_hwm_mb", JsonPrimitive(rssAfterSpotlightMb))
                put("rss_with_main_hwm_mb", JsonPrimitive(rssAfterMainMb))
                put("gen_summary_avg_ms", JsonPrimitive(genSummaryAvgMs))
                put("methods", buildJsonObject {
                    for ((name, list) in perMethod) {
                        put(name, buildJsonObject {
                            put("auc", JsonPrimitive(list.map { it.auc }.average()))
                            put("top5_hit", JsonPrimitive(list.map { it.top5Hit }.average()))
                            put("recall5", JsonPrimitive(list.map { it.recall5 }.average()))
                            put("fold_recall", JsonPrimitive(list.map { it.foldRecall }.average()))
                            put("compression_pct", JsonPrimitive(list.map { it.compressionPct }.average()))
                            put("avg_ms", JsonPrimitive(list.map { it.latencyMs }.average()))
                        })
                    }
                })
                put("cases", JsonArray(caseJson))
            }
            Log.i(TAG, "BENCH_JSON $summary")
            Unit
        } finally {
            spotlight.close()
            initLlm.unload()
        }
    }

    private fun evaluate(c: EvalCase, scores: FloatArray, budget: Int, latencyMs: Double): MethodMetrics {
        val auc = rocAuc(scores, c.targets)
        val ranked = scores.indices.sortedByDescending { scores[it] }
        val top5 = ranked.take(5).toSet()
        val hits5 = c.targets.count { it in top5 }
        val top5Hit = if (hits5 > 0) 1.0 else 0.0
        val recall5 = if (c.targets.isEmpty()) 0.0 else hits5.toDouble() / c.targets.size
        val fold = SpotlightCompactor.foldLines(c.lines, scores, maxTokens = budget, halo = 1)
        val keptSet = fold.keptLineIndices.toSet()
        val foldRecall = if (c.targets.isEmpty()) 0.0 else c.targets.count { it in keptSet }.toDouble() / c.targets.size
        val origToks = c.lines.sumOf { SpotlightCompactor.estimateTokens(it) }.coerceAtLeast(1)
        val compPct = 100.0 * (1.0 - fold.estimatedTokens.toDouble() / origToks)
        return MethodMetrics(auc, top5Hit, recall5, foldRecall, compPct, latencyMs)
    }

    private fun headTailScores(n: Int): FloatArray = FloatArray(n) { i ->
        val dist = minOf(i, n - 1 - i)
        1f / (1f + dist)
    }

    private fun bm25Scores(lines: List<String>, query: String): FloatArray {
        val tokRe = Regex("[A-Za-z0-9_]+")
        fun tokenize(s: String) = tokRe.findAll(s.lowercase()).map { it.value }.toList()
        val qTerms = tokenize(query).toSet()
        if (qTerms.isEmpty() || lines.isEmpty()) return FloatArray(lines.size)
        val docs = lines.map(::tokenize)
        val avgDl = docs.map { it.size }.average().coerceAtLeast(1.0)
        val n = docs.size.toDouble()
        val df = qTerms.associateWith { term -> docs.count { term in it } }
        val k1 = 1.5
        val b = 0.75
        val scores = FloatArray(lines.size)
        var maxS = 0f
        for (i in docs.indices) {
            val d = docs[i]
            val dl = d.size.toDouble()
            var s = 0.0
            for (term in qTerms) {
                val tf = d.count { it == term }.toDouble()
                if (tf == 0.0) continue
                val idf = ln((n - (df[term] ?: 0) + 0.5) / ((df[term] ?: 0) + 0.5) + 1.0)
                s += idf * (tf * (k1 + 1.0)) / (tf + k1 * (1.0 - b + b * dl / avgDl))
            }
            scores[i] = s.toFloat()
            if (scores[i] > maxS) maxS = scores[i]
        }
        if (maxS > 0f) for (i in scores.indices) scores[i] /= maxS
        return scores
    }

    private fun rocAuc(scores: FloatArray, targets: Set<Int>): Double {
        val pos = targets.filter { it in scores.indices }.map { scores[it] }
        val neg = scores.indices.filter { it !in targets }.map { scores[it] }
        if (pos.isEmpty() || neg.isEmpty()) return 0.5
        var wins = 0.0
        for (p in pos) {
            for (n in neg) {
                if (p > n) wins += 1.0 else if (p == n) wins += 0.5
            }
        }
        return wins / (pos.size.toDouble() * neg.size.toDouble())
    }

    private fun loadCases(raw: String): List<EvalCase> {
        val json = Json { ignoreUnknownKeys = true; isLenient = true }
        val arr = json.parseToJsonElement(raw) as JsonArray
        return arr.map { el ->
            val obj = el as JsonObject
            EvalCase(
                id = (obj["id"] as JsonPrimitive).contentOrNull.orEmpty(),
                category = (obj["category"] as JsonPrimitive).contentOrNull.orEmpty(),
                semantic = (obj["semantic"] as? JsonPrimitive)?.booleanOrNull ?: true,
                query = (obj["query"] as JsonPrimitive).contentOrNull.orEmpty(),
                lines = (obj["lines"] as JsonArray).map { (it as JsonPrimitive).contentOrNull.orEmpty() },
                targets = (obj["target_lines"] as JsonArray).mapNotNull { (it as JsonPrimitive).intOrNull }.toSet(),
            )
        }
    }

    private fun readVmHwmMb(): Double = runCatching {
        val line = File("/proc/self/status").readLines().firstOrNull { it.startsWith("VmHWM:") } ?: return@runCatching -1.0
        val kb = line.replace(Regex("[^0-9]"), "").toDoubleOrNull() ?: return@runCatching -1.0
        kb / 1024.0
    }.getOrDefault(-1.0)

    companion object {
        private const val TAG = "GetoSpotlightBench"
    }
}
