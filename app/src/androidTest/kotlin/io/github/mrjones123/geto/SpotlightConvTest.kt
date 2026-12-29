package io.github.mrjones123.geto

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.mrjones123.geto.agent.Agent
import io.github.mrjones123.geto.agent.CompactionResult
import io.github.mrjones123.geto.agent.Message
import io.github.mrjones123.geto.agent.Role
import io.github.mrjones123.geto.agent.SpotlightCompactor
import io.github.mrjones123.geto.llm.NativeLlama
import io.github.mrjones123.geto.llm.NativeSpotlight
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * End-to-end on-device conversation + Spotlight compaction recall test.
 * Run via am instrument with:
 *   -e model <path-to-main-gguf>
 *   -e spotlight <path-to-qwen35-0.8b-gguf>
 *   -e device CPU|HTP0
 *   -e label ouro|nanbeige
 */
@RunWith(AndroidJUnit4::class)
class SpotlightConvTest {
    @Test
    fun fullConversationAndFirstCompactionRecall(): Unit = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val modelPath = requireNotNull(args.getString("model")) { "pass -e model <path>" }
        val spotlightPath = requireNotNull(args.getString("spotlight")) { "pass -e spotlight <path>" }
        val device = args.getString("device") ?: "CPU"
        val label = args.getString("label") ?: "model"
        val budget = args.getString("budget")?.toIntOrNull() ?: 260
        val maxTokens = args.getString("maxTokens")?.toIntOrNull() ?: 512

        val llm = NativeLlama(
            libDir = ctx.applicationInfo.nativeLibraryDir,
            contextTokens = 4096,
            threads = 6,
        ).apply {
            this.device = device.takeUnless { it == "CPU" }
            this.gpuLayers = if (device == "CPU") 0 else 99
        }
        val spotlight = NativeSpotlight(contextTokens = 4096, threads = 4)
        assertTrue("Failed to load spotlight model $spotlightPath", spotlight.load(spotlightPath))
        val compactor = SpotlightCompactor(spotlight)
        llm.load(modelPath)

        val history = mutableListOf<Message>()
        var lastCompaction: CompactionResult? = null

        try {
            val agent = Agent(
                llm = llm,
                tools = emptyList(),
                maxRounds = 1,
                maxTokens = maxTokens,
                enableThinking = true,
                compactor = compactor,
                compactAtTokens = 650,
                compactBudgetTokens = budget,
                onCompacted = { res ->
                    lastCompaction = res
                    Log.i(TAG, "[$label] COMPACTED ${res.originalTokens} -> ${res.compactedTokens} est tok " +
                        "(${res.keptLines}/${res.totalLines} lines) in ${res.elapsedMs} ms")
                    Log.i(TAG, "[$label] PRESERVED_START\n${res.preservedText}\n[$label] PRESERVED_END")
                },
            )

            // Turn 1: Establish buried requirements, decisions, names, and build tag
            val turn1 = """
                We are starting a new Android service called ProjectKestrel.
                Please remember these strict requirements:
                - Service port MUST be 8443 (TLS only).
                - Never use Gson for JSON parsing; we standardize on kotlinx-serialization.
                - The config file path is config/kestrel.yaml.
                - Release build tag is KESTREL-902.
                Just acknowledge these four points briefly.
            """.trimIndent()
            val r1 = agent.turn(history, turn1)
            Log.i(TAG, "[$label] TURN1_REPLY: ${r1.take(300)}")

            // Turn 2: Inject a large realistic noisy Gradle / device log (typical tool output bloat)
            val noisyLog = buildString {
                appendLine("Here is the latest CI build and telemetry log from the staging runner:")
                for (i in 1..65) {
                    when (i) {
                        34 -> appendLine("WARN [kestrel-net] Staging firewall check: verified port 8443 open, certificate CN=kestrel.local valid")
                        51 -> appendLine("ERROR [dep-audit] Found transitive org.example:legacy-json:1.2; verify kotlinx-serialization is used instead of Gson")
                        else -> appendLine("INFO [worker-${i % 4}] task=compileShard$i status=OK elapsedMs=${42 + i * 3} rssMb=${610 + (i % 9) * 4} cacheHit=true")
                    }
                }
                appendLine("Does anything in this log look worth watching? Reply in 2 sentences.")
            }
            val r2 = agent.turn(history, noisyLog)
            Log.i(TAG, "[$label] TURN2_REPLY: ${r2.take(300)}")

            // Turn 3: Another normal turn to push Turn 1 & Turn 2 into older history
            val r3 = agent.turn(history, "Great. Let's keep the deployment checklist short — say 'Ready for final check' in one line.")
            Log.i(TAG, "[$label] TURN3_REPLY: ${r3.take(200)}")

            // Turn 4: Triggers FIRST COMPACTION (history > 650 est tokens) and tests recall of Turn 1 facts!
            val recallPrompt = """
                Before we generate config/kestrel.yaml, confirm all four items from earlier:
                1. Project codename
                2. Required service port
                3. Forbidden JSON library
                4. Release build tag
            """.trimIndent()
            val r4 = agent.turn(history, recallPrompt)
            Log.i(TAG, "[$label] TURN4_RECALL_REPLY:\n$r4")

            val comp = lastCompaction
            assertTrue("Expected Spotlight compaction to trigger on Turn 4", comp != null)

            val checks = listOf(
                "ProjectKestrel" to r4.contains("Kestrel", ignoreCase = true),
                "8443" to r4.contains("8443"),
                "Gson" to r4.contains("Gson", ignoreCase = true),
                "KESTREL-902" to r4.contains("902"),
            )
            val passed = checks.count { it.second }
            Log.i(TAG, "[$label] RECALL_SCORE=$passed/4 details=${checks.joinToString { "${it.first}=${it.second}" }}")
            Unit
        } finally {
            llm.unload()
            spotlight.close()
        }
    }

    companion object {
        private const val TAG = "GetoSpotlightConv"
    }
}
