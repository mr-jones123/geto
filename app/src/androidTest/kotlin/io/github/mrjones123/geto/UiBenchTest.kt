package io.github.mrjones123.geto

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.mrjones123.geto.agent.*
import io.github.mrjones123.geto.llm.NativeLlama
import io.github.mrjones123.geto.preview.Preview
import io.github.mrjones123.geto.project.DirectoryProject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Runs one AfterQuery/ui-bench brief through the real Agent loop and all seven tools on an
 * empty project folder, the way a user would ask Geto for a website.
 *
 * adb shell am instrument -w -e class io.github.mrjones123.geto.UiBenchTest \
 *   -e model <gguf> -e label lfm3 -e ctx 8192 -e maxTokens 2048 -e maxRounds 16 \
 *   io.github.mrjones123.geto.test/androidx.test.runner.AndroidJUnitRunner
 *
 * Logs one line per round under GetoUiBench, keeps the raw token stream of each round in a
 * transcript, and copies the resulting project plus the transcript to the app's external
 * files dir (Android/data/io.github.mrjones123.geto/files/uibench-out) for adb pull.
 */
@RunWith(AndroidJUnit4::class)
class UiBenchTest {
    private data class GenerationTrace(
        val promptIds: List<Int>,
        val genIds: List<Int>,
        val calls: List<ToolInvocation>,
    )

    /** Passes through to NativeLlama and keeps each generation's token IDs for replay traces. */
    private class TracingLlm(private val delegate: NativeLlama) : Llm {
        val generations = mutableListOf<GenerationTrace>()
        override val isLoaded: Boolean get() = delegate.isLoaded
        override suspend fun load(path: String) = delegate.load(path)
        override fun unload() = delegate.unload()
        override suspend fun generate(
            messages: List<Message>,
            tools: List<ToolSpec>,
            maxTokens: Int,
            enableThinking: Boolean,
            onToken: (String) -> Unit,
        ): Reply {
            val reply = delegate.generate(messages, tools, maxTokens, enableThinking, onToken)
            generations += GenerationTrace(delegate.lastPromptTokenIds, delegate.lastTokenIds, reply.toolCalls)
            return reply
        }
        override fun cancel() = delegate.cancel()
    }

    /** Scripted replies for the bounded exhaustion fixture; no model is loaded. */
    private class ScriptedLlm(private vararg val replies: Reply) : Llm {
        val prompts = mutableListOf<List<Message>>()
        private var next = 0
        override val isLoaded: Boolean = true
        override suspend fun load(path: String) = Unit
        override fun unload() = Unit
        override suspend fun generate(
            messages: List<Message>,
            tools: List<ToolSpec>,
            maxTokens: Int,
            enableThinking: Boolean,
            onToken: (String) -> Unit,
        ): Reply {
            prompts += messages
            val reply = replies[next++]
            if (reply.content.isNotEmpty()) onToken(reply.content)
            return reply
        }
        override fun cancel() = Unit
    }

    private fun briefText(task: JSONObject): String = buildString {
        append(task.getString("title")).append(" — ").append(task.getString("type"))
        append(" (").append(task.getString("category")).append(")\n")
        append("Goal: ").append(task.getString("goal")).append("\n\n")
        append(task.getString("scenario")).append("\n\n")
        append("Brand vibe: ").append(task.getString("vibe")).append("\n")
        append("Constraints: ").append(task.getString("constraints")).append("\n\n")
        append("Build this website in the project folder.")
    }

    private fun copyTree(from: File, to: File, skip: Set<String>) {
        if (!from.isDirectory) return
        to.mkdirs()
        from.listFiles()?.forEach { f ->
            if (f.name in skip) return@forEach
            if (f.isDirectory) copyTree(f, to.resolve(f.name), skip)
            else f.copyTo(to.resolve(f.name), overwrite = true)
        }
    }

    private fun listing(root: File, prefix: String = ""): List<String> {
        val out = mutableListOf<String>()
        root.listFiles()?.sortedBy { it.name }?.forEach { f ->
            val rel = if (prefix.isEmpty()) f.name else "$prefix/${f.name}"
            if (f.isDirectory) out += listing(f, rel)
            else out += "$rel ${f.length()} bytes"
        }
        return out
    }

