package io.github.mrjones123.geto

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.mrjones123.geto.agent.Message
import io.github.mrjones123.geto.agent.Role
import io.github.mrjones123.geto.llm.NativeLlama
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Measures one model on each requested backend.
 *
 * Run with: adb shell am instrument -w -e model /sdcard/Download/x.gguf \
 *   -e devices CPU,HTP0 -e threads 4 -e ctx 4096 -e maxTokens 128 -e runs 2 \
 *   io.github.mrjones123.geto.test/androidx.test.runner.AndroidJUnitRunner
 *
 * Every generation logs one GetoPerf line: device, tokens, ttftMs, decodeTps, totalMs.
 */
@RunWith(AndroidJUnit4::class)
class PerfTest {
    @Test
    fun measure() = runBlocking {
        val arguments = InstrumentationRegistry.getArguments()
        val model = arguments.getString("model") ?: error("model argument is missing")
        val devices = (arguments.getString("devices") ?: "CPU").split(",")
        val threads = arguments.getString("threads")?.toIntOrNull() ?: 4
        val contextTokens = arguments.getString("ctx")?.toIntOrNull() ?: 4096
        val maxTokens = arguments.getString("maxTokens")?.toIntOrNull() ?: 128
        val runs = arguments.getString("runs")?.toIntOrNull() ?: 2
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val libDir = context.applicationInfo.nativeLibraryDir
        val prompt = when (arguments.getString("task")) {
            "long" -> "Write a detailed 500-word essay about the history of coffee, with headings."
            else -> arguments.getString("prompt") ?: "Write a short paragraph about coffee."
        }
        val messages = listOf(
            Message(Role.SYSTEM, "You are a helpful assistant."),
            Message(Role.USER, prompt),
        )
        Log.i("GetoPerf", "DEVICES " + NativeLlama(libDir).devices())
        for (device in devices) {
            for (run in 0 until runs) {
                val llm = NativeLlama(libDir, contextTokens, threads)
                llm.device = if (device == "CPU") null else device
                llm.gpuLayers = if (device == "CPU") 0 else 99
                llm.draftPath = arguments.getString("draft")
                val startedAt = System.currentTimeMillis()
                llm.load(model)
                val loadedMs = System.currentTimeMillis() - startedAt
                val reply = llm.generate(messages, maxTokens = maxTokens)
                Log.i(
                    "GetoPerf",
                    "RESULT model=${model.substringAfterLast('/')} run=$run loadMs=$loadedMs " +
                        (llm.lastStats?.line() ?: "no stats") + " reply=${reply.content.length}",
                )
                llm.unload()
            }
        }
    }
}
