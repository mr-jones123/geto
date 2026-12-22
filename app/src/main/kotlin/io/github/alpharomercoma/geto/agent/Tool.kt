package io.github.alpharomercoma.geto.agent

import kotlinx.serialization.json.JsonObject

/** What a tool gives back to the model. */
data class ToolResult(val text: String, val ok: Boolean = true)

/** Something the model can do. The description and parameters are shown to it. */
interface Tool {
    val name: String

    /** One line, written for a small model. */
    val description: String

    /** A JSON object of argument names to types and meanings, as text in the system prompt. */
    val parameters: String

    /** Whether each call waits for the user's yes. Only the shell does. */
    val asks: Boolean get() = false

    suspend fun run(args: JsonObject): ToolResult
}
