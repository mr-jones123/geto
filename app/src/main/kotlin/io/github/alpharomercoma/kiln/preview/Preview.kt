package io.github.alpharomercoma.kiln.preview

import io.github.alpharomercoma.kiln.project.Project
import io.github.alpharomercoma.kiln.project.ProjectException
import io.github.alpharomercoma.kiln.project.projectSegments
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.URLEncoder

/** The page the screen is showing, if any. The tool asks and the WebView follows. */
class Preview(private val project: Project) : AutoCloseable {
    private val server = PreviewServer(project)
    private val shown = MutableStateFlow<String?>(null)

    /** The loopback URL of the page the user is looking at. */
    val url: StateFlow<String?> = shown.asStateFlow()

    fun show(path: String): String {
        val segments = projectSegments(path)
            ?: throw ProjectException("\"$path\" is not a path inside the project folder.")
        if (segments.isEmpty()) throw ProjectException("Which page? Give a file such as index.html.")
        val clean = segments.joinToString("/")
        if (!project.exists(clean)) throw ProjectException("There is no $clean yet. Write it first.")
        val port = server.start()
        val encoded = segments.joinToString("/") {
            URLEncoder.encode(it, "UTF-8").replace("+", "%20")
        }
        val link = "http://127.0.0.1:$port/$encoded"
        shown.value = link
        return "Showing $clean to the user at $link. Later saves in the folder reload the page by themselves."
    }

    fun hide() {
        shown.value = null
    }

    override fun close() {
        server.close()
    }
}
