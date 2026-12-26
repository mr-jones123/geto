package io.github.mrjones123.geto

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.mrjones123.geto.agent.Agent
import io.github.mrjones123.geto.agent.AgentEvent
import io.github.mrjones123.geto.agent.DeleteFileTool
import io.github.mrjones123.geto.agent.ListFilesTool
import io.github.mrjones123.geto.agent.Message
import io.github.mrjones123.geto.agent.PreviewTool
import io.github.mrjones123.geto.agent.ReadFileTool
import io.github.mrjones123.geto.agent.RunCommandTool
import io.github.mrjones123.geto.agent.SearchFilesTool
import io.github.mrjones123.geto.agent.Tool
import io.github.mrjones123.geto.agent.ToolResult
import io.github.mrjones123.geto.agent.WriteFileTool
import io.github.mrjones123.geto.llm.NativeLlama
import io.github.mrjones123.geto.preview.Preview
import io.github.mrjones123.geto.project.DirectoryProject
import io.github.mrjones123.geto.shell.Shell
import io.github.mrjones123.geto.shell.ShellResult
import kotlinx.coroutines.runBlocking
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
    private class RecordingShell(private val shim: File) : Shell {
        val commands = mutableListOf<String>()
        override val installed: Boolean = true
        override fun permissionGranted(): Boolean = true
        override suspend fun run(command: String, workdir: String, timeoutSeconds: Int): ShellResult {
            commands += "$command|$workdir"
            return evalShell(command, workdir, timeoutSeconds, shim)
        }
    }

    private class RecordingTool(
        private val delegate: Tool,
        private val calls: MutableList<Pair<String, Map<String, String>>>,
    ) : Tool {
        override val spec = delegate.spec
        override val asks = delegate.asks
        override suspend fun run(args: Map<String, String>): ToolResult {
            calls += spec.name to args
            return delegate.run(args)
        }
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
            .append("maxTokens=$maxTokens maxRounds=$maxRounds thinking=$thinking device=${device ?: "CPU"}\n")
        transcript.append("PROMPT:\n$prompt\n")

        val llm = NativeLlama(context.applicationInfo.nativeLibraryDir, contextTokens, threads)
        if (device != null) {
            llm.device = device
            llm.gpuLayers = 99
        }
        val loadStarted = System.currentTimeMillis()
        llm.load(model)
        val loadMs = System.currentTimeMillis() - loadStarted
        Log.i("GetoUiBench", "LOAD model=$label ms=$loadMs ctx=$contextTokens threads=$threads device=${device ?: "CPU"}")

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
            val stats = llm.lastStats?.line() ?: "no stats"
            Log.i("GetoUiBench", "ROUND $round reason=$reason ms=$elapsed chars=${raw.length} $stats $extra")
            transcript.append("\n--- ROUND $round reason=$reason ms=$elapsed $stats $extra ---\n")
            transcript.append(raw.toString()).append('\n')
            raw.clear()
            roundStarted = System.currentTimeMillis()
        }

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
        val out = File(context.getExternalFilesDir(null), "uibench-out")
        out.deleteRecursively()
        copyTree(root, File(out, "site"), setOf("node_modules", ".git"))
        transcriptFile.copyTo(File(out, "transcript.txt"), overwrite = true)
        Log.i("GetoUiBench", "OUT ${out.absolutePath}")

        preview.close()
        llm.unload()
    }
}
