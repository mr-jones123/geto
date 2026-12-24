package io.github.mrjones123.geto

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.mrjones123.geto.llm.Decision
import io.github.mrjones123.geto.llm.NativeLlama
import io.github.mrjones123.geto.phone.Screen
import io.github.mrjones123.geto.phone.Serialized
import io.github.mrjones123.geto.phone.TreeSerializer
import io.github.mrjones123.geto.phone.UiNode
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Runs the 100 AndroidControl fixture rows through d1-2B, one choice question per step, and
 * logs type accuracy, target hit rate, scroll accuracy, coverage and latency per device.
 *
 * adb shell am instrument -w -e model /path/d1-2B-Q4_K_M.gguf -e devices CPU,HTP0 -e limit 100 \
 *   -e offset 0 -e goal 0 -e class io.github.mrjones123.geto.D1EvalTest \
 *   io.github.mrjones123.geto.test/androidx.test.runner.AndroidJUnitRunner
 */
@RunWith(AndroidJUnit4::class)
class D1EvalTest {
    private data class FixtureRow(
        val episode: Int,
        val step: Int,
        val app: String,
        val instruction: String,
        val goal: String,
        val actionType: String,
        val x: Int?,
        val y: Int?,
        val direction: String?,
        val screen: Screen,
    )

    private class Tally {
        var n = 0
        var errors = 0
        var typeHits = 0
        var typeHitsExpr = 0
        var taps = 0
        var hits = 0
        var scrolls = 0
        var scrollHits = 0
        var promptTokens = 0L
        var prefillMs = 0.0
        var totalMs = 0.0
    }

    private fun JsonObject.str(key: String): String = this[key]?.jsonPrimitive?.content ?: error("missing $key")
    private fun JsonObject.num(key: String): Int = this[key]?.jsonPrimitive?.intOrNull ?: error("missing $key")
    private fun JsonObject.flag(key: String): Boolean = this[key]?.jsonPrimitive?.booleanOrNull ?: false
    private fun JsonObject.list(key: String): JsonArray = this[key]?.jsonArray ?: error("missing $key")
    private fun JsonObject.obj(key: String): JsonObject = this[key]?.jsonObject ?: error("missing $key")

    private fun node(json: JsonObject) = UiNode(
        id = json.num("id"),
        role = json.str("role"),
        text = json.str("text"),
        desc = json.str("desc"),
        bounds = json.list("b").map { it.jsonPrimitive.intOrNull ?: error("bad bound") },
        clickable = json.flag("clickable"),
        longClickable = json.flag("longClickable"),
        scrollable = json.flag("scrollable"),
        editable = json.flag("editable"),
        enabled = json.flag("enabled"),
        focused = json.flag("focused"),
        viewId = json["viewId"]?.jsonPrimitive?.content ?: "",
    )

    private fun row(line: String): FixtureRow {
        val obj = Json.parseToJsonElement(line).jsonObject
        val action = obj.obj("action")
        val nodes = obj.list("nodes").map { node(it.jsonObject) }
        val w = obj.num("w")
        val h = obj.num("h")
        val app = obj.str("app")
        return FixtureRow(
            episode = obj.num("episode"),
            step = obj.num("step"),
            app = app,
            instruction = obj.str("instruction"),
            goal = obj.str("goal"),
            actionType = action.str("type"),
            x = action["x"]?.jsonPrimitive?.intOrNull,
            y = action["y"]?.jsonPrimitive?.intOrNull,
            direction = action["direction"]?.jsonPrimitive?.content,
            screen = Screen(app, w, h, nodes),
        )
    }

    private fun kindOf(key: String): String = when {
        key.startsWith("tap:") -> "click"
        key.startsWith("hold:") -> "long_press"
        key.startsWith("scroll:") -> "scroll"
        key == "back" -> "navigate_back"
        key == "home" -> "navigate_home"
        key == "wait" -> "wait"
        else -> "other"
    }

    private fun boundsOf(key: String, serialized: Serialized): List<Int>? {
        if (!key.startsWith("tap:") && !key.startsWith("hold:")) return null
        val id = key.substringAfter(':').toIntOrNull() ?: return null
        return serialized.candidates.firstOrNull { it.id == id }?.node?.bounds
    }

    private fun hit(x: Int?, y: Int?, bounds: List<Int>?): Boolean {
        if (x == null || y == null || bounds == null || bounds.size != 4) return false
        return x >= bounds[0] && x < bounds[2] && y >= bounds[1] && y < bounds[3]
    }

