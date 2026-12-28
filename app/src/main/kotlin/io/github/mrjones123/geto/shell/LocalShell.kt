package io.github.mrjones123.geto.shell

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit

/**
 * Zero-setup in-app POSIX shell backed by the bundled static arm64 BusyBox (`libbusybox.so` in
 * `nativeLibraryDir`), falling back to `/system/bin/sh` when BusyBox is absent (such as on JVM).
 *
 * Works at targetSdk 36 without Termux, extra permissions, or external apps.
 */
class LocalShell(
    private val nativeLibDir: String?,
    private val binDir: File? = null,
    private val fallbackShell: String = "/system/bin/sh",
) : Shell {
    override val installed: Boolean = true

    override fun permissionGranted(): Boolean = true

    private val busybox: File? by lazy {
        nativeLibDir?.let { File(it, "libbusybox.so") }?.takeIf { it.isFile && it.canExecute() }
    }

    private fun ensureApplets(bb: File): File? {
        val dir = binDir ?: return null
        if (!dir.exists()) dir.mkdirs()
        for (name in APPLETS) {
            val link = File(dir, name)
            if (!link.exists()) {
                runCatching { Files.createSymbolicLink(link.toPath(), bb.toPath()) }
            }
        }
        return dir
    }

    override suspend fun run(command: String, workdir: String, timeoutSeconds: Int): ShellResult =
        withContext(Dispatchers.IO) {
            val dir = File(workdir)
            if (!dir.isDirectory) {
                return@withContext ShellResult("", "", null, "Workdir does not exist: $workdir")
            }
            val bb = busybox
            val extraBin = bb?.let { ensureApplets(it) }
            val shSymlink = extraBin?.let { File(it, "sh") }?.takeIf { it.exists() }
            val argv = if (shSymlink != null) {
                listOf(shSymlink.absolutePath, "-c", command)
            } else {
                listOf(fallbackShell, "-c", command)
            }
            val pb = ProcessBuilder(argv).directory(dir)
            val env = pb.environment()
            val existingPath = env["PATH"].orEmpty().ifEmpty { "/system/bin:/vendor/bin" }
            env["PATH"] = if (extraBin != null) "${extraBin.absolutePath}:$existingPath" else existingPath
            env["HOME"] = dir.absolutePath

            val process = try {
                pb.start()
            } catch (e: Exception) {
                return@withContext ShellResult("", "", null, "Could not start shell: ${e.message}")
            }
            val outBuf = StringBuilder()
            val errBuf = StringBuilder()
            val tOut = Thread {
                runCatching { process.inputStream.bufferedReader().use { outBuf.append(it.readText()) } }
            }.apply { start() }
            val tErr = Thread {
                runCatching { process.errorStream.bufferedReader().use { errBuf.append(it.readText()) } }
            }.apply { start() }

            val finished = process.waitFor(timeoutSeconds.toLong().coerceAtLeast(1L), TimeUnit.SECONDS)
            val exitCode = if (finished) {
                process.exitValue()
            } else {
                process.destroyForcibly()
                124
            }
            tOut.join(1000)
            tErr.join(1000)
            ShellResult(outBuf.toString(), errBuf.toString(), exitCode, null)
        }

    companion object {
        private val APPLETS = listOf(
            "sh", "ash", "ls", "cat", "cp", "mv", "rm", "mkdir", "rmdir", "touch", "pwd",
            "echo", "printf", "grep", "egrep", "sed", "awk", "find", "head", "tail", "wc",
            "sort", "uniq", "cut", "tr", "xargs", "diff", "tar", "gzip", "gunzip", "which",
            "env", "basename", "dirname", "realpath", "stat", "chmod", "sleep", "timeout",
        )
    }
}
