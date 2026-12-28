package io.github.mrjones123.geto.shell

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalShellTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val hostShell = LocalShell(nativeLibDir = null, fallbackShell = "/bin/sh")

    @Test
    fun `runs a command in the project folder and captures stdout`() = runTest {
        val dir = tmp.newFolder("proj")
        val res = hostShell.run("echo hello-geto > a.txt && cat a.txt", dir.absolutePath, 10)
        assertThat(res.error).isNull()
        assertThat(res.exitCode).isEqualTo(0)
        assertThat(res.stdout.trim()).isEqualTo("hello-geto")
    }

    @Test
    fun `captures stderr and non-zero exit code`() = runTest {
        val dir = tmp.newFolder("proj2")
        val res = hostShell.run("echo oops 1>&2; exit 3", dir.absolutePath, 10)
        assertThat(res.error).isNull()
        assertThat(res.exitCode).isEqualTo(3)
        assertThat(res.stderr.trim()).isEqualTo("oops")
    }

    @Test
    fun `returns exit code 124 on timeout`() = runTest {
        val dir = tmp.newFolder("proj3")
        val res = hostShell.run("sleep 5", dir.absolutePath, 1)
        assertThat(res.error).isNull()
        assertThat(res.exitCode).isEqualTo(124)
    }
}
