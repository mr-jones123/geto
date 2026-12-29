package io.github.mrjones123.geto.agent

import com.google.common.truth.Truth.assertThat
import io.github.mrjones123.geto.project.DirectoryProject
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GitAndEditToolsTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `edit_file performs surgical replacement and rejects missing or ambiguous matches`() = runTest {
        val project = DirectoryProject(tmp.newFolder("proj"))
        project.write("app.js", "const port = 3000;\nconsole.log(port);\n")
        val edit = EditFileTool(project)

        val ok = edit.run(mapOf("path" to "app.js", "old_text" to "3000", "new_text" to "8443"))
        assertThat(ok.ok).isTrue()
        assertThat(project.read("app.js")).contains("const port = 8443;")

        val missing = edit.run(mapOf("path" to "app.js", "old_text" to "9999", "new_text" to "1111"))
        assertThat(missing.ok).isFalse()

        project.write("dup.txt", "foo\nfoo\n")
        val dup = edit.run(mapOf("path" to "dup.txt", "old_text" to "foo", "new_text" to "bar"))
        assertThat(dup.ok).isFalse()
    }

    @Test
    fun `scaffold_web creates zero-build ESM starter files`() = runTest {
        val project = DirectoryProject(tmp.newFolder("web"))
        val res = ScaffoldWebTool(project).run(mapOf("title" to "Kestrel UI"))
        assertThat(res.ok).isTrue()
        assertThat(project.read("index.html")).contains("Kestrel UI")
        assertThat(project.read("index.html")).contains("type=\"module\"")
        assertThat(project.read("src/styles.css")).contains("--bg")
        assertThat(project.read("src/app.js")).contains("Kestrel UI")
    }

    @Test
    fun `git tool runs init, status, add, commit, diff, log, and branch in-process via JGit`() = runTest {
        val project = DirectoryProject(tmp.newFolder("repo"))
        val git = GitTool(project)

        assertThat(git.run(mapOf("command" to "init")).ok).isTrue()
        project.write("README.md", "# Hello Geto\n")

        val st1 = git.run(mapOf("command" to "status"))
        assertThat(st1.ok).isTrue()
        assertThat(st1.text).contains("Untracked: README.md")

        assertThat(git.run(mapOf("command" to "add .")).ok).isTrue()
        val commit = git.run(mapOf("command" to "commit -m \"initial commit\""))
        assertThat(commit.ok).isTrue()
        assertThat(commit.text).contains("initial commit")

        val log = git.run(mapOf("command" to "log"))
        assertThat(log.ok).isTrue()
        assertThat(log.text).contains("initial commit")

        assertThat(git.run(mapOf("command" to "checkout -b feat/ui")).ok).isTrue()
        val branches = git.run(mapOf("command" to "branch"))
        assertThat(branches.text).contains("* feat/ui")

        project.write("README.md", "# Hello Geto v2\n")
        val diff = git.run(mapOf("command" to "diff"))
        assertThat(diff.ok).isTrue()
        assertThat(diff.text).contains("+")
        assertThat(diff.text).contains("v2")
    }
}
