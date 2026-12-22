package io.github.mrjones123.geto.agent

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PromptTest {
    private val specs = listOf(
        ToolSpec(
            "write_file",
            "Writes a text file.",
            listOf(
                ArgSpec("path", ArgType.LINE, required = true),
                ArgSpec("content", ArgType.TEXT, required = true),
            ),
        ),
        ToolSpec("list_files", "Lists files.", listOf(ArgSpec("path", ArgType.LINE, required = false))),
        ToolSpec(
            "read_file",
            "Reads a file.",
            listOf(
                ArgSpec("path", ArgType.LINE, required = true),
                ArgSpec("offset", ArgType.INTEGER, required = false),
            ),
        ),
    )

    @Test
    fun `the catalogue shows every tool in one shape`() {
        val text = specs.joinToString("\n") { Prompt.render(it) }
        assertThat(text).contains("- write_file(path: string, content: text)")
        assertThat(text).contains("- list_files(path?: string)")
        assertThat(text).contains("- read_file(path: string, offset?: integer)")
    }

    @Test
    fun `the system prompt shows the tag envelope and every tool name`() {
        val tools = specs.map { spec ->
            object : Tool {
                override val spec = spec
                override suspend fun run(args: Map<String, String>): ToolResult = ToolResult("")
            }
        }
        val prompt = Prompt.system(tools)
        assertThat(prompt).contains("<tool name=\"write_file\">")
        assertThat(prompt).contains("<param name=\"content\">")
        assertThat(prompt).contains("</tool>")
        assertThat(prompt).contains("write_file(")
        assertThat(prompt).contains("list_files(")
        assertThat(prompt).contains("read_file(")
    }
}