    private suspend fun evaluate(
        device: String,
        llm: NativeLlama,
        rows: List<FixtureRow>,
        useGoal: Boolean,
        dump: Boolean,
        dumpDir: File?,
        loadMs: Long,
    ) {
        val tally = Tally()
        for (row in rows) {
            val serialized = TreeSerializer.serialize(row.screen)
            val text = if (useGoal) "Goal: ${row.goal}" else "Instruction: ${row.instruction}"
            val instructions = "$text\nWhich single action on this screen moves the task forward?"
            val questions = Decision.choice("next", instructions, serialized.options)
            if (dumpDir != null) {
                File(dumpDir, "d1req-${row.episode}-${row.step}.json")
                    .writeText("{\"state\":${serialized.stateJson},\"questions\":$questions}")
            }
            val started = System.nanoTime()
            val answer = runCatching {
                Decision.parseAnswer(llm.decide(serialized.stateJson, questions), "next")
            }
            val totalMs = (System.nanoTime() - started) / 1_000_000.0
            if (answer.isFailure) {
                tally.errors += 1
                Log.e("GetoD1", "D1EVAL_ERROR device=$device episode=${row.episode} step=${row.step} error=${answer.exceptionOrNull()?.message}")
                continue
            }
            val a = answer.getOrThrow()
            val chosen = a.choice ?: ""
            val kind = kindOf(chosen)
            val typeHit = kind == row.actionType
            if (typeHit) tally.typeHits += 1
            if (typeHit && row.actionType != "input_text" && row.actionType != "open_app") tally.typeHitsExpr += 1
            var targetHit = "-"
            if (row.actionType == "click" || row.actionType == "long_press") {
                tally.taps += 1
                val ok = hit(row.x, row.y, boundsOf(chosen, serialized))
                if (ok) {
                    tally.hits += 1
                    targetHit = "1"
                } else {
                    targetHit = "0"
                }
            }
            var scrollHit = "-"
            if (row.actionType == "scroll") {
                tally.scrolls += 1
                val ok = chosen == "scroll:${row.direction}"
                if (ok) {
                    tally.scrollHits += 1
                    scrollHit = "1"
                } else {
                    scrollHit = "0"
                }
            }
            tally.n += 1
            tally.promptTokens += a.promptTokens
            tally.prefillMs += a.prefillMs
            tally.totalMs += totalMs
            Log.i(
                "GetoD1",
                "D1EVAL device=$device episode=${row.episode} step=${row.step} gt=${row.actionType} " +
                    "choice=$chosen kind=$kind typeHit=${if (typeHit) 1 else 0} targetHit=$targetHit " +
                    "scrollHit=$scrollHit confidence=${"%.3f".format(a.confidence)} " +
                    "promptTokens=${a.promptTokens} prefillMs=${"%.1f".format(a.prefillMs)} " +
                    "totalMs=${"%.1f".format(totalMs)}" +
                    (if (dump) " probs=${a.probabilities}" else ""),
            )
        }
        val n = tally.n.coerceAtLeast(1)
        val attempts = rows.size.coerceAtLeast(1)
        val expressible = rows.count { it.actionType != "input_text" && it.actionType != "open_app" }
        val typeAcc = tally.typeHits.toDouble() / n
        val typeAccExpr = tally.typeHitsExpr.toDouble() / expressible.coerceAtLeast(1)
        val hitRate = if (tally.taps > 0) tally.hits.toDouble() / tally.taps else 0.0
        val scrollAcc = if (tally.scrolls > 0) tally.scrollHits.toDouble() / tally.scrolls else 0.0
        val avgTokens = tally.promptTokens.toDouble() / n
        val avgPrefill = tally.prefillMs / n
        val prefillTps = if (avgPrefill > 0) avgTokens / (avgPrefill / 1000.0) else 0.0
        Log.i(
            "GetoD1",
            "D1EVAL_SUMMARY device=$device n=${tally.n} errors=${tally.errors} " +
                "typeAcc=${"%.3f".format(typeAcc)} typeAccExpr=${"%.3f".format(typeAccExpr)} " +
                "hit=${"%.3f".format(hitRate)} taps=${tally.taps} " +
                "scroll=${"%.3f".format(scrollAcc)} scrolls=${tally.scrolls} " +
                "coverage=${"%.3f".format(expressible.toDouble() / attempts)} " +
                "promptTokens=${"%.1f".format(avgTokens)} prefillMs=${"%.1f".format(avgPrefill)} " +
                "prefillTps=${"%.2f".format(prefillTps)} msPer=${"%.1f".format(tally.totalMs / n)} " +
                "loadMs=$loadMs goal=${if (useGoal) 1 else 0}",
        )
    }

    @Test
    fun run() = runBlocking {
        val arguments = InstrumentationRegistry.getArguments()
        val model = arguments.getString("model") ?: error("model argument is missing")
        val devices = (arguments.getString("devices") ?: "CPU").split(",").map { it.trim() }.filter { it.isNotEmpty() }
        val limit = arguments.getString("limit")?.toIntOrNull() ?: 100
        val offset = arguments.getString("offset")?.toIntOrNull() ?: 0
        val useGoal = arguments.getString("goal") == "1"
        val dump = arguments.getString("dump") == "1"
        val threads = arguments.getString("threads")?.toIntOrNull() ?: 4
        val contextTokens = arguments.getString("ctx")?.toIntOrNull() ?: 16384
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val libDir = context.applicationInfo.nativeLibraryDir
        val lines = instrumentation.context.assets.open("android_control_eval.jsonl").bufferedReader().use { it.readLines() }
        val rows = lines.filter { it.isNotBlank() }.map { row(it) }.drop(offset).take(limit)
        Log.i("GetoD1", "D1EVAL_START model=${model.substringAfterLast('/')} rows=${rows.size} goal=${if (useGoal) 1 else 0} ")
        for (device in devices) {
            val llm = NativeLlama(libDir, contextTokens, threads)
            llm.device = if (device == "CPU") null else device
            llm.gpuLayers = if (device == "CPU") 0 else 99
            val start = System.nanoTime()
            val loaded = runCatching { llm.load(model) }
            val loadMs = (System.nanoTime() - start) / 1_000_000L
            if (loaded.isFailure) {
                Log.e("GetoD1", "D1EVAL_LOAD_FAILED device=$device loadMs=$loadMs error=${loaded.exceptionOrNull()?.message}")
                llm.unload()
                continue
            }
            if (!llm.isDecision()) {
                Log.e("GetoD1", "D1EVAL_NOT_DECISION device=$device model=$model")
                llm.unload()
                continue
            }
            try {
                evaluate(device, llm, rows, useGoal, dump, if (dump) context.filesDir else null, loadMs)
            } finally {
                llm.unload()
            }
        }
    }
}
