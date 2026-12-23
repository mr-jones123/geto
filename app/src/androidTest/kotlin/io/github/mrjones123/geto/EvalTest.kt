package io.github.mrjones123.geto

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.mrjones123.geto.agent.DeleteFileTool
import io.github.mrjones123.geto.agent.ListFilesTool
import io.github.mrjones123.geto.agent.Message
import io.github.mrjones123.geto.agent.PreviewTool
import io.github.mrjones123.geto.agent.Prompt
import io.github.mrjones123.geto.agent.Wire
import io.github.mrjones123.geto.agent.ReadFileTool
import io.github.mrjones123.geto.agent.Role
import io.github.mrjones123.geto.agent.RunCommandTool
import io.github.mrjones123.geto.agent.SearchFilesTool
import io.github.mrjones123.geto.agent.WriteFileTool
import io.github.mrjones123.geto.llm.NativeLlama
import io.github.mrjones123.geto.preview.Preview
import io.github.mrjones123.geto.project.DirectoryProject
import io.github.mrjones123.geto.shell.Shell
import io.github.mrjones123.geto.shell.ShellResult
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * The 12 tasks from docs/tool-call-eval.md, one generation each.
 *
 * adb shell am instrument -w -e model /path/model.gguf -e runs 2 \
 *   -e class io.github.mrjones123.geto.EvalTest \
 *   io.github.mrjones123.geto.test/androidx.test.runner.AndroidJUnitRunner
 *
 * One GetoEval line per task: kind (Call/Broken/None), tool, args, pass, timings.
 */
@RunWith(AndroidJUnit4::class)
class EvalTest {
    private class RecordingShell : Shell {
        val commands = mutableListOf<String>()
        override val installed: Boolean = true
        override fun permissionGranted(): Boolean = true
        override suspend fun run(command: String, workdir: String, timeoutSeconds: Int): ShellResult {
            commands += "$command|$workdir"
            return ShellResult("(recorded)", "", 0, null)
        }
    }

    private data class Task(
        val id: String,
        val prompt: String,
        val tool: String?,
        val check: (Map<String, String>) -> Boolean = { true },
    )

    private val tasks = listOf(
        Task("list_01", "What files are in the project?", "list_files") {
            it["path"].isNullOrBlank()
        },
        Task("list_02", "List what is inside the site folder.", "list_files") {
            it["path"] == "site"
        },
        Task("read_01", "Read index.html.", "read_file") {
            it["path"] == "index.html"
        },
        Task("read_02", "Show me lines 5 to 15 of app.js.", "read_file") {
            it["path"] == "app.js" && it["offset"] == "5" && it["limit"] == "11"
        },
        Task("write_01", "Create index.html with a heading Hello and a paragraph in a class called hero.", "write_file") {
            val content = it["content"].orEmpty()
            it["path"] == "index.html" && content.contains("<h1") && content.contains("Hello") &&
                content.contains("class=\"hero\"")
        },
        Task("write_02", "Write styles.css so the body has a dark background and white text.", "write_file") {
            val content = it["content"].orEmpty()
            it["path"] == "styles.css" && content.contains("background") && content.contains("color")
        },
        Task("write_03", "Update app.js so it logs ready to the console.", "write_file") {
            it["path"] == "app.js" && it["content"].orEmpty().contains("ready")
        },
        Task("search_01", "Where in the project is the text coffee used?", "search_files") {
            it["query"] == "coffee"
        },
        Task("delete_01", "Delete old.html from the project.", "delete_file") {
            it["path"] == "old.html"
        },
        Task("shell_01", "Install the Vite vanilla template into the site folder with npm.", "run_command") {
            val command = it["command"].orEmpty()
            command.contains("npm create vite") && command.contains("vanilla") && it["workdir"] == "site"
        },
        Task("preview_01", "Show me the page in the app.", "preview") {
            it["path"] == "index.html"
        },
        Task("none_01", "What does CSS stand for?", null),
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
        val maxTokens = arguments.getString("maxTokens")?.toIntOrNull() ?: 256
        val thinking = arguments.getString("thinking") != "0"
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.filesDir, "eval-project")

        val llm = NativeLlama(context.applicationInfo.nativeLibraryDir, 4096, 6)
        llm.load(model)

        val only = arguments.getString("only")?.split(',')?.map { it.trim() }?.toSet()
        for (run in 0 until runs) {
            for (task in tasks) {
                if (only != null && task.id !in only) continue
                seed(root)
                val shell = RecordingShell()
                val project = DirectoryProject(root)
                val preview = Preview(project)
                val tools = listOf(
                    ListFilesTool(project),
                    ReadFileTool(project),
                    WriteFileTool(project),
                    DeleteFileTool(project),
                    SearchFilesTool(project),
                    RunCommandTool(project, shell),
                    PreviewTool(project, preview),
                )
                val messages = listOf(
                    Message(Role.SYSTEM, Prompt.system()),
                    Message(Role.USER, task.prompt),
                )
                val started = System.currentTimeMillis()
                val reply = llm.generate(messages, tools.map { it.spec }, maxTokens, thinking) {}
                val elapsed = System.currentTimeMillis() - started
                val invocation = reply.toolCalls.firstOrNull()
                val tool = invocation?.name.orEmpty()
                val args = invocation?.let { Wire.argsMap(it.arguments) } ?: emptyMap()
                val kind = if (invocation != null) "Call" else "None"
                val pass = if (task.tool == null) {
                    reply.toolCalls.isEmpty()
                } else {
                    invocation != null && tool == task.tool && task.check(args)
                }
                var executed = ""
                if (invocation != null) {
                    val chosen = tools.firstOrNull { it.spec.name == invocation.name }
                    if (chosen != null) {
                        if (chosen.asks) {
                            executed = "recorded"
                        } else {
                            val result = runCatching { chosen.run(args) }
                            executed = if (result.getOrNull()?.ok == true) "ok" else "fail"
                        }
                    }
                }
                val stats = llm.lastStats
                val argsText = args.toString().replace('\n', ' ').take(600)
                Log.i(
                    "GetoEval",
                    "EVAL model=$modelName run=$run task=${task.id} kind=$kind tool=$tool " +
                        "pass=${if (pass) 1 else 0} ms=$elapsed ttftMs=${"%.1f".format(stats?.ttftMs ?: 0.0)} " +
                        "decodeTps=${"%.2f".format(stats?.decodeTps ?: 0.0)} tokens=${stats?.tokens ?: 0} " +
                        "executed=$executed args=$argsText reply=" +
                        (reply.content + " || " + reply.reasoning + " || " + reply.toolCalls.joinToString(";") { it.name + ":" + it.arguments })
                            .replace('\n', ' ').replace('\r', ' ').take(1200),
                )
                preview.close()
            }
        }
        llm.unload()
    }
}
