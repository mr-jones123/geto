package io.github.mrjones123.geto.agent

/** How the parser reads a parameter value, and what the prompt shows beside its name. */
enum class ArgType { LINE, TEXT, INTEGER }

/** One parameter of a tool, as the prompt shows it and the parser checks it. */
data class ArgSpec(
    val name: String,
    val type: ArgType,
    val required: Boolean,
    val note: String = "",
)

/** A tool's name, its one-line summary and its parameters. */
data class ToolSpec(val name: String, val summary: String, val args: List<ArgSpec>)

/** One thing the model asked a tool to do, its arguments already read as strings. */
data class ToolCall(val name: String, val args: Map<String, String>)

/** What a tool gives back to the model. */
data class ToolResult(val text: String, val ok: Boolean = true)

/** Something the model can do. The spec is rendered into the prompt and checked by the parser. */
interface Tool {
    val spec: ToolSpec

    /** Whether each call waits for the user's yes. Only the shell does. */
    val asks: Boolean get() = false

    suspend fun run(args: Map<String, String>): ToolResult
}