    @Test
    fun run() = runBlocking {
        val arguments = InstrumentationRegistry.getArguments()
        val model = arguments.getString("model") ?: error("model argument is missing")
        val label = arguments.getString("label") ?: arguments.getString("modelName") ?: "model"
        val taskAsset = arguments.getString("task") ?: "uibench/26-copperpan.json"
        val contextTokens = arguments.getString("ctx")?.toIntOrNull() ?: 8192
        val threads = arguments.getString("threads")?.toIntOrNull() ?: 6
        val maxTokens = arguments.getString("maxTokens")?.toIntOrNull() ?: 2048
        val maxRounds = arguments.getString("maxRounds")?.toIntOrNull() ?: 16
        val thinking = arguments.getString("thinking") != "0"
        val lookaheadRows = arguments.getString("lookahead")?.toIntOrNull() ?: 0
        val lookaheadMode = arguments.getString("mode") ?: "replay"
        val lookaheadTopK = arguments.getString("k")?.toIntOrNull() ?: 4
        val lookaheadEntries = arguments.getString("entries")?.toIntOrNull() ?: 65536
        val lookaheadTree = arguments.getString("tree") == "1"
        val greedy = arguments.getString("greedy") == "1" || lookaheadRows > 1
        val device = arguments.getString("device")?.takeIf { it.isNotEmpty() && it != "CPU" }
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val testContext = InstrumentationRegistry.getInstrumentation().context
        val task = JSONObject(testContext.assets.open(taskAsset).bufferedReader().use { it.readText() })
        val prompt = briefText(task)
        val root = File(context.filesDir, "uibench-project")
        root.deleteRecursively()
        root.mkdirs()
        val shim = File(context.filesDir, "eval-shim.sh")
        shim.writeText(testContext.assets.open("eval-shim.sh").bufferedReader().use { it.readText() })
        val transcript = StringBuilder()
        transcript.append("TASK id=${task.getInt("id")} title=${task.getString("title")}\n")
        transcript.append("CONFIG model=$model label=$label ctx=$contextTokens threads=$threads ")
            .append("maxTokens=$maxTokens maxRounds=$maxRounds thinking=$thinking ")
            .append("greedy=$greedy lookahead=$lookaheadRows mode=$lookaheadMode k=$lookaheadTopK ")
            .append("entries=$lookaheadEntries tree=$lookaheadTree device=${device ?: "CPU"}\n")
        transcript.append("PROMPT:\n$prompt\n")

        val llama = NativeLlama(context.applicationInfo.nativeLibraryDir, contextTokens, threads)
        if (device != null) {
            llama.device = device
            llama.gpuLayers = 99
        }
        llama.greedy = greedy
        llama.lookaheadRows = lookaheadRows
        llama.lookaheadMode = lookaheadMode
        llama.lookaheadTopK = lookaheadTopK
        llama.lookaheadTableEntries = lookaheadEntries
        llama.lookaheadTree = lookaheadTree
        val loadStarted = System.currentTimeMillis()
        llama.load(model)
        val loadMs = System.currentTimeMillis() - loadStarted
        Log.i(
            "GetoUiBench",
            "LOAD model=$label ms=$loadMs ctx=$contextTokens threads=$threads greedy=$greedy " +
                "lookahead=$lookaheadRows mode=$lookaheadMode k=$lookaheadTopK entries=$lookaheadEntries " +
                "tree=$lookaheadTree device=${device ?: "CPU"}",
        )
        val llm = TracingLlm(llama)

        val shell = RecordingShell(shim)
        val project = DirectoryProject(root)
        val preview = Preview(project)
        val calls = mutableListOf<Pair<String, Map<String, String>>>()
        val tools = listOf(
            ListFilesTool(project),
            ReadFileTool(project),
            WriteFileTool(project),
            DeleteFileTool(project),
            SearchFilesTool(project),
            RunCommandTool(project, shell),
            PreviewTool(project, preview),
        ).map { RecordingTool(it, calls) }

        var round = 0
        var roundStarted = System.currentTimeMillis()
        val raw = StringBuilder()
        fun flush(reason: String, extra: String = "") {
            val elapsed = System.currentTimeMillis() - roundStarted
            val stats = llama.lastStats?.line() ?: "no stats"
            Log.i("GetoUiBench", "ROUND $round reason=$reason ms=$elapsed chars=${raw.length} $stats $extra")
            transcript.append("\n--- ROUND $round reason=$reason ms=$elapsed $stats $extra ---\n")
            transcript.append(raw.toString()).append('\n')
            raw.clear()
            roundStarted = System.currentTimeMillis()
        }

        val effects = mutableListOf<Pair<String, Boolean>>()
        val agent = Agent(
            llm = llm,
            tools = tools,
            maxRounds = maxRounds,
            maxTokens = maxTokens,
            enableThinking = thinking,
            onEvent = { event ->
                when (event) {
                    is AgentEvent.Token -> raw.append(event.text)
                    is AgentEvent.ToolCalled -> {
                        round += 1
                        val args = event.call.args.entries.joinToString(", ") { (k, v) ->
                            "$k=${v.replace('\n', ' ').take(140)}"
                        }
                        flush("tool_call", "call=${event.call.name}($args)")
                        Log.i("GetoUiBench", "CALL $round ${event.call.name} args=${event.call.args.keys} lens=${event.call.args.mapValues { it.value.length }}")
                    }
                    is AgentEvent.ToolRan -> {
                        effects += event.name to event.result.ok
                        val text = event.result.text.replace('\n', ' ').take(300)
                        Log.i("GetoUiBench", "RESULT $round ${event.name} ok=${event.result.ok} text=$text")
                        transcript.append("TOOL ${event.name} ok=${event.result.ok}\n${event.result.text}\n")
                    }
                    is AgentEvent.Declined -> Log.i("GetoUiBench", "DECLINED $round ${event.call.name}")
                }
            },
            approve = { true },
        )

        val history = mutableListOf<Message>()
        val started = System.currentTimeMillis()
        val reply = runCatching { agent.turn(history, prompt) }
            .getOrElse { "ERROR: ${it.message}" }
        val elapsed = System.currentTimeMillis() - started
        flush("done", "replyChars=${reply.length}")
        val files = listing(root)
        Log.i(
            "GetoUiBench",
            "DONE model=$label task=${task.getInt("id")} ms=$elapsed rounds=$round calls=${calls.size} " +
                "files=${files.size} reply=${reply.replace('\n', ' ').take(200)}",
        )
        Log.i("GetoUiBench", "FILES " + files.joinToString(" | "))
        transcript.append("\n--- DONE ms=$elapsed rounds=$round calls=${calls.size} ---\n")
        transcript.append("REPLY:\n$reply\n")
        transcript.append("FILES:\n").append(files.joinToString("\n")).append('\n')
        transcript.append("CALLS:\n").append(
            calls.joinToString("\n") { (name, a) -> name + a.mapValues { it.value.length } },
        ).append('\n')

        val transcriptFile = File(context.filesDir, "uibench-transcript-$label.txt")
        transcriptFile.writeText(transcript.toString())
        val tokenFile = File(context.filesDir, "uibench-tokens-$label.jsonl")
        tokenFile.writeText(tokenTrace(llm.generations, effects))
        val out = File(context.getExternalFilesDir(null), "uibench-out")
        out.deleteRecursively()
        copyTree(root, File(out, "site"), setOf("node_modules", ".git"))
        transcriptFile.copyTo(File(out, "transcript.txt"), overwrite = true)
        tokenFile.copyTo(File(out, "tokens.jsonl"), overwrite = true)
        Log.i("GetoUiBench", "IDS rounds=${llm.generations.size} file=${tokenFile.absolutePath}")
        Log.i("GetoUiBench", "OUT ${out.absolutePath}")

        preview.close()
        llama.unload()
    }

