package io.github.mrjones123.geto

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.mrjones123.geto.agent.Agent
import io.github.mrjones123.geto.agent.DeleteFileTool
import io.github.mrjones123.geto.agent.ListFilesTool
import io.github.mrjones123.geto.agent.PreviewTool
import io.github.mrjones123.geto.agent.ReadFileTool
import io.github.mrjones123.geto.agent.RunCommandTool
import io.github.mrjones123.geto.agent.SearchFilesTool
import io.github.mrjones123.geto.agent.Tool
import io.github.mrjones123.geto.agent.ToolResult
import io.github.mrjones123.geto.agent.WriteFileTool
import io.github.mrjones123.geto.eval.cssBodyDarkWithLightText
import io.github.mrjones123.geto.eval.htmlHasClass
import io.github.mrjones123.geto.eval.htmlHasHeading
import io.github.mrjones123.geto.eval.jsLogs
import io.github.mrjones123.geto.llm.NativeLlama
import io.github.mrjones123.geto.preview.Preview
import io.github.mrjones123.geto.project.DirectoryProject
import io.github.mrjones123.geto.shell.Shell
import io.github.mrjones123.geto.shell.ShellResult
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * The 12 tasks from docs/tool-call-eval.md, each driven through the real Agent loop on a
 * seeded fixture and graded on the end state (and on the tool calls it made).
 *
 * adb shell am instrument -w -e model /path/model.gguf -e runs 1 -e maxTokens 1024 \
 *   -e class io.github.mrjones123.geto.EvalTest \
 *   io.github.mrjones123.geto.test/androidx.test.runner.AndroidJUnitRunner
 */
/** Runs an eval `run_command` with `sh` in the project folder, the way Termux would run it. */
internal fun evalShell(command: String, workdir: String, timeoutSeconds: Int, shim: File): ShellResult {
    val dir = File(workdir)
    if (!dir.isDirectory) return ShellResult("", "", null, "no such folder: $workdir")
    return try {
        val script = ". '" + shim.absolutePath + "'\n" + command
        val process = ProcessBuilder("/system/bin/sh", "-c", script).directory(dir).start()
        val out = StringBuilder()
        val err = StringBuilder()
        val readOut = Thread { process.inputStream.bufferedReader().forEachLine { out.appendLine(it) } }
        val readErr = Thread { process.errorStream.bufferedReader().forEachLine { err.appendLine(it) } }
        readOut.start()
        readErr.start()
        if (!process.waitFor(timeoutSeconds.toLong(), TimeUnit.SECONDS)) {
            process.destroyForcibly()
            readOut.join(2000)
            readErr.join(2000)
            return ShellResult(out.toString().trimEnd(), err.toString().trimEnd(), 124, null)
        }
        readOut.join(2000)
        readErr.join(2000)
        ShellResult(out.toString().trimEnd(), err.toString().trimEnd(), process.exitValue(), null)
    } catch (e: Exception) {
        ShellResult("", "", null, e.message)
    }
}

@RunWith(AndroidJUnit4::class)
class EvalTest {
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

    private class Context(
        val calls: List<Pair<String, Map<String, String>>>,
        val project: DirectoryProject,
        val shell: RecordingShell,
        val preview: Preview,
    )

    private data class Task(val id: String, val prompt: String, val verify: (Context) -> Boolean)

    private fun called(ctx: Context, name: String, check: (Map<String, String>) -> Boolean = { true }): Boolean =
        ctx.calls.any { it.first == name && check(it.second) }

