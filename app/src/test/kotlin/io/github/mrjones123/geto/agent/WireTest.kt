package io.github.mrjones123.geto.agent

import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test

class WireTest {
    private val spec = ToolSpec(
        "write_file",
        "Writes a text file.",
        listOf(
            ArgSpec("path", ArgType.LINE, required = true, note = "e.g. index.html"),
            ArgSpec("content", ArgType.TEXT, required = true),
            ArgSpec("lines", ArgType.INTEGER, required = false),
        ),
    )

    @Test
    fun `a tool spec becomes a function schema with typed arguments and required list`() {
        val json = Wire.specJson(spec)
        assertThat(json["type"]?.jsonPrimitive?.content).isEqualTo("function")
        val function = json["function"]!!.jsonObject
        assertThat(function["name"]?.jsonPrimitive?.content).isEqualTo("write_file")
        assertThat(function["description"]?.jsonPrimitive?.content).isEqualTo("Writes a text file.")
        val parameters = function["parameters"]!!.jsonObject
        val properties = parameters["properties"]!!.jsonObject
        assertThat(properties["path"]!!.jsonObject["type"]?.jsonPrimitive?.content).isEqualTo("string")
        assertThat(properties["path"]!!.jsonObject["description"]?.jsonPrimitive?.content).isEqualTo("e.g. index.html")
        assertThat(properties["lines"]!!.jsonObject["type"]?.jsonPrimitive?.content).isEqualTo("integer")
        val required = parameters["required"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertThat(required).containsExactly("path", "content").inOrder()
    }

    @Test
    fun `messages carry tool calls and tool results in the openai shape`() {
        val messages = listOf(
            Message(Role.SYSTEM, "sys"),
            Message(Role.USER, "hi"),
            Message(Role.ASSISTANT, "", toolCalls = listOf(ToolInvocation("list_files", "{}", "call_1"))),
            Message(Role.TOOL, "index.html", toolCallId = "call_1", toolName = "list_files"),
        )
        val array = Json.parseToJsonElement(Wire.messagesJson(messages)).jsonArray
        assertThat(array[0].jsonObject["role"]?.jsonPrimitive?.content).isEqualTo("system")
        val assistant = array[2].jsonObject
        val call = assistant["tool_calls"]!!.jsonArray[0].jsonObject
        assertThat(call["id"]?.jsonPrimitive?.content).isEqualTo("call_1")
        assertThat(call["function"]!!.jsonObject["name"]?.jsonPrimitive?.content).isEqualTo("list_files")
        assertThat(call["function"]!!.jsonObject["arguments"]?.jsonPrimitive?.content).isEqualTo("{}")
        val tool = array[3].jsonObject
        assertThat(tool["role"]?.jsonPrimitive?.content).isEqualTo("tool")
        assertThat(tool["tool_call_id"]?.jsonPrimitive?.content).isEqualTo("call_1")
        assertThat(tool["content"]?.jsonPrimitive?.content).isEqualTo("index.html")
    }

    @Test
    fun `the native parse reply becomes content, reasoning and tool calls`() {
        val reply = Wire.parseReply(
            "{\"content\":\"Thinking...\",\"reasoning\":\"let me see\",\"tool_calls\":[" +
                "{\"name\":\"read_file\",\"arguments\":\"{\\\"path\\\":\\\"a.txt\\\"}\",\"id\":\"c9\"}]}",
        )
        assertThat(reply.content).isEqualTo("Thinking...")
        assertThat(reply.reasoning).isEqualTo("let me see")
        assertThat(reply.toolCalls).hasSize(1)
        assertThat(reply.toolCalls[0].name).isEqualTo("read_file")
        assertThat(reply.toolCalls[0].arguments).isEqualTo("{\"path\":\"a.txt\"}")
        assertThat(reply.toolCalls[0].id).isEqualTo("c9")
    }

    @Test
    fun `plain text stays content when the reply is not json`() {
        val reply = Wire.parseReply("not json at all")
        assertThat(reply.content).isEqualTo("not json at all")
        assertThat(reply.toolCalls).isEmpty()
    }

    @Test
    fun `arguments json becomes a string map`() {
        val map = Wire.argsMap("{\"path\":\"a.html\",\"limit\":11,\"content\":\"line\\nline\"}")
        assertThat(map["path"]).isEqualTo("a.html")
        assertThat(map["limit"]).isEqualTo("11")
        assertThat(map["content"]).isEqualTo("line\nline")
        assertThat(Wire.argsMap("garbage")).isEmpty()
    }
}