    private fun tokenTrace(generations: List<GenerationTrace>, effects: List<Pair<String, Boolean>>): String {
        val out = StringBuilder()
        var effectIndex = 0
        generations.forEachIndexed { index, generation ->
            val calls = JSONArray()
            var writePath: String? = null
            for (call in generation.calls) {
                val effect = effects.getOrNull(effectIndex)
                effectIndex += 1
                val args = Wire.argsMap(call.arguments)
                val path = args["path"].orEmpty()
                if (call.name == "write_file" && writePath == null) writePath = path
                calls.put(
                    JSONObject()
                        .put("name", call.name)
                        .put("path", path)
                        .put("ok", effect?.second ?: false),
                )
            }
            val record = JSONObject()
                .put("round", index + 1)
                .put("prompt_ids", JSONArray(generation.promptIds))
                .put("gen_ids", JSONArray(generation.genIds))
                .put("path", writePath ?: JSONObject.NULL)
                .put("calls", calls)
                .put("source", "device")
            out.append(record).append('\n')
        }
        return out.toString()
    }

    private fun applyEnvArgs(arguments: android.os.Bundle) {
        val raw = arguments.getString("env")?.takeIf { it.isNotBlank() } ?: return
        for (pair in raw.split(',')) {
            val eq = pair.indexOf('=')
            if (eq > 0) {
                val k = pair.substring(0, eq).trim()
                val v = pair.substring(eq + 1).trim()
                if (k.isNotEmpty()) NativeLlama.setEnv(k, v)
            }
        }
    }

