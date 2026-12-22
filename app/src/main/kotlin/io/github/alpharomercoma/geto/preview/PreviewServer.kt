package io.github.alpharomercoma.geto.preview

import io.github.alpharomercoma.geto.project.Project
import io.github.alpharomercoma.geto.project.ProjectException
import java.io.BufferedOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder

/** One answer the server writes back. */
internal data class PreviewResponse(val status: Int, val type: String, val body: ByteArray)

/** The page path a URL asks for, or null when it is not a path inside the project. */
internal fun previewTarget(urlPath: String): String? {
    val raw = urlPath.substringBefore('?').substringBefore('#')
    if (!raw.startsWith("/")) return null
    val decoded = runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrNull() ?: return null
    if (decoded.contains("..") || decoded.contains('\\') || decoded.contains(':')) return null
    val trimmed = decoded.trimStart('/')
    return trimmed.ifEmpty { "index.html" }
}

private val SCRIPT = "<script>(function(){var seen=\"\";setInterval(function(){fetch(\"/__geto/version\"," +
    "{cache:\"no-store\"}).then(function(r){return r.text()}).then(function(t){" +
    "if(seen&&t!==seen)location.reload();seen=t}).catch(function(){})},700)})()</script>"

/** Adds the reload watcher just before the closing body tag, or at the end if there is none. */
internal fun injectReload(html: String): String {
    val at = html.lastIndexOf("</body>", ignoreCase = true)
    return if (at >= 0) html.substring(0, at) + SCRIPT + html.substring(at) else html + SCRIPT
}

internal fun previewMime(path: String): String = when (path.substringAfterLast('.', "").lowercase()) {
    "html", "htm" -> "text/html; charset=utf-8"
    "css" -> "text/css; charset=utf-8"
    "js", "mjs" -> "text/javascript; charset=utf-8"
    "json" -> "application/json; charset=utf-8"
    "svg" -> "image/svg+xml"
    "png" -> "image/png"
    "jpg", "jpeg" -> "image/jpeg"
    "gif" -> "image/gif"
    "webp" -> "image/webp"
    "ico" -> "image/x-icon"
    "txt", "md" -> "text/plain; charset=utf-8"
    "woff" -> "font/woff"
    "woff2" -> "font/woff2"
    "wasm" -> "application/wasm"
    else -> "application/octet-stream"
}

/**
 * Serves the project folder on 127.0.0.1 for the preview WebView.
 *
 * Loopback only, and every path is resolved through the project, so a ".." in a request is
 * inert. Pages get a small script that polls the folder's fingerprint and reloads when the
 * model saves, which is what makes watching a page being built feel live.
 */
class PreviewServer(private val project: Project) : AutoCloseable {
    private var server: ServerSocket? = null

    val port: Int get() = server?.localPort ?: 0

    fun start(): Int {
        val existing = server
        if (existing != null && !existing.isClosed) return existing.localPort
        val created = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        server = created
        Thread({ accept(created) }, "geto-preview").apply { isDaemon = true }.start()
        return created.localPort
    }

    private fun accept(listening: ServerSocket) {
        while (!listening.isClosed) {
            val client = try {
                listening.accept()
            } catch (e: Exception) {
                break
            }
            try {
                serve(client)
            } catch (e: Exception) {
                // one malformed request must not stop the server for the pages after it
            } finally {
                runCatching { client.close() }
            }
        }
    }

    private fun serve(client: Socket) {
        val reader = client.getInputStream().bufferedReader(Charsets.UTF_8)
        val requestLine = reader.readLine() ?: return
        while (true) {
            val line = reader.readLine() ?: break
            if (line.isEmpty()) break
        }
        val parts = requestLine.split(' ')
        val method = parts.getOrNull(0) ?: return
        val path = parts.getOrNull(1) ?: return
        val response = respond(method, path)
        val out = BufferedOutputStream(client.getOutputStream())
        val reason = when (response.status) {
            200 -> "OK"
            403 -> "Forbidden"
            404 -> "Not Found"
            405 -> "Method Not Allowed"
            else -> "Error"
        }
        val head = "HTTP/1.1 ${response.status} $reason\r\n" +
            "Content-Type: ${response.type}\r\n" +
            "Content-Length: ${response.body.size}\r\n" +
            "Cache-Control: no-store\r\n" +
            "Connection: close\r\n\r\n"
        out.write(head.toByteArray(Charsets.UTF_8))
        out.write(response.body)
        out.flush()
    }

    internal fun respond(method: String, urlPath: String): PreviewResponse {
        if (urlPath == "/__geto/version") {
            return PreviewResponse(200, "text/plain; charset=utf-8", project.fingerprint().toByteArray())
        }
        if (method != "GET" && method != "HEAD") {
            return PreviewResponse(405, "text/plain; charset=utf-8", "Method not allowed".toByteArray())
        }
        val path = previewTarget(urlPath)
            ?: return PreviewResponse(403, "text/plain; charset=utf-8", "Not a path in the project".toByteArray())
        var target = path
        val directory = runCatching { project.isDirectory(target) }.getOrDefault(false)
        if (target.endsWith("/") || directory) {
            target = if (target.endsWith("/")) "${target}index.html" else "$target/index.html"
        }
        val text = try {
            project.read(target)
        } catch (e: ProjectException) {
            return PreviewResponse(404, "text/plain; charset=utf-8", "Not found: $target".toByteArray())
        }
        val type = previewMime(target)
        val body = if (type.startsWith("text/html")) injectReload(text) else text
        return PreviewResponse(200, type, body.toByteArray(Charsets.UTF_8))
    }

    override fun close() {
        runCatching { server?.close() }
        server = null
    }
}
