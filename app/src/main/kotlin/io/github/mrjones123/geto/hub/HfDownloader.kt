package io.github.mrjones123.geto.hub

import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream

/**
 * Downloads one GGUF into [dir], resuming a `.part` file when the server honours Range.
 *
 * A dropped connection or a cancelled download leaves the `.part` where it was, so the next
 * attempt only fetches the missing bytes. A server that ignores Range (200) rewrites the
 * part from zero rather than appending to it.
 */
class HfDownloader(
    private val client: OkHttpClient,
    private val dir: File,
    private val urlFor: (repo: String, path: String) -> String = Hf::downloadUrl,
) {
    @Volatile private var cancelled = false
    private var call: Call? = null

    fun cancel() {
        cancelled = true
        call?.cancel()
    }

    /** Only the basename survives, so a server-provided path cannot leave [dir]. */
    fun target(path: String): File = File(dir, path.substringAfterLast('/'))

    /** [onProgress] gets bytes written and the full size, or -1 when the server sends none. */
    suspend fun download(repo: String, path: String, onProgress: (Long, Long) -> Unit): File {
        cancelled = false
        dir.mkdirs()
        val target = target(path)
        val part = File(dir, target.name + ".part")
        val already = if (part.isFile) part.length() else 0L
        val request = Request.Builder()
            .url(urlFor(repo, path))
            .apply { if (already > 0) header("Range", "bytes=$already-") }
            .build()
        val active = client.newCall(request)
        call = active
        try {
            active.execute().use { response ->
                if (!response.isSuccessful) {
                    error("Hugging Face answered ${response.code} for ${target.name}.")
                }
                val resumed = response.code == 206
                val body = response.body
                val total = if (resumed) already + body.contentLength() else body.contentLength()
                body.byteStream().use { input ->
                    FileOutputStream(part, resumed).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var written = if (resumed) already else 0L
                        while (true) {
                            if (cancelled) error("Download cancelled.")
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            written += read
                            onProgress(written, total)
                        }
                    }
                }
            }
        } finally {
            call = null
        }
        if (target.exists()) target.delete()
        if (!part.renameTo(target)) error("Could not move the download into place.")
        return target
    }
}