    /**
     * Fixed-context probe for lookahead correctness and timing, separate from an agent run.
     * Logs the effective settings and the exact generated token IDs.
     */
    @Test
    fun lookaheadProbe() = runBlocking {
        val arguments = InstrumentationRegistry.getArguments()
        applyEnvArgs(arguments)
        val model = arguments.getString("model") ?: error("model argument is missing")
        val label = arguments.getString("label") ?: "probe"
        val contextTokens = arguments.getString("ctx")?.toIntOrNull() ?: 4096
        val threads = arguments.getString("threads")?.toIntOrNull() ?: 6
        val maxTokens = arguments.getString("maxTokens")?.toIntOrNull() ?: 64
        val lookaheadRows = arguments.getString("lookahead")?.toIntOrNull() ?: 0
        val lookaheadMode = arguments.getString("mode") ?: "replay"
        val lookaheadTopK = arguments.getString("k")?.toIntOrNull() ?: 4
        val lookaheadEntries = arguments.getString("entries")?.toIntOrNull() ?: 65536
        val lookaheadTree = arguments.getString("tree") == "1"
        val capturePredictions = arguments.getString("capture") == "1"
        val greedy = arguments.getString("greedy") != "0"
        val fill = arguments.getString("fill")?.toIntOrNull() ?: 0
        val device = arguments.getString("device")?.takeIf { it.isNotEmpty() && it != "CPU" }
        val basePrompt = (arguments.getString("prompt")
            ?: "Write one short sentence about a neighborhood bistro.").replace('~', ' ')
        val prompt = basePrompt + " The quick brown fox jumps over the lazy dog.".repeat(fill)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val llama = NativeLlama(context.applicationInfo.nativeLibraryDir, contextTokens, threads)
        if (device != null) {
            llama.device = device
            llama.gpuLayers = 99
        }
        llama.greedy = greedy
        llama.lookaheadRows = lookaheadRows
        llama.lookaheadMode = lookaheadMode
        llama.lookaheadTopK = lookaheadTopK
        llama.lookaheadTableEntries = lookaheadEntries
        llama.lookaheadTree = lookaheadTree
        llama.capturePredictions = capturePredictions
        val loadStarted = System.currentTimeMillis()
        llama.load(model)
        val loadMs = System.currentTimeMillis() - loadStarted
        val started = System.currentTimeMillis()
        val reply = llama.generate(
            messages = listOf(Message(io.github.mrjones123.geto.agent.Role.USER, prompt)),
            tools = emptyList(),
            maxTokens = maxTokens,
            enableThinking = false,
        )
        val elapsed = System.currentTimeMillis() - started
        val stats = llama.lastStats
        Log.i(
            "GetoUiBench",
            "PROBE label=$label device=${device ?: "CPU"} ctx=$contextTokens maxTokens=$maxTokens " +
                "greedy=$greedy lookahead=$lookaheadRows mode=$lookaheadMode k=$lookaheadTopK " +
                "entries=$lookaheadEntries tree=$lookaheadTree capture=$capturePredictions fill=$fill " +
                "loadMs=$loadMs ms=$elapsed " +
                "promptTokens=${stats?.promptTokens ?: 0} tokens=${stats?.tokens ?: 0} " +
                "ttftMs=${stats?.ttftMs ?: 0.0} decodeTps=${stats?.decodeTps ?: 0.0} " +
                "ids=${llama.lastTokenIds.joinToString(",")}",
        )
        Log.i("GetoUiBench", "PROBE_TEXT label=$label chars=${reply.content.length}")
        llama.unload()
    }

