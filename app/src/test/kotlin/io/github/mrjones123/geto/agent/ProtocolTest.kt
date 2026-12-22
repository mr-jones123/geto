package io.github.mrjones123.geto.agent

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ProtocolTest {
    private val specs = listOf(
        ToolSpec("list_files", "", listOf(ArgSpec("path", ArgType.LINE, required = false))),
        ToolSpec(
            "write_file",
            "",
            listOf(
                ArgSpec("path", ArgType.LINE, required = true),
                ArgSpec("content", ArgType.TEXT, required = true),
            ),
        ),
        ToolSpec(
            "read_file",
            "",
            listOf(
                ArgSpec("path", ArgType.LINE, required = true),
                ArgSpec("offset", ArgType.INTEGER, required = false),
            ),
        ),
    )

    private fun call(reply: String): ToolCall? = (Protocol.parse(reply, specs) as? Parsed.Call)?.call

    @Test
    fun `plain prose is not a tool call`() {
        assertThat(Protocol.parse("Here is the page you asked for.", specs)).isEqualTo(Parsed.None)
    }

    @Test
    fun `a block with an inline param is a call`() {
        val call = call("<tool name=\"list_files\"><param name=\"path\">site</param></tool>")
        assertThat(call?.name).isEqualTo("list_files")
        assertThat(call?.args?.get("path")).isEqualTo("site")
    }

    @Test
    fun `a block with no params is a call with empty args`() {
        val call = call("<tool name=\"list_files\"></tool>")
        assertThat(call?.name).isEqualTo("list_files")
        assertThat(call?.args).isEmpty()
    }

    @Test
    fun `file content keeps quotes and newlines with no escaping`() {
        val html = "<!DOCTYPE html>\n<html lang=\"en\">\n  <body class=\"hero\">Hi</body>\n</html>"
        val reply = "<tool name=\"write_file\">\n<param name=\"path\">index.html</param>\n" +
            "<param name=\"content\">\n$html\n</param>\n</tool>"
        val call = call(reply)
        assertThat(call?.args?.get("content")).isEqualTo(html)
        assertThat(call?.args?.get("path")).isEqualTo("index.html")
    }

    @Test
    fun `only one boundary newline is stripped from a text value`() {
        val reply = "<tool name=\"write_file\"><param name=\"path\">a.txt</param>" +
            "<param name=\"content\">\n\nline one\n\n</param></tool>"
        assertThat(call(reply)?.args?.get("content")).isEqualTo("\nline one\n")
    }

    @Test
    fun `params can come in any order`() {
        val reply = "<tool name=\"write_file\"><param name=\"content\">x</param>" +
            "<param name=\"path\">a.txt</param></tool>"
        val call = call(reply)
        assertThat(call?.args?.get("path")).isEqualTo("a.txt")
        assertThat(call?.args?.get("content")).isEqualTo("x")
    }

    @Test
    fun `attribute quotes are lenient`() {
        assertThat(call("<tool name='list_files'></tool>")?.name).isEqualTo("list_files")
        assertThat(call("<tool name=list_files></tool>")?.name).isEqualTo("list_files")
        assertThat(call("<tool  name = \"list_files\" ></tool>")?.name).isEqualTo("list_files")
    }

    @Test
    fun `a block with no name is broken`() {
        assertThat(Protocol.parse("<tool><param name=\"path\">x</param></tool>", specs))
            .isInstanceOf(Parsed.Broken::class.java)
    }

    @Test
    fun `an unknown tool name is still a call, for the agent to answer`() {
        val call = call("<tool name=\"nope\"></tool>")
        assertThat(call?.name).isEqualTo("nope")
    }

    @Test
    fun `a missing required argument is broken`() {
        assertThat(Protocol.parse("<tool name=\"read_file\"></tool>", specs))
            .isInstanceOf(Parsed.Broken::class.java)
    }

    @Test
    fun `an integer argument must be one`() {
        assertThat(Protocol.parse("<tool name=\"read_file\"><param name=\"path\">a</param><param name=\"offset\">ten</param></tool>", specs))
            .isInstanceOf(Parsed.Broken::class.java)
        val call = call("<tool name=\"read_file\"><param name=\"path\">a</param><param name=\"offset\">12</param></tool>")
        assertThat(call?.args?.get("offset")).isEqualTo("12")
    }

    @Test
    fun `a single line argument with a newline is broken`() {
        val reply = "<tool name=\"list_files\"><param name=\"path\">\nline one\nline two\n</param></tool>"
        assertThat(Protocol.parse(reply, specs)).isInstanceOf(Parsed.Broken::class.java)
    }

    @Test
    fun `an unclosed text param runs to the end of the block`() {
        val reply = "<tool name=\"write_file\"><param name=\"path\">a.html</param>\n<param name=\"content\">\nhello\nworld"
        assertThat(call(reply)?.args?.get("content")).isEqualTo("hello\nworld")
    }

    @Test
    fun `an unclosed single line param is broken`() {
        val reply = "<tool name=\"list_files\"><param name=\"path\">site"
        assertThat(Protocol.parse(reply, specs)).isInstanceOf(Parsed.Broken::class.java)
    }

    @Test
    fun `a missing closing tool tag still parses to the end of the reply`() {
        assertThat(call("<tool name=\"list_files\">")?.name).isEqualTo("list_files")
    }

    @Test
    fun `text outside the first block is ignored`() {
        val reply = "I will save it now.\n<tool name=\"list_files\"><param name=\"path\">a</param></tool>\nDone."
        assertThat(call(reply)?.args?.get("path")).isEqualTo("a")
    }
}
