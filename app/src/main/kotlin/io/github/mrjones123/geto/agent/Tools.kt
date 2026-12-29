package io.github.mrjones123.geto.agent

import io.github.mrjones123.geto.preview.Preview
import io.github.mrjones123.geto.project.Project
import io.github.mrjones123.geto.project.ProjectException
import io.github.mrjones123.geto.project.ProjectFile
import io.github.mrjones123.geto.project.projectSegments
import io.github.mrjones123.geto.shell.Shell
import io.github.mrjones123.geto.shell.ShellResult

/** Lists what is in the project folder. */
class ListFilesTool(private val project: Project) : Tool {
    override val spec = ToolSpec(
        name = "list_files",
        summary = "Lists the files and folders in the project folder.",
        args = listOf(ArgSpec("path", ArgType.LINE, required = false, note = "optional subfolder")),
    )

    override suspend fun run(args: Map<String, String>): ToolResult {
        val path = args["path"].orEmpty()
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
    override val spec = ToolSpec(
        name = "read_file",
        summary = "Reads one text file in the project folder.",
        args = listOf(
            ArgSpec("path", ArgType.LINE, required = true, note = "e.g. index.html"),
            ArgSpec("offset", ArgType.INTEGER, required = false, note = "first line, default 1"),
            ArgSpec("limit", ArgType.INTEGER, required = false, note = "line count, default 200"),
        ),
    )

    override suspend fun run(args: Map<String, String>): ToolResult {
        val path = args["path"] ?: return ToolResult("read_file needs a path.", ok = false)
        return try {
            val content = project.read(path)
            val lines = content.split("\n")
            val offset = (args["offset"]?.toIntOrNull() ?: 1).coerceAtLeast(1)
            val limit = (args["limit"]?.toIntOrNull() ?: 200).coerceIn(1, 2000)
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
    override val spec = ToolSpec(
        name = "write_file",
        summary = "Writes a text file in the project folder, creating folders as needed. Replaces the whole file.",
        args = listOf(
            ArgSpec("path", ArgType.LINE, required = true, note = "e.g. index.html"),
            ArgSpec("content", ArgType.TEXT, required = true, note = "the whole file"),
        ),
    )

    override suspend fun run(args: Map<String, String>): ToolResult {
        val path = args["path"] ?: return ToolResult("write_file needs a path.", ok = false)
        val content = args["content"].orEmpty()
        return try {
            project.write(path, content)
            ToolResult("Saved $path (${content.length} characters).")
        } catch (e: ProjectException) {
            ToolResult(e.message ?: "Could not write $path.", ok = false)
        }
    }
}

/** Deletes one file in the project folder. */
class DeleteFileTool(private val project: Project) : Tool {
    override val spec = ToolSpec(
        name = "delete_file",
        summary = "Deletes a file in the project folder.",
        args = listOf(ArgSpec("path", ArgType.LINE, required = true, note = "the file to remove")),
    )

    override suspend fun run(args: Map<String, String>): ToolResult {
        val path = args["path"] ?: return ToolResult("delete_file needs a path.", ok = false)
        return try {
            project.delete(path)
            ToolResult("Deleted $path.")
        } catch (e: ProjectException) {
            ToolResult(e.message ?: "Could not delete $path.", ok = false)
        }
    }
}

/** Finds a text across the project files and prints the matching lines. */
class SearchFilesTool(private val project: Project) : Tool {
    override val spec = ToolSpec(
        name = "search_files",
        summary = "Finds a text in the files of the project folder. Prints matching lines as path:line: text.",
        args = listOf(
            ArgSpec("query", ArgType.LINE, required = true, note = "the text to find"),
            ArgSpec("path", ArgType.LINE, required = false, note = "optional subfolder"),
        ),
    )

    override suspend fun run(args: Map<String, String>): ToolResult {
        val query = args["query"]?.trim().orEmpty()
        if (query.isEmpty()) return ToolResult("search_files needs a query.", ok = false)
        val root = args["path"].orEmpty()
        if (projectSegments(root) == null) {
            return ToolResult("\"$root\" is not a path inside the project folder.", ok = false)
        }
        if (root.isNotEmpty() && !project.isDirectory(root)) {
            return ToolResult("There is no folder called \"$root\".", ok = false)
        }
        return try {
            val files = mutableListOf<ProjectFile>()
            collect(root, files, 0)
            val hits = mutableListOf<String>()
            for (file in files) {
                if (hits.size >= MAX_HITS) break
                if (file.sizeBytes > MAX_FILE_BYTES) continue
                val text = runCatching { project.read(file.path) }.getOrNull() ?: continue
                for ((index, line) in text.lineSequence().withIndex()) {
                    if (line.contains(query, ignoreCase = true)) {
                        hits += "${file.path}:${index + 1}: ${line.trim().take(200)}"
                        if (hits.size >= MAX_HITS) break
                    }
                }
            }
            if (hits.isEmpty()) return ToolResult("No file contains \"$query\".")
            val more = if (hits.size >= MAX_HITS) "\n(more matches not shown)" else ""
            ToolResult(hits.joinToString("\n") + more)
        } catch (e: ProjectException) {
            ToolResult(e.message ?: "Could not search.", ok = false)
        }
    }

    private fun collect(path: String, out: MutableList<ProjectFile>, depth: Int) {
        if (depth > 6) return
        val entries = try {
            project.list(path)
        } catch (e: ProjectException) {
            return
        }
        for (entry in entries) {
            if (entry.isDirectory) {
                if (entry.path.substringAfterLast('/') in SKIP) continue
                collect(entry.path, out, depth + 1)
            } else {
                out += entry
            }
        }
    }

    companion object {
        private val SKIP = setOf("node_modules", ".git")
        private const val MAX_HITS = 40
        private const val MAX_FILE_BYTES = 300_000L
    }
}

/** Runs one command in Termux inside the project folder. Always asks the user first. */
class RunCommandTool(private val project: Project, private val shell: Shell) : Tool {
    override val spec = ToolSpec(
        name = "run_command",
        summary = "Runs one shell command in Termux on this phone, inside the project folder. Use it for npm, " +
            "npx, node, python, vite, astro or git. Commands must be non-interactive: no prompts, " +
            "editors, or servers left in the foreground. After a build, call preview on the built page.",
        args = listOf(
            ArgSpec("command", ArgType.LINE, required = true, note = "the shell command"),
            ArgSpec("workdir", ArgType.LINE, required = false, note = "optional subfolder of the project"),
            ArgSpec("timeout_seconds", ArgType.INTEGER, required = false, note = "default 120, max 600"),
        ),
    )

    override val asks = true

    override suspend fun run(args: Map<String, String>): ToolResult {
        val command = args["command"]?.trim().orEmpty()
        if (command.isEmpty()) return ToolResult("run_command needs a command.", ok = false)
        val root = project.realPath() ?: return ToolResult(
            "The project folder is not on this phone's storage (for example it is in a cloud " +
                "provider), so Termux cannot reach it. Pick a folder under Documents or Download.",
            ok = false,
        )
        val workdirArg = args["workdir"].orEmpty()
        val segments = projectSegments(workdirArg)
            ?: return ToolResult("\"$workdirArg\" is not a path inside the project folder.", ok = false)
        if (segments.isNotEmpty() && !project.isDirectory(segments.joinToString("/"))) {
            return ToolResult("There is no folder called \"$workdirArg\" in the project.", ok = false)
        }
        val workdir = if (segments.isEmpty()) root else root + "/" + segments.joinToString("/")
        val timeout = (args["timeout_seconds"]?.toIntOrNull() ?: DEFAULT_TIMEOUT).coerceIn(1, MAX_TIMEOUT)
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
    override val spec = ToolSpec(
        name = "preview",
        summary = "Shows a page of the project to the user in the app. Later saves reload it.",
        args = listOf(ArgSpec("path", ArgType.LINE, required = true, note = "e.g. index.html")),
    )

    override suspend fun run(args: Map<String, String>): ToolResult {
        val path = args["path"] ?: return ToolResult("preview needs a path, for example index.html.", ok = false)
        return try {
            ToolResult(preview.show(path))
        } catch (e: ProjectException) {
            ToolResult(e.message ?: "Could not show $path.", ok = false)
        }
    }
}


/** Surgical exact-match search-and-replace edit in one file (avoids rewriting whole files). */
class EditFileTool(private val project: Project) : Tool {
    override val spec = ToolSpec(
        name = "edit_file",
        summary = "Replaces one exact text block in an existing file. Prefer this over write_file for edits " +
            "so you don't rewrite the whole file.",
        args = listOf(
            ArgSpec("path", ArgType.LINE, required = true, note = "e.g. src/app.js"),
            ArgSpec("old_text", ArgType.TEXT, required = true, note = "exact existing snippet to replace"),
            ArgSpec("new_text", ArgType.TEXT, required = true, note = "replacement snippet"),
        ),
    )

    override suspend fun run(args: Map<String, String>): ToolResult {
        val path = args["path"] ?: return ToolResult("edit_file needs a path.", ok = false)
        val oldText = args["old_text"] ?: return ToolResult("edit_file needs old_text.", ok = false)
        val newText = args["new_text"].orEmpty()
        if (oldText.isEmpty()) return ToolResult("old_text cannot be empty.", ok = false)
        return try {
            val current = project.read(path)
            val first = current.indexOf(oldText)
            if (first < 0) return ToolResult("old_text was not found in $path.", ok = false)
            if (current.indexOf(oldText, startIndex = first + 1) >= 0) {
                return ToolResult("old_text matched multiple places in $path. Include more surrounding context.", ok = false)
            }
            val updated = current.substring(0, first) + newText + current.substring(first + oldText.length)
            project.write(path, updated)
            ToolResult("Edited $path (${oldText.length} -> ${newText.length} chars).")
        } catch (e: ProjectException) {
            ToolResult(e.message ?: "Could not edit $path.", ok = false)
        }
    }
}

/** Runs pure-JVM Git commands (init, status, diff, add, commit, log, branch, checkout, pull, push). */
class GitTool(
    private val project: Project,
    private val tokenProvider: () -> String? = { null },
) : Tool {
    override val spec = ToolSpec(
        name = "git",
        summary = "Runs Git in the project folder without Termux. Supports: init, status, diff, add, " +
            "commit -m \"...\", log, branch, checkout -b <name>, clone, pull, push.",
        args = listOf(
            ArgSpec("command", ArgType.LINE, required = true, note = "e.g. status, add ., commit -m \"init\""),
        ),
    )

    override suspend fun run(args: Map<String, String>): ToolResult {
        val command = args["command"]?.trim().orEmpty()
        if (command.isEmpty()) return ToolResult("git needs a command.", ok = false)
        val root = project.realPath()
            ?: return ToolResult("Git needs a local project folder (not a cloud SAF folder).", ok = false)
        val (ok, output) = io.github.mrjones123.geto.git.GitRunner.run(java.io.File(root), command, tokenProvider())
        return ToolResult(output, ok = ok)
    }
}

/** Scaffolds a zero-build modern ES-Module web app ready for instant PreviewServer reload. */
class ScaffoldWebTool(private val project: Project) : Tool {
    override val spec = ToolSpec(
        name = "scaffold_web",
        summary = "Creates a clean zero-build ES-Module starter web project (index.html, src/styles.css, " +
            "src/app.js, .gitignore) with no npm install needed. Call preview on index.html after editing.",
        args = listOf(
            ArgSpec("title", ArgType.LINE, required = false, note = "page title, default Geto App"),
        ),
    )

    override suspend fun run(args: Map<String, String>): ToolResult {
        val title = args["title"]?.trim().orEmpty().ifEmpty { "Geto App" }
        return try {
            project.write(
                "index.html",
                """
                <!doctype html>
                <html lang="en">
                <head>
                  <meta charset="utf-8" />
                  <meta name="viewport" content="width=device-width, initial-scale=1.0" />
                  <title>$title</title>
                  <link rel="stylesheet" href="src/styles.css" />
                </head>
                <body>
                  <div id="app"></div>
                  <script type="module" src="src/app.js"></script>
                </body>
                </html>
                """.trimIndent(),
            )
            project.write(
                "src/styles.css",
                """
                :root { --bg: #0b0b0c; --fg: #f5f5f5; --muted: #a1a1aa; --card: #18181b; --line: #27272a; }
                * { box-sizing: border-box; }
                body { margin: 0; font-family: system-ui, -apple-system, sans-serif; background: var(--bg); color: var(--fg); }
                main { max-width: 960px; margin: 0 auto; padding: 32px 20px; }
                """.trimIndent(),
            )
            project.write(
                "src/app.js",
                """
                const root = document.getElementById("app");
                root.innerHTML = `<main><h1>$title</h1><p>Edit <code>src/app.js</code> and <code>src/styles.css</code>.</p></main>`;
                """.trimIndent(),
            )
            project.write(".gitignore", "node_modules/\n.DS_Store\n")
            ToolResult("Scaffolded zero-build ESM web starter: index.html, src/styles.css, src/app.js, .gitignore.")
        } catch (e: ProjectException) {
            ToolResult(e.message ?: "Could not scaffold project.", ok = false)
        }
    }
}