    /**
     * Stage 2 hardware row-scaling probe: prefills once and sweeps M = 1,2,4,5,8,16,32
     * with KV rollback between widths, logging ms/batch, ms/row and row-0 top-2 logit margins.
     */
    @Test
    fun rowScalingProbe() = runBlocking {
        val arguments = InstrumentationRegistry.getArguments()
        applyEnvArgs(arguments)
        val model = arguments.getString("model") ?: error("model argument is missing")
        val label = arguments.getString("label") ?: "rowscale"
        val contextTokens = arguments.getString("ctx")?.toIntOrNull() ?: 8192
        val threads = arguments.getString("threads")?.toIntOrNull() ?: 6
        val fill = arguments.getString("fill")?.toIntOrNull() ?: 50
        val widths = arguments.getString("widths") ?: "1,2,4,5,8,16,32"
        val repeats = arguments.getString("repeats")?.toIntOrNull() ?: 3
        val device = arguments.getString("device")?.takeIf { it.isNotEmpty() && it != "CPU" }
        val basePrompt = (arguments.getString("prompt")
            ?: "Write one short sentence about a neighborhood bistro.").replace('~', ' ')
        val prompt = basePrompt + " The quick brown fox jumps over the lazy dog.".repeat(fill)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val llama = NativeLlama(context.applicationInfo.nativeLibraryDir, contextTokens, threads)
        if (device != null) {
            llama.device = device
            llama.gpuLayers = 99
        }
        llama.load(model)
        val json = llama.rowScalingProbe(prompt, widths, repeats)
        Log.i("GetoUiBench", "ROWSCALE_DONE label=$label device=${device ?: "CPU"} ctx=$contextTokens fill=$fill json=$json")
        llama.unload()
    }

    /** Serial generation, cancel mid-flight, then restart and compare the restarted IDs. */
    @Test
    fun cancelProbe() = runBlocking {
        val arguments = InstrumentationRegistry.getArguments()
        val model = arguments.getString("model") ?: error("model argument is missing")
        val label = arguments.getString("label") ?: "cancel-probe"
        val contextTokens = arguments.getString("ctx")?.toIntOrNull() ?: 2048
        val threads = arguments.getString("threads")?.toIntOrNull() ?: 6
        val maxTokens = arguments.getString("maxTokens")?.toIntOrNull() ?: 32
        val device = arguments.getString("device")?.takeIf { it.isNotEmpty() && it != "CPU" }
        val prompt = "Write one short sentence about a neighborhood bistro."
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val llama = NativeLlama(context.applicationInfo.nativeLibraryDir, contextTokens, threads)
        if (device != null) {
            llama.device = device
            llama.gpuLayers = 99
        }
        llama.greedy = true
        llama.load(model)
        val messages = listOf(Message(Role.USER, prompt))
        llama.generate(messages, emptyList(), maxTokens, false)
        val baseline = llama.lastTokenIds.toList()
        val job = async(Dispatchers.Default) {
            llama.generate(messages, emptyList(), maxTokens, false)
        }
        delay(250)
        llama.cancel()
        runCatching { job.await() }
        val cancelledIds = llama.lastTokenIds.toList()
        llama.generate(messages, emptyList(), maxTokens, false)
        val restarted = llama.lastTokenIds.toList()
        Log.i(
            "GetoUiBench",
            "CANCEL_PROBE label=$label maxTokens=$maxTokens baseline=${baseline.size} " +
                "cancelled=${cancelledIds.size} restarted=${restarted.size} match=${restarted == baseline} " +
                "prefix=${restarted.take(minOf(restarted.size, baseline.size)) == baseline.take(restarted.size)}",
        )
        llama.unload()
    }

