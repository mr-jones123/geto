package io.github.alpharomercoma.kiln.agent

import io.github.alpharomercoma.kiln.preview.Preview
import io.github.alpharomercoma.kiln.project.Project
import io.github.alpharomercoma.kiln.project.ProjectException
import io.github.alpharomercoma.kiln.project.projectSegments
import io.github.alpharomercoma.kiln.shell.Shell
import io.github.alpharomercoma.kiln.shell.ShellResult
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Lists what is in the project folder. */
class ListFilesTool(private val project: Project) : Tool {
    override val name = "list_files"
    override val description = "Lists the files and folders in the project folder."
    override val parameters = "{\"path\": \"string, optional subfolder; empty for the whole project\"}"

    override suspend fun run(args: JsonObject): ToolResult {
        val path = args.str("path").orEmpty()
        return try {
            val entries = project.list(path)
            if (entries.isEmpty()) return ToolResult("The folder \"${path.ifEmpty { "project" }}\" is empty.")
            val shown = entries.take(200)
            val lines = shown.joinToString("\n") { e ->
                if (e.isDirectory) "${e.path}/" else "${e.path}  ${e.sizeBytes} bytes"
            }
            val more = if (entries.size > shown.size) "\n(${entries.size - shown.size} more entries not shown)" else ""
            ToolResult(lines + more)
        } catch (e: ProjectException) {
            ToolResult(e.message ?: "Could not list files.", ok = false)
        }
    }
}

/** Reads one text file, a window of lines at a time. */
class ReadFileTool(private val project: Project) : Tool {
    override val name = "read_file"
    override val description = "Reads one text file in the project folder."
    override val parameters =
        "{\"path\": \"string, e.g. index.html\", \"offset\": \"integer, optional first line, default 1\", " +
            "\"limit\": \"integer, optional number of lines, default 200\"}"

    override suspend fun run(args: JsonObject): ToolResult {
        val path = args.str("path") ?: return ToolResult("read_file needs a path.", ok = false)
        return try {
            val content = project.read(path)
            val lines = content.split("\n")
            val offset = (args.int("offset") ?: 1).coerceAtLeast(1)
            val limit = (args.int("limit") ?: 200).coerceIn(1, 2000)
            val from = offset - 1
            if (from >= lines.size) return ToolResult("There are only ${lines.size} lines in $path.")
            val slice = lines.subList(from, minOf(lines.size, from + limit))
            val header = "Lines ${from + 1}-${from + slice.size} of ${lines.size} in $path:\n"
            ToolResult(header + slice.joinToString("\n"))
        } catch (e: ProjectException) {
            ToolResult(e.message ?: "Could not read $path.", ok = false)
        }
    }
}

/** Writes one text file whole, creating folders as needed. */
class WriteFileTool(private val project: Project) : Tool {
    override val name = "write_file"
    override val description =
        "Writes a text file in the project folder, creating folders as needed. The whole file is replaced."
    override val parameters = "{\"path\": \"string, e.g. index.html\", \"content\": \"string, the whole file\"}"

    override suspend fun run(args: JsonObject): ToolResult {
        val path = args.str("path") ?: return ToolResult("write_file needs a path.", ok = false)
        val content = (args["content"] as? JsonPrimitive)?.contentOrNull ?: ""
        return try {
            project.write(path, content)
            ToolResult("Saved $path (${content.length} characters).")
        } catch (e: ProjectException) {
            ToolResult(e.message ?: "Could not write $path.", ok = false)
        }
    }
}

/** Runs one command in Termux inside the project folder. Always asks the user first. */
class RunCommandTool(private val project: Project, private val shell: Shell) : Tool {
    override val name = "run_command"
    override val description =
        "Runs one shell command in Termux on this phone, inside the project folder. Use it for npm, " +
            "npx, node, python, vite, astro or git. Commands must be non-interactive: no prompts, " +
            "editors, or servers left in the foreground. After a build, call preview on the built page."
    override val parameters =
        "{\"command\": \"string, the shell command\", \"workdir\": \"string, optional subfolder of the project\", " +
            "\"timeout_seconds\": \"integer, optional, default 120, max 600\"}"

    override val asks = true

    override suspend fun run(args: JsonObject): ToolResult {
        val command = args.str("command")?.trim().orEmpty()
        if (command.isEmpty()) return ToolResult("run_command needs a command.", ok = false)
        val root = project.realPath() ?: return ToolResult(
            "The project folder is not on this phone's storage (for example it is in a cloud " +
                "provider), so Termux cannot reach it. Pick a folder under Documents or Download.",
            ok = false,
        )
        val workdirArg = args.str("workdir").orEmpty()
        val segments = projectSegments(workdirArg)
            ?: return ToolResult("\"$workdirArg\" is not a path inside the project folder.", ok = false)
        if (segments.isNotEmpty() && !project.isDirectory(segments.joinToString("/"))) {
            return ToolResult("There is no folder called \"$workdirArg\" in the project.", ok = false)
        }
        val workdir = if (segments.isEmpty()) root else root + "/" + segments.joinToString("/")
        val timeout = (args.int("timeout_seconds") ?: DEFAULT_TIMEOUT).coerceIn(1, MAX_TIMEOUT)
        return formatShell(shell.run(command, workdir, timeout), timeout)
    }

    companion object {
        const val DEFAULT_TIMEOUT = 120
        const val MAX_TIMEOUT = 600
    }
}

/** Turns what Termux said into text a small model can act on, bounded in size. */
internal fun formatShell(result: ShellResult, timeoutSeconds: Int, maxChars: Int = 6000): ToolResult {
    result.error?.let { return ToolResult("run_command failed: $it", ok = false) }
    val exit = result.exitCode
    val text = buildString {
        append("exit code ${exit ?: "unknown"}")
        if (exit == 124) append(" (stopped at the $timeoutSeconds second timeout)")
        append('\n')
        if (result.stdout.isNotBlank()) append("stdout:\n").append(result.stdout.trimEnd()).append('\n')
        if (result.stderr.isNotBlank()) append("stderr:\n").append(result.stderr.trimEnd()).append('\n')
        if (result.stdout.isBlank() && result.stderr.isBlank()) append("(no output)\n")
    }.trimEnd()
    return ToolResult(truncateMiddle(text, maxChars), ok = exit == 0)
}

/** Keeps the head and the tail of a long output, where the error and the prompt usually are. */
internal fun truncateMiddle(text: String, max: Int): String {
    if (text.length <= max) return text
    val head = max * 2 / 3
    val tail = max - head
    val cut = text.length - head - tail
    return text.substring(0, head) + "\n... $cut characters cut ...\n" + text.substring(text.length - tail)
}

/** Shows a page of the project to the user, live. */
class PreviewTool(private val project: Project, private val preview: Preview) : Tool {
    override val name = "preview"
    override val description = "Shows a page of the project to the user in the app. Later saves reload it."
    override val parameters =
        "{\"path\": \"string, the html file relative to the project, e.g. index.html\"}"

    override suspend fun run(args: JsonObject): ToolResult {
        val path = args.str("path") ?: "index.html"
        return try {
            ToolResult(preview.show(path))
        } catch (e: ProjectException) {
            ToolResult(e.message ?: "Could not show $path.", ok = false)
        }
    }
}
