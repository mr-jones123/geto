package io.github.alpharomercoma.geto.agent

import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Test

class ProtocolTest {
    private fun callOf(reply: String): ToolCall? = (Protocol.parse(reply) as? Parsed.Call)?.call

    @Test
    fun `plain prose is not a tool call`() {
        assertThat(Protocol.parse("Here is the page you asked for.")).isEqualTo(Parsed.None)
    }

    @Test
    fun `a fenced block with an args object is a call`() {
        val call = callOf(
            "```tool\n{\"name\":\"write_file\",\"args\":{\"path\":\"index.html\",\"content\":\"hi\"}}\n```",
        )
        assertThat(call?.name).isEqualTo("write_file")
        assertThat(call?.args?.str("path")).isEqualTo("index.html")
    }

    @Test
    fun `a literal newline inside a string is repaired`() {
        val call = callOf(
            "```tool\n{\"name\":\"write_file\",\"args\":{\"path\":\"a.html\",\"content\":\"one\ntwo\"}}\n```",
        )
        assertThat(call?.args?.str("content")).isEqualTo("one\ntwo")
    }

    @Test
    fun `a trailing comma before the brace is dropped`() {
        val call = callOf("```tool\n{\"name\":\"list_files\",\"args\":{\"path\":\"\",},}\n```")
        assertThat(call?.name).isEqualTo("list_files")
    }

    @Test
    fun `args as a string is parsed`() {
        val call = callOf(
            "```tool\n{\"name\":\"read_file\",\"args\":\"{\\\"path\\\":\\\"a.txt\\\"}\"}\n```",
        )
        assertThat(call?.args?.str("path")).isEqualTo("a.txt")
    }

    @Test
    fun `top level keys become args when there is no args object`() {
        val call = callOf("```tool\n{\"name\":\"read_file\",\"path\":\"a.txt\"}\n```")
        assertThat(call?.args?.str("path")).isEqualTo("a.txt")
    }

    @Test
    fun `a block with no name is broken`() {
        assertThat(Protocol.parse("```tool\n{\"args\":{}}\n```")).isInstanceOf(Parsed.Broken::class.java)
    }

    @Test
    fun `an empty block is broken`() {
        assertThat(Protocol.parse("```tool\n```")).isInstanceOf(Parsed.Broken::class.java)
    }

    @Test
    fun `only the first block is used`() {
        val call = callOf(
            "```tool\n{\"name\":\"list_files\",\"args\":{}}\n```\n```tool\n{\"name\":\"read_file\",\"args\":{}}\n```",
        )
        assertThat(call?.name).isEqualTo("list_files")
    }

    @Test
    fun `json values keep their type`() {
        val args = JsonObject(mapOf("n" to JsonPrimitive(42)))
        assertThat(args.int("n")).isEqualTo(42)
    }
}