    /**
     * Token-ID trace for several content families from the installed APK, greedy serial.
     * One model load; each generation is saved with prompt_ids, gen_ids and family.
     */
    @Test
    fun domainTrace() = runBlocking {
        val arguments = InstrumentationRegistry.getArguments()
        val model = arguments.getString("model") ?: error("model argument is missing")
        val label = arguments.getString("label") ?: "domain-trace"
        val contextTokens = arguments.getString("ctx")?.toIntOrNull() ?: 2048
        val threads = arguments.getString("threads")?.toIntOrNull() ?: 6
        val maxTokens = arguments.getString("maxTokens")?.toIntOrNull() ?: 192
        val device = arguments.getString("device")?.takeIf { it.isNotEmpty() && it != "CPU" }
        val prompts = listOf(
            "html" to "Write a short HTML page for a bistro menu with repeated nav links and three menu cards. " +
                "Return only HTML.",
            "css" to "Write short CSS for a bistro page: body, nav, .menu-grid and repeated .card rules. " +
                "Return only CSS.",
            "javascript" to "Write a short JavaScript function that filters menu cards by a data tag and logs " +
                "the count. Return only code.",
            "kotlin" to "Write a short Kotlin data class MenuItem and a function that formats its price. " +
                "Return only code.",
            "json" to "Return one JSON object with name, path, and content keys for a write_file tool call " +
                "that saves a tiny index.html. Return only JSON.",
            "code_edit" to "Rewrite this Kotlin function to be null safe, returning 0 for null: " +
                "fun len(s: String?) = s.length. Return only the edited function.",
            "math" to "Solve step by step: a bistro sells 18 lunches at 12 dollars each and 9 dinners at 24 " +
                "dollars each. What is the total revenue?",
            "conversation" to "In two short sentences, explain why a phone battery gets warm while rendering " +
                "a long HTML page.",
        )
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val llama = NativeLlama(context.applicationInfo.nativeLibraryDir, contextTokens, threads)
        if (device != null) {
            llama.device = device
            llama.gpuLayers = 99
        }
        llama.greedy = true
        llama.lookaheadRows = 0
        val loadStarted = System.currentTimeMillis()
        llama.load(model)
        val loadMs = System.currentTimeMillis() - loadStarted
        Log.i(
            "GetoUiBench",
            "DOMAIN_CONFIG label=$label ctx=$contextTokens threads=$threads maxTokens=$maxTokens " +
                "device=${device ?: "CPU"}",
        )
        val out = File(context.getExternalFilesDir(null) ?: context.filesDir, "uibench-out").apply {
            deleteRecursively()
            mkdirs()
        }
        val tokenFile = File(out, "tokens.jsonl")
        val lines = StringBuilder()
        for ((family, prompt) in prompts) {
            val started = System.currentTimeMillis()
            llama.generate(
                messages = listOf(Message(Role.USER, prompt)),
                tools = emptyList(),
                maxTokens = maxTokens,
                enableThinking = false,
            )
            val elapsed = System.currentTimeMillis() - started
            val stats = llama.lastStats
            val record = JSONObject()
                .put("family", family)
                .put("path", family)
                .put("prompt_ids", JSONArray(llama.lastPromptTokenIds))
                .put("gen_ids", JSONArray(llama.lastTokenIds))
                .put("source", "device")
                .put("ok", stats?.truncated == false)
            lines.append(record).append('\n')
            Log.i(
                "GetoUiBench",
                "DOMAIN_ITEM label=$label family=$family ms=$elapsed prompt=${llama.lastPromptTokenIds.size} " +
                    "gen=${llama.lastTokenIds.size} truncated=${stats?.truncated}",
            )
        }
        tokenFile.writeText(lines.toString())
        Log.i(
            "GetoUiBench",
            "DOMAIN_DONE label=$label records=${prompts.size} loadMs=$loadMs path=${tokenFile.absolutePath}",
        )
        llama.unload()
    }

