package io.github.alpharomercoma.kiln.shell

import android.content.Context
import android.content.Intent
import android.os.Bundle
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class TermuxShellTest {
    private val context: Context = RuntimeEnvironment.getApplication()

    @Test
    fun `the arguments wrap the command in a timeout`() {
        val args = termuxArguments("npm install vite", 90)
        assertThat(args[0]).isEqualTo("-lc")
        assertThat(args[1]).isEqualTo("exec timeout -k 2 90 bash -c \"\$1\"")
        assertThat(args[2]).isEqualTo("run_command")
        assertThat(args[3]).isEqualTo("npm install vite")
    }

    @Test
    fun `the command is one argument, so quotes in it stay put`() {
        val command = "node -e 'console.log(\"hi\")'"
        assertThat(termuxArguments(command, 30)[3]).isEqualTo(command)
    }

    @Test
    fun `the intent names Termux's run service and carries the contract extras`() {
        val intent = termuxIntent(context, "ls", "/storage/emulated/0/Documents/kiln", 120, 7)
        assertThat(intent.action).isEqualTo("com.termux.RUN_COMMAND")
        assertThat(intent.component?.packageName).isEqualTo("com.termux")
        assertThat(intent.component?.className).isEqualTo("com.termux.app.RunCommandService")
        assertThat(intent.getStringExtra("com.termux.RUN_COMMAND_PATH")).isEqualTo("\$PREFIX/bin/bash")
        assertThat(intent.getStringArrayExtra("com.termux.RUN_COMMAND_ARGUMENTS")?.get(3)).isEqualTo("ls")
        assertThat(intent.getStringExtra("com.termux.RUN_COMMAND_WORKDIR"))
            .isEqualTo("/storage/emulated/0/Documents/kiln")
        assertThat(intent.getBooleanExtra("com.termux.RUN_COMMAND_BACKGROUND", false)).isTrue()
        assertThat(intent.getParcelableExtra<android.os.Parcelable>("com.termux.RUN_COMMAND_PENDING_INTENT"))
            .isNotNull()
    }

    @Test
    fun `a successful result bundle is read`() {
        val bundle = Bundle().apply {
            putString("stdout", "hello\n")
            putString("stderr", "")
            putInt("exitCode", 0)
            putInt("err", -1)
        }
        val result = parseTermuxResult(bundle)
        assertThat(result.stdout).isEqualTo("hello\n")
        assertThat(result.exitCode).isEqualTo(0)
        assertThat(result.error).isNull()
    }

    @Test
    fun `a non-zero exit is not an error, it is an exit code`() {
        val bundle = Bundle().apply {
            putString("stdout", "")
            putString("stderr", "nope")
            putInt("exitCode", 2)
            putInt("err", -1)
        }
        val result = parseTermuxResult(bundle)
        assertThat(result.exitCode).isEqualTo(2)
        assertThat(result.stderr).isEqualTo("nope")
        assertThat(result.error).isNull()
    }

    @Test
    fun `a Termux error comes back as the error sentence`() {
        val bundle = Bundle().apply {
            putInt("err", 42)
            putString("errmsg", "allow-external-apps is not set")
        }
        val result = parseTermuxResult(bundle)
        assertThat(result.error).contains("allow-external-apps")
    }

    @Test
    fun `no bundle is an error`() {
        assertThat(parseTermuxResult(null).error).isNotNull()
    }

    @Test
    fun `the relay completes the waiting call`() = runTest {
        val deferred = TermuxRelay.register(5)
        TermuxRelay.complete(5, Bundle().apply { putString("stdout", "ok") })
        assertThat(deferred.await().getString("stdout")).isEqualTo("ok")
    }

    @Test
    fun `the result service hands the bundle to the relay`() {
        val deferred = TermuxRelay.register(9)
        val intent = Intent(context, TermuxResultService::class.java)
            .setData(android.net.Uri.parse("kiln-termux-result://result/9"))
            .putExtra("result", Bundle().apply { putString("stdout", "from termux"); putInt("exitCode", 0) })
        val service = org.robolectric.Robolectric.buildService(TermuxResultService::class.java, intent).create().get()
        service.onStartCommand(intent, 0, 1)
        assertThat(deferred.isCompleted).isTrue()
    }

    @Test
    fun `the shell refuses before sending anything when Termux is not installed`() = runTest {
        val shell = TermuxShell(context)
        // Robolectric has no com.termux package installed
        val result = shell.run("ls", "/tmp", 30)
        assertThat(result.error).contains("Termux is not installed")
    }
}
