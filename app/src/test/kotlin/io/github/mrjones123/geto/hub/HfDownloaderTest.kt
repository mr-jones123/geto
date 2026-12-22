package io.github.mrjones123.geto.hub

import com.google.common.truth.Truth.assertThat
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetSocketAddress

class HfDownloaderTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private var server: HttpServer? = null

    @After
    fun stop() {
        server?.stop(0)
    }

    private fun serve(handler: (HttpExchange) -> Unit): String {
        val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        http.createContext("/") { exchange ->
            try {
                handler(exchange)
            } finally {
                exchange.close()
            }
        }
        http.start()
        server = http
        return "http://127.0.0.1:${http.address.port}"
    }

    private fun downloader(base: String, dir: File = tmp.newFolder()) =
        HfDownloader(OkHttpClient(), dir) { _, path -> "$base/$path" }

    @Test
    fun `a fresh download writes the file and reports progress`() {
        val body = ByteArray(200_000) { (it % 251).toByte() }
        val base = serve { exchange ->
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        val dir = tmp.newFolder("models")
        val progress = mutableListOf<Pair<Long, Long>>()
        val file = runBlocking {
            downloader(base, dir).download("owner/name", "model.gguf") { bytes, total ->
                progress += bytes to total
            }
        }
        assertThat(file.name).isEqualTo("model.gguf")
        assertThat(file.readBytes()).isEqualTo(body)
        assertThat(progress.last()).isEqualTo(body.size.toLong() to body.size.toLong())
        assertThat(File(dir, "model.gguf.part").exists()).isFalse()
    }

    @Test
    fun `a part file makes the request range and the server appends`() {
        val full = "0123456789abcdefghij".toByteArray()
        val dir = tmp.newFolder("resume")
        File(dir, "model.gguf.part").writeBytes(full.copyOfRange(0, 7))
        var seenRange: String? = null
        val base = serve { exchange ->
            seenRange = exchange.requestHeaders.getFirst("Range")
            val from = if (seenRange == "bytes=7-") 7 else 0
            if (from > 0) {
                exchange.responseHeaders.add("Content-Range", "bytes $from-${full.size - 1}/${full.size}")
                exchange.sendResponseHeaders(206, (full.size - from).toLong())
            } else {
                exchange.sendResponseHeaders(200, full.size.toLong())
            }
            exchange.responseBody.use { it.write(full, from, full.size - from) }
        }
        val file = runBlocking { downloader(base, dir).download("owner/name", "model.gguf") { _, _ -> } }
        assertThat(seenRange).isEqualTo("bytes=7-")
        assertThat(file.readBytes()).isEqualTo(full)
    }

    @Test
    fun `a server that ignores range overwrites the part instead of appending`() {
        val dir = tmp.newFolder("ignored")
        File(dir, "model.gguf.part").writeBytes("OLDDATA".toByteArray())
        val fresh = "fresh".toByteArray()
        val base = serve { exchange ->
            exchange.sendResponseHeaders(200, fresh.size.toLong())
            exchange.responseBody.use { it.write(fresh) }
        }
        val file = runBlocking { downloader(base, dir).download("owner/name", "model.gguf") { _, _ -> } }
        assertThat(String(file.readBytes())).isEqualTo("fresh")
    }

    @Test
    fun `a 404 is an error and leaves the part in place`() {
        val dir = tmp.newFolder("missing")
        val base = serve { exchange ->
            exchange.sendResponseHeaders(404, -1)
        }
        val result = runCatching {
            runBlocking { downloader(base, dir).download("owner/name", "nope.gguf") { _, _ -> } }
        }
        assertThat(result.isFailure).isTrue()
        assertThat(result.exceptionOrNull()?.message).contains("404")
        assertThat(File(dir, "nope.gguf").exists()).isFalse()
    }

    @Test
    fun `cancelling stops the download and leaves no finished file`() {
        val chunk = ByteArray(64 * 1024) { 1 }
        val base = serve { exchange ->
            exchange.sendResponseHeaders(200, (chunk.size * 50L))
            exchange.responseBody.use { out ->
                repeat(50) {
                    out.write(chunk)
                    out.flush()
                    Thread.sleep(5)
                }
            }
        }
        val dir = tmp.newFolder("cancel")
        val downloader = downloader(base, dir)
        val result = runCatching {
            runBlocking {
                downloader.download("owner/name", "model.gguf") { bytes, _ ->
                    if (bytes >= chunk.size) downloader.cancel()
                }
            }
        }
        assertThat(result.isFailure).isTrue()
        assertThat(File(dir, "model.gguf").exists()).isFalse()
    }
}
