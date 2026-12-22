package io.github.alpharomercoma.geto.shell

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** What one command in Termux came to. [error] is a sentence for the model when something stopped it. */
data class ShellResult(val stdout: String, val stderr: String, val exitCode: Int?, val error: String?)

interface Shell {
    val installed: Boolean
    fun permissionGranted(): Boolean
    suspend fun run(command: String, workdir: String, timeoutSeconds: Int): ShellResult
}

/**
 * Termux's RUN_COMMAND intent contract, from the termux-app wiki (RUN_COMMAND-Intent) and
 * TermuxConstants. Spelled out here because the app does not depend on termux-shared.
 */
internal object TermuxContract {
    const val PACKAGE = "com.termux"
    const val SERVICE = "com.termux.app.RunCommandService"
    const val ACTION = "com.termux.RUN_COMMAND"
    const val EXTRA_PATH = "com.termux.RUN_COMMAND_PATH"
    const val EXTRA_ARGUMENTS = "com.termux.RUN_COMMAND_ARGUMENTS"
    const val EXTRA_WORKDIR = "com.termux.RUN_COMMAND_WORKDIR"
    const val EXTRA_BACKGROUND = "com.termux.RUN_COMMAND_BACKGROUND"
    const val EXTRA_PENDING_INTENT = "com.termux.RUN_COMMAND_PENDING_INTENT"
    const val RESULT_BUNDLE = "result"
    const val PERMISSION = "com.termux.permission.RUN_COMMAND"
    const val RESULT_SCHEME = "geto-termux-result"
    const val BASH = "\$PREFIX/bin/bash"

    /** Termux's ERRNO_SUCCESS is Activity.RESULT_OK. */
    const val OK = -1
}

/**
 * The argv handed to Termux's RunCommandService.
 *
 * The timeout lives inside Termux so a command that runs long is actually killed and its
 * exit code comes back (124), instead of the app giving up while the process keeps writing.
 * The command is passed as one positional argument, so nothing in it needs shell quoting
 * on the way in; only the inner bash -c sees it as code.
 */
internal fun termuxArguments(command: String, timeoutSeconds: Int): Array<String> =
    arrayOf("-lc", "exec timeout -k 2 $timeoutSeconds bash -c \"\$1\"", "run_command", command)

internal fun parseTermuxResult(bundle: Bundle?): ShellResult {
    if (bundle == null) return ShellResult("", "", null, "Termux returned no result.")
    val stdout = bundle.getString("stdout").orEmpty()
    val stderr = bundle.getString("stderr").orEmpty()
    val exit = if (bundle.containsKey("exitCode")) bundle.getInt("exitCode") else null
    val err = if (bundle.containsKey("err")) bundle.getInt("err") else TermuxContract.OK
    if (err != TermuxContract.OK) {
        val message = bundle.getString("errmsg")?.takeIf { it.isNotBlank() }
            ?: "Termux reported error $err."
        return ShellResult(stdout, stderr, exit, message)
    }
    return ShellResult(stdout, stderr, exit, null)
}

/** The result waits here for the service; one command runs at a time, keyed by request code. */
internal object TermuxRelay {
    private val waiting = ConcurrentHashMap<Int, CompletableDeferred<Bundle>>()

    fun register(code: Int): CompletableDeferred<Bundle> {
        val deferred = CompletableDeferred<Bundle>()
        waiting[code] = deferred
        return deferred
    }

    fun complete(code: Int, bundle: Bundle?) {
        waiting.remove(code)?.complete(bundle ?: Bundle())
    }

    fun drop(code: Int) {
        waiting.remove(code)?.cancel()
    }
}

/**
 * The PendingIntent Termux fills in with the result.
 *
 * It must be mutable on API 31+, because Termux attaches the result bundle to the intent
 * that travels back through it. The request code is carried in the intent's data, not in an
 * extra, because the data survives Termux's fill-in and an extra would be at its mercy.
 */
internal fun termuxPendingIntent(context: Context, requestCode: Int): PendingIntent {
    val intent = Intent(context, TermuxResultService::class.java)
        .setData(Uri.parse("${TermuxContract.RESULT_SCHEME}://result/$requestCode"))
    val flags = PendingIntent.FLAG_UPDATE_CURRENT or
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
    return PendingIntent.getService(context, requestCode, intent, flags)
}

internal fun termuxIntent(
    context: Context,
    command: String,
    workdir: String,
    timeoutSeconds: Int,
    requestCode: Int,
): Intent = Intent(TermuxContract.ACTION)
    .setClassName(TermuxContract.PACKAGE, TermuxContract.SERVICE)
    .putExtra(TermuxContract.EXTRA_PATH, TermuxContract.BASH)
    .putExtra(TermuxContract.EXTRA_ARGUMENTS, termuxArguments(command, timeoutSeconds))
    .putExtra(TermuxContract.EXTRA_WORKDIR, workdir)
    .putExtra(TermuxContract.EXTRA_BACKGROUND, true)
    .putExtra(TermuxContract.EXTRA_PENDING_INTENT, termuxPendingIntent(context, requestCode))

/** Runs commands in Termux, when Termux is installed and the user has said yes to it. */
class TermuxShell(private val context: Context) : Shell {
    private val nextCode = AtomicInteger(1000)

    override val installed: Boolean
        get() = runCatching { context.packageManager.getPackageInfo(TermuxContract.PACKAGE, 0) }.isSuccess

    override fun permissionGranted(): Boolean =
        context.checkSelfPermission(TermuxContract.PERMISSION) == PackageManager.PERMISSION_GRANTED

    override suspend fun run(command: String, workdir: String, timeoutSeconds: Int): ShellResult {
        if (!installed) return ShellResult("", "", null, NOT_INSTALLED)
        if (!permissionGranted()) return ShellResult("", "", null, NO_PERMISSION)
        val code = nextCode.incrementAndGet()
        val deferred = TermuxRelay.register(code)
        try {
            context.startService(termuxIntent(context, command, workdir, timeoutSeconds, code))
        } catch (e: Exception) {
            TermuxRelay.drop(code)
            return ShellResult("", "", null, "Termux refused to start the command: ${e.message}")
        }
        val waitSeconds = timeoutSeconds + 15
        val bundle = withTimeoutOrNull(waitSeconds * 1000L) { deferred.await() }
        if (bundle == null) {
            TermuxRelay.drop(code)
            return ShellResult(
                "",
                "",
                null,
                "Termux did not answer within $waitSeconds seconds. The command may still be " +
                    "running; check the Termux notification.",
            )
        }
        return parseTermuxResult(bundle)
    }

    companion object {
        const val NOT_INSTALLED =
            "Termux is not installed. Install Termux from F-Droid or GitHub, then try again."
        const val NO_PERMISSION =
            "Geto is not allowed to run commands in Termux yet. Grant it in Android Settings > " +
                "Apps > Geto > Permissions > Additional permissions, and set " +
                "allow-external-apps=true in ~/.termux/termux.properties, then reload Termux settings."
    }
}