    /**
     * Short real write trace from the installed APK: run the real Agent and write_file tools
     * on a fitting HTML/CSS prompt and save the generation token IDs for replay_probe.py.
     */
    @Test
    fun writeTrace() = runBlocking {
        val arguments = InstrumentationRegistry.getArguments()
        applyEnvArgs(arguments)
        val model = arguments.getString("model") ?: error("model argument is missing")
        val label = arguments.getString("label") ?: "write-trace"
        val contextTokens = arguments.getString("ctx")?.toIntOrNull() ?: 4096
        val threads = arguments.getString("threads")?.toIntOrNull() ?: 6
        val maxTokens = arguments.getString("maxTokens")?.toIntOrNull() ?: 768
        val maxRounds = arguments.getString("maxRounds")?.toIntOrNull() ?: 5
        val device = arguments.getString("device")?.takeIf { it.isNotEmpty() && it != "CPU" }
        val prompt = (arguments.getString("prompt")
            ?: "Use write_file to create two files. First index.html: a short bistro page with a nav " +
            "and six menu cards, each repeating the classes card and menu-item. Then styles.css: rules " +
            "for body, nav, .menu-grid and repeated .card rules. Do not use run_command. After both " +
            "files are saved, reply done.").replace('~', ' ')
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.filesDir, "write-trace-project").apply { deleteRecursively(); mkdirs() }
        val project = DirectoryProject(root)
        val preview = Preview(project)
        val llama = NativeLlama(context.applicationInfo.nativeLibraryDir, contextTokens, threads)
        if (device != null) {
            llama.device = device
            llama.gpuLayers = 99
        }
        llama.greedy = true
        llama.lookaheadRows = arguments.getString("lookahead")?.toIntOrNull() ?: 0
        llama.lookaheadMode = arguments.getString("mode") ?: "replay"
        val loadStarted = System.currentTimeMillis()
        llama.load(model)
        val loadMs = System.currentTimeMillis() - loadStarted
        Log.i(
            "GetoUiBench",
            "WRITE_CONFIG label=$label ctx=$contextTokens threads=$threads maxTokens=$maxTokens " +
                "maxRounds=$maxRounds greedy=true lookahead=${llama.lookaheadRows} mode=${llama.lookaheadMode} " +
                "device=${device ?: "CPU"}",
        )
        val traced = TracingLlm(llama)
        val effects = mutableListOf<Pair<String, Boolean>>()
        val agent = Agent(
            llm = traced,
            tools = listOf(WriteFileTool(project), PreviewTool(project, preview)),
            maxRounds = maxRounds,
            maxTokens = maxTokens,
            enableThinking = false,
            onEvent = { event ->
                if (event is AgentEvent.ToolRan) effects += event.name to event.result.ok
            },
            approve = { true },
        )
        val history = mutableListOf<Message>()
        val started = System.currentTimeMillis()
        val reply = runCatching { agent.turn(history, prompt) }.getOrElse { "ERROR: ${it.message}" }
        val elapsed = System.currentTimeMillis() - started
        val out = File(context.getExternalFilesDir(null) ?: context.filesDir, "uibench-out").apply {
            deleteRecursively()
            mkdirs()
        }
        val tokenFile = File(out, "tokens.jsonl")
        tokenFile.writeText(tokenTrace(traced.generations, effects))
        val files = listing(root)
        Log.i(
            "GetoUiBench",
            "WRITE_DONE label=$label ms=$elapsed loadMs=$loadMs rounds=${traced.generations.size} " +
                "files=${files.size} reply=${reply.replace('\n', ' ').take(120)} path=${tokenFile.absolutePath}",
        )
        Log.i("GetoUiBench", "WRITE_FILES ${files.joinToString(" | ")}")
        preview.close()
        llama.unload()
    }

    /**
     * Bounded exhaustion fixture: an oversized write is cut at the context limit, so the
     * agent must fail explicitly with the round, prompt size, remaining budget and
     * truncation, leave no partial file and never retry; a fitting control still writes and
     * previews.
     */
    @Test
    fun exhaustedWriteFixture() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val exactRoot = File(context.cacheDir, "fixture-exact").apply { deleteRecursively(); mkdirs() }
        val exactProject = DirectoryProject(exactRoot)
        val exactPreview = Preview(exactProject)
        val cut = Reply(
            toolCalls = listOf(ToolInvocation("write_file", "{}", "c1")),
            promptTokens = 15484,
            contextTokens = 16384,
            outputBudget = 900,
            generatedTokens = 900,
            truncated = true,
            contextLimited = true,
        )
        val exactLlm = ScriptedLlm(cut, Reply(content = "never reached"))
        val exactAgent = Agent(
            llm = exactLlm,
            tools = listOf(WriteFileTool(exactProject), PreviewTool(exactProject, exactPreview)),
            maxRounds = 4,
        )
        val failure = exactAgent.turn(mutableListOf(), "write a large page")
        check(exactLlm.prompts.size == 1) { "the exhausted write was retried" }
        check(exactProject.list("").isEmpty()) { "a partial file was written" }
        check(failure.contains("round 1") && failure.contains("15484")) { "failure lacks context: $failure" }
        check(failure.contains("900") && failure.contains("truncated")) { "failure lacks truncation: $failure" }
        Log.i("GetoUiBench", "FIXTURE oversized pass=1 reply=${failure.replace('\n', ' ').take(200)}")
        exactPreview.close()

        val fitRoot = File(context.cacheDir, "fixture-fit").apply { deleteRecursively(); mkdirs() }
        val fitProject = DirectoryProject(fitRoot)
        val fitPreview = Preview(fitProject)
        val fitLlm = ScriptedLlm(
            Reply(toolCalls = listOf(ToolInvocation("write_file", "{\"path\":\"index.html\",\"content\":\"<h1>ok</h1>\"}", "c1"))),
            Reply(toolCalls = listOf(ToolInvocation("preview", "{\"path\":\"index.html\"}", "c2"))),
            Reply(content = "done"),
        )
        val fitAgent = Agent(
            llm = fitLlm,
            tools = listOf(WriteFileTool(fitProject), PreviewTool(fitProject, fitPreview)),
            maxRounds = 4,
        )
        val done = fitAgent.turn(mutableListOf(), "write a small page")
        check(fitProject.read("index.html") == "<h1>ok</h1>") { "fitting control did not write" }
        check(fitPreview.url.value != null) { "fitting control did not preview" }
        check(done == "done") { "fitting control reply was $done" }
        Log.i("GetoUiBench", "FIXTURE fit pass=1")
        fitPreview.close()
    }

    /** Verifies bundled static arm64 BusyBox (`libbusybox.so`) executes cleanly at targetSdk 36 without Termux. */
    @Test
    fun localShellSmoke() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.filesDir, "local-shell-smoke").apply { deleteRecursively(); mkdirs() }
        val shell = io.github.mrjones123.geto.shell.LocalShell(
            context.applicationInfo.nativeLibraryDir,
            File(context.filesDir, "bin"),
        )
        val r1 = shell.run("echo 'alpha\nbeta\ngamma' > f.txt && grep beta f.txt && sed 's/beta/BETA/' f.txt | wc -l", root.absolutePath, 15)
        Log.i("GetoUiBench", "LOCALSHELL r1 exit=${r1.exitCode} err=${r1.error} out=${r1.stdout.replace('\n', '|')} stderr=${r1.stderr}")
        check(r1.error == null && r1.exitCode == 0) { "LocalShell failed: $r1" }
        check(r1.stdout.contains("beta") && r1.stdout.contains("3")) { "Unexpected stdout: ${r1.stdout}" }
        val r2 = shell.run("which sh && which grep && which sed && which awk && ls -la", root.absolutePath, 15)
        Log.i("GetoUiBench", "LOCALSHELL r2 exit=${r2.exitCode} out=${r2.stdout.replace('\n', '|')}")
        check(r2.error == null && r2.exitCode == 0) { "LocalShell applets check failed: $r2" }
    }
}
