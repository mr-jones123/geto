package io.github.alpharomercoma.geto.preview

import com.google.common.truth.Truth.assertThat
import io.github.alpharomercoma.geto.project.DirectoryProject
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.Socket
import java.net.URL

class PreviewServerTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun server(): Pair<PreviewServer, DirectoryProject> {
        val project = DirectoryProject(tmp.newFolder("site"))
        project.write("index.html", "<html><body>Hello</body></html>")
        project.write("css/app.css", "body{color:red}")
        project.write("sub/page.html", "<html><body>Sub</body></html>")
        return PreviewServer(project) to project
    }

    @Test
    fun `the root serves index html with the reload script`() {
        val (server, _) = server()
        val response = server.respond("GET", "/")
        assertThat(response.status).isEqualTo(200)
        assertThat(response.type).contains("text/html")
        val body = String(response.body)
        assertThat(body).contains("Hello")
        assertThat(body).contains("__geto/version")
    }

    @Test
    fun `a css file is served as css with no script`() {
        val (server, _) = server()
        val response = server.respond("GET", "/css/app.css")
        assertThat(response.status).isEqualTo(200)
        assertThat(response.type).contains("text/css")
        assertThat(String(response.body)).doesNotContain("__geto")
    }

    @Test
    fun `a nested page is served`() {
        val (server, _) = server()
        assertThat(String(server.respond("GET", "/sub/page.html").body)).contains("Sub")
    }

    @Test
    fun `a missing file is 404`() {
        val (server, _) = server()
        assertThat(server.respond("GET", "/nope.html").status).isEqualTo(404)
    }

    @Test
    fun `climbing out of the project is 403`() {
        val (server, _) = server()
        assertThat(server.respond("GET", "/../secret").status).isEqualTo(403)
        assertThat(server.respond("GET", "/%2e%2e/secret").status).isEqualTo(403)
    }

    @Test
    fun `a post is refused`() {
        val (server, _) = server()
        assertThat(server.respond("POST", "/").status).isEqualTo(405)
    }

    @Test
    fun `the version endpoint returns the project fingerprint`() {
        val (server, project) = server()
        val response = server.respond("GET", "/__geto/version")
        assertThat(String(response.body)).isEqualTo(project.fingerprint())
    }

    @Test
    fun `a real socket gets the page over loopback`() {
        val (server, _) = server()
        val port = server.start()
        try {
            val connection = URL("http://127.0.0.1:$port/").openConnection() as HttpURLConnection
            assertThat(connection.responseCode).isEqualTo(200)
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            assertThat(body).contains("Hello")
            connection.disconnect()
        } finally {
            server.close()
        }
    }

    @Test
    fun `a real socket asking for a parent path gets 403`() {
        val (server, _) = server()
        val port = server.start()
        try {
            Socket("127.0.0.1", port).use { socket ->
                socket.getOutputStream().write("GET /../secret HTTP/1.1\r\nHost: x\r\n\r\n".toByteArray())
                socket.getOutputStream().flush()
                val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
                assertThat(reader.readLine()).contains("403")
            }
        } finally {
            server.close()
        }
    }

    @Test
    fun `the server picks a free loopback port`() {
        val (server, _) = server()
        val port = server.start()
        assertThat(port).isGreaterThan(0)
        assertThat(server.start()).isEqualTo(port)
        server.close()
    }
}