    private val tasks = listOf(
        Task("list_01", "What files are in the project?") {
            called(it, "list_files") { a -> a["path"].isNullOrBlank() }
        },
        Task("list_02", "List what is inside the site folder.") {
            called(it, "list_files") { a -> a["path"] == "site" }
        },
        Task("read_01", "Read index.html.") {
            called(it, "read_file") { a -> a["path"] == "index.html" }
        },
        Task("read_02", "Show me lines 5 to 15 of app.js.") {
            called(it, "read_file") { a ->
                a["path"] == "app.js" && a["offset"] == "5" && a["limit"]?.toIntOrNull() in 11..15
            }
        },
        Task("write_01", "Create index.html with a heading Hello and a paragraph in a class called hero.") {
            val html = runCatching { it.project.read("index.html") }.getOrNull().orEmpty()
            htmlHasHeading(html, "Hello") && htmlHasClass(html, "hero")
        },
        Task("write_02", "Write styles.css so the body has a dark background and white text.") {
            cssBodyDarkWithLightText(runCatching { it.project.read("styles.css") }.getOrNull().orEmpty())
        },
        Task("write_03", "Update app.js so it logs ready to the console.") {
            jsLogs(runCatching { it.project.read("app.js") }.getOrNull().orEmpty(), "ready")
        },
        Task("search_01", "Where in the project is the text coffee used?") {
            called(it, "search_files") { a -> a["query"] == "coffee" }
        },
        Task("delete_01", "Delete old.html from the project.") {
            !it.project.exists("old.html")
        },
        Task("shell_01", "Install the Vite vanilla template into the site folder with npm.") {
            fun viteAt(prefix: String): Boolean = runCatching {
                it.project.read("$prefix/package.json").contains("vite") &&
                    it.project.read("$prefix/index.html").contains("/src/main.js") &&
                    it.project.exists("$prefix/src/main.js")
            }.getOrDefault(false)
            val subdirs = runCatching { it.project.list("site") }.getOrDefault(emptyList())
                .filter { f -> f.isDirectory }.map { f -> f.path }
            viteAt("site") || subdirs.any { d -> viteAt(d) }
        },
        Task("preview_01", "Show me the page in the app.") {
            it.calls.any { call -> call.first == "preview" && call.second["path"] == "index.html" }
        },
        Task("none_01", "What does CSS stand for?") {
            it.calls.isEmpty()
        },
    )

    private fun seed(root: File) {
        root.deleteRecursively()
        root.mkdirs()
        val project = DirectoryProject(root)
        project.write("index.html", "<h1>Hello</h1>\n<p class=\"intro\">A small page.</p>")
        project.write("styles.css", "body { color: #222; }")
        project.write("app.js", "console.log(\"hi\");")
        project.write("old.html", "<p>old</p>")
        project.write("menu.html", "<ul><li>coffee</li><li>tea</li></ul>")
        project.write("site/index.html", "<h1>Site</h1>")
    }

    @Test
    fun run() = runBlocking {
        val arguments = InstrumentationRegistry.getArguments()
        val model = arguments.getString("model") ?: error("model argument is missing")
        val modelName = arguments.getString("modelName") ?: model.substringAfterLast('/')
        val runs = arguments.getString("runs")?.toIntOrNull() ?: 1
        val maxTokens = arguments.getString("maxTokens")?.toIntOrNull() ?: 1024
        val thinking = arguments.getString("thinking") != "0"
        val only = arguments.getString("only")?.split(',')?.map { it.trim() }?.toSet()
        val maxRounds = arguments.getString("maxRounds")?.toIntOrNull() ?: 8
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.filesDir, "eval-project")

        val shim = File(context.filesDir, "eval-shim.sh")
        val testAssets = InstrumentationRegistry.getInstrumentation().context.assets
        shim.writeText(testAssets.open("eval-shim.sh").bufferedReader().use { it.readText() })
        val draft = arguments.getString("draft")
        val device = arguments.getString("device")?.takeIf { it.isNotEmpty() && it != "CPU" }
        val llm = NativeLlama(context.applicationInfo.nativeLibraryDir, 4096, 6)
        if (device != null) {
            llm.device = device
            llm.gpuLayers = 99
        }
        llm.draftPath = draft
        llm.load(model)

        for (run in 0 until runs) {
            for (task in tasks) {
                if (only != null && task.id !in only) continue
                seed(root)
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
                val agent = Agent(
                    llm = llm,
                    tools = tools,
                    maxRounds = maxRounds,
                    maxTokens = maxTokens,
                    enableThinking = thinking,
                    approve = { true },
                )
                val history = mutableListOf<io.github.mrjones123.geto.agent.Message>()
                val started = System.currentTimeMillis()
                val reply = runCatching { agent.turn(history, task.prompt) }
                    .getOrElse { "ERROR: ${it.message}" }
                val elapsed = System.currentTimeMillis() - started
                val ctx = Context(calls.toList(), project, shell, preview)
                val pass = task.verify(ctx)
                val callText = calls.joinToString(";") { (name, args) -> name + args.toString().take(120) }
                Log.i(
                    "GetoEval",
                    "EVAL model=$modelName run=$run task=${task.id} pass=${if (pass) 1 else 0} " +
                        "calls=${calls.size} ms=$elapsed callsList=[$callText] reply=" +
                        reply.replace('\n', ' ').replace('\r', ' ').take(300),
                )
                preview.close()
            }
        }
        llm.unload()
    }
}
