package io.github.mrjones123.geto.project

import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ProjectTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `primary storage ids map to the emulated path`() {
        assertThat(physicalPath("primary:Documents/geto")).isEqualTo("/storage/emulated/0/Documents/geto")
        assertThat(physicalPath("primary:")).isEqualTo("/storage/emulated/0")
    }

    @Test
    fun `raw ids are already paths`() {
        assertThat(physicalPath("raw:/storage/emulated/0/Download/site"))
            .isEqualTo("/storage/emulated/0/Download/site")
    }

    @Test
    fun `an sd card volume id maps to its storage path`() {
        assertThat(physicalPath("1A2B-3C4D:projects/site")).isEqualTo("/storage/1A2B-3C4D/projects/site")
    }

    @Test
    fun `a cloud provider id has no path`() {
        assertThat(physicalPath("doc:1Zx9abc")).isNull()
        assertThat(physicalPath("msf:1234")).isNull()
    }

    @Test
    fun `paths that climb out are refused`() {
        assertThat(projectSegments("../etc")).isNull()
        assertThat(projectSegments("/etc/passwd")).isNull()
        assertThat(projectSegments("a\\b")).isNull()
        assertThat(projectSegments("a:b")).isNull()
        assertThat(projectSegments("a/../b")).isNull()
    }

    @Test
    fun `an empty path is the folder itself`() {
        assertThat(projectSegments("")).isEmpty()
        assertThat(projectSegments("/")).isNull()
    }

    @Test
    fun `nested paths split into names`() {
        assertThat(projectSegments("site/css/app.css")).containsExactly("site", "css", "app.css").inOrder()
    }

    @Test
    fun `write creates missing folders`() {
        val root = tmp.newFolder("proj")
        val project = DirectoryProject(root)
        project.write("site/css/styles.css", "body{}")
        assertThat(File(root, "site/css/styles.css").readText()).isEqualTo("body{}")
        assertThat(project.read("site/css/styles.css")).isEqualTo("body{}")
    }

    @Test
    fun `list names files and folders`() {
        val root = tmp.newFolder("proj2")
        val project = DirectoryProject(root)
        project.write("index.html", "hi")
        project.write("css/a.css", "x")
        val entries = project.list("")
        assertThat(entries.map { it.path }).containsExactly("css", "index.html").inOrder()
        assertThat(entries.first().isDirectory).isTrue()
    }

    @Test
    fun `reading a folder is an error the model can read`() {
        val project = DirectoryProject(tmp.newFolder("proj3"))
        val error = runCatching { project.read("nope.html") }.exceptionOrNull()
        assertThat(error).isInstanceOf(ProjectException::class.java)
        assertThat(error?.message).contains("no file")
    }

    @Test
    fun `writing to a folder path is refused`() {
        val root = tmp.newFolder("proj4")
        val project = DirectoryProject(root)
        project.write("css/a.css", "x")
        val error = runCatching { project.write("css", "x") }.exceptionOrNull()
        assertThat(error).isInstanceOf(ProjectException::class.java)
    }

    @Test
    fun `delete removes a file and refuses a folder or a missing path`() {
        val root = tmp.newFolder("proj6")
        val project = DirectoryProject(root)
        project.write("a.txt", "x")
        project.write("dir/b.txt", "y")
        project.delete("a.txt")
        assertThat(project.exists("a.txt")).isFalse()
        val folder = runCatching { project.delete("dir") }.exceptionOrNull()
        assertThat(folder).isInstanceOf(ProjectException::class.java)
        val missing = runCatching { project.delete("nope.txt") }.exceptionOrNull()
        assertThat(missing).isInstanceOf(ProjectException::class.java)
    }

    @Test
    fun `the fingerprint changes when a file is saved`() {
        val project = DirectoryProject(tmp.newFolder("proj5"))
        project.write("index.html", "one")
        val first = project.fingerprint()
        project.write("index.html", "three")
        val second = project.fingerprint()
        assertThat(second).isNotEqualTo(first)
        project.write("extra.txt", "x")
        assertThat(project.fingerprint()).isNotEqualTo(second)
    }
}
