package io.github.alpharomercoma.geto.agent

import com.google.common.truth.Truth.assertThat
import io.github.alpharomercoma.geto.preview.Preview
import io.github.alpharomercoma.geto.project.DirectoryProject
import io.github.alpharomercoma.geto.project.Project
import io.github.alpharomercoma.geto.project.ProjectException
import io.github.alpharomercoma.geto.shell.Shell
import io.github.alpharomercoma.geto.shell.ShellResult
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

private class FakeShell(
    var result: ShellResult = ShellResult("ok", "", 0, null),
    var installedFlag: Boolean = true,
) : Shell {
    var lastCommand: String? = null
    var lastWorkdir: String? = null
    var lastTimeout: Int? = null
    override val installed: Boolean get() = installedFlag
    override fun permissionGranted(): Boolean = true
    override suspend fun run(command: String, workdir: String, timeoutSeconds: Int): ShellResult {
        lastCommand = command
        lastWorkdir = workdir
        lastTimeout = timeoutSeconds
        return result
    }
}

private fun args(vararg pairs: Pair<String, String>): JsonObject =
    buildJsonObject { pairs.forEach { (k, v) -> put(k, JsonPrimitive(v)) } }

class ToolsTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun project() = DirectoryProject(tmp.newFolder("proj"))

    @Test
    fun `list_files shows folders with a slash and files with a size`() = runTest {
        val project = project()
        project.write("index.html", "<html>")
        project.write("css/a.css", "body{}")
        val result = ListFilesTool(project).run(args())
        assertThat(result.ok).isTrue()
        assertThat(result.text).contains("css/")
        assertThat(result.text).contains("index.html")
    }

    @Test
    fun `read_file returns a window of lines and says which`() = runTest {
        val project = project()
        project.write("a.txt", (1..10).joinToString("\n") { "line $it" })
        val result = ReadFileTool(project).run(args("path" to "a.txt", "offset" to "3", "limit" to "2"))
        assertThat(result.text).contains("Lines 3-4 of 10")
        assertThat(result.text).contains("line 3")
        assertThat(result.text).contains("line 4")
        assertThat(result.text).doesNotContain("line 5")
    }

    @Test
    fun `read_file says when there is no such file`() = runTest {
        val result = ReadFileTool(project()).run(args("path" to "missing.html"))
        assertThat(result.ok).isFalse()
        assertThat(result.text).contains("no file")
    }

    @Test
    fun `write_file saves the whole content and creates folders`() = runTest {
        val project = project()
        val result = WriteFileTool(project).run(args("path" to "site/index.html", "content" to "<h1>hi</h1>"))
        assertThat(result.ok).isTrue()
        assertThat(project.read("site/index.html")).isEqualTo("<h1>hi</h1>")
    }

    @Test
    fun `write_file refuses a path that leaves the folder`() = runTest {
        val result = WriteFileTool(project()).run(args("path" to "../evil.txt", "content" to "x"))
        assertThat(result.ok).isFalse()
    }

    @Test
    fun `run_command runs in the project folder and returns the output`() = runTest {
        val project = project()
        val shell = FakeShell(ShellResult("installed 3 packages\n", "", 0, null))
        val result = RunCommandTool(project, shell).run(args("command" to "npm install"))
        assertThat(result.ok).isTrue()
        assertThat(result.text).contains("exit code 0")
        assertThat(result.text).contains("installed 3 packages")
        assertThat(shell.lastCommand).isEqualTo("npm install")
        assertThat(shell.lastWorkdir).isEqualTo(project.realPath())
        assertThat(shell.lastTimeout).isEqualTo(120)
    }

    @Test
    fun `run_command puts stderr in the text`() = runTest {
        val shell = FakeShell(ShellResult("", "boom", 1, null))
        val result = RunCommandTool(project(), shell).run(args("command" to "false"))
        assertThat(result.ok).isFalse()
        assertThat(result.text).contains("exit code 1")
        assertThat(result.text).contains("stderr:")
        assertThat(result.text).contains("boom")
    }

    @Test
    fun `run_command names a timeout stop`() = runTest {
        val shell = FakeShell(ShellResult("", "", 124, null))
        val result = RunCommandTool(project(), shell).run(args("command" to "sleep 999", "timeout_seconds" to "30"))
        assertThat(result.ok).isFalse()
        assertThat(result.text).contains("stopped at the 30 second timeout")
    }

    @Test
    fun `run_command clamps the timeout`() = runTest {
        val project = project()
        val shell = FakeShell()
        val tool = RunCommandTool(project, shell)
        tool.run(args("command" to "ls", "timeout_seconds" to "9999"))
        assertThat(shell.lastTimeout).isEqualTo(600)
        tool.run(args("command" to "ls", "timeout_seconds" to "0"))
        assertThat(shell.lastTimeout).isEqualTo(1)
    }

    @Test
    fun `run_command needs a command`() = runTest {
        val result = RunCommandTool(project(), FakeShell()).run(args())
        assertThat(result.ok).isFalse()
        assertThat(result.text).contains("needs a command")
    }

    @Test
    fun `run_command refuses a workdir outside the project`() = runTest {
        val result = RunCommandTool(project(), FakeShell()).run(args("command" to "ls", "workdir" to "../.."))
        assertThat(result.ok).isFalse()
    }

    @Test
    fun `run_command refuses a workdir that is not there`() = runTest {
        val result = RunCommandTool(project(), FakeShell()).run(args("command" to "ls", "workdir" to "nope"))
        assertThat(result.ok).isFalse()
        assertThat(result.text).contains("no folder")
    }

    @Test
    fun `run_command runs in a subfolder when asked`() = runTest {
        val project = project()
        project.write("site/index.html", "x")
        val shell = FakeShell()
        RunCommandTool(project, shell).run(args("command" to "ls", "workdir" to "site"))
        assertThat(shell.lastWorkdir).isEqualTo(project.realPath() + "/site")
    }

    @Test
    fun `run_command says so when the folder is not on this phone`() = runTest {
        val inner = project()
        val noPath = object : Project by inner {
            override fun realPath(): String? = null
        }
        val result = RunCommandTool(noPath, FakeShell()).run(args("command" to "ls"))
        assertThat(result.ok).isFalse()
        assertThat(result.text).contains("not on this phone")
    }

    @Test
    fun `run_command surfaces what Termux said when it refused`() = runTest {
        val shell = FakeShell(ShellResult("", "", null, "enable allow-external-apps"))
        val result = RunCommandTool(project(), shell).run(args("command" to "ls"))
        assertThat(result.ok).isFalse()
        assertThat(result.text).contains("enable allow-external-apps")
    }

    @Test
    fun `long output keeps the head and the tail and says what was cut`() {
        val text = "a".repeat(4000) + "MIDDLE" + "b".repeat(4000)
        val formatted = formatShell(ShellResult(text, "", 0, null), 60, maxChars = 200)
        assertThat(formatted.text.length).isLessThan(300)
        assertThat(formatted.text).contains("characters cut")
        assertThat(formatted.text).contains("aaaa")
        assertThat(formatted.text).contains("bbbb")
        assertThat(formatted.ok).isTrue()
    }

    @Test
    fun `preview starts the server and returns a loopback url`() = runTest {
        val project = project()
        project.write("index.html", "<html><body>hi</body></html>")
        val preview = Preview(project)
        val result = PreviewTool(project, preview).run(args("path" to "index.html"))
        assertThat(result.ok).isTrue()
        assertThat(result.text).contains("http://127.0.0.1:")
        assertThat(preview.url.value).contains("/index.html")
        preview.close()
    }

    @Test
    fun `preview says when the page is not written yet`() = runTest {
        val project = project()
        val preview = Preview(project)
        val result = PreviewTool(project, preview).run(args("path" to "index.html"))
        assertThat(result.ok).isFalse()
        assertThat(result.text).contains("no index.html")
        preview.close()
    }
}
