package io.github.mrjones123.geto.agent

/** What the turn is doing, for the screen to show while it happens. */
sealed interface AgentEvent {
    data class Token(val text: String) : AgentEvent
    data class ToolCalled(val call: ToolCall) : AgentEvent
    data class ToolRan(val name: String, val result: ToolResult) : AgentEvent
    data class Declined(val call: ToolCall) : AgentEvent
}

/**
 * The loop: render, generate, read one tool call, run it, feed the result back.
 *
 * Bounded by [maxRounds] because a small model will happily call list_files forever. The
 * approval gate sits here rather than in the shell so that no tool can forget it: a tool
 * that says [Tool.asks] never runs its arguments without the user's yes.
 */
class Agent(
    private val llm: Llm,
    private val tools: List<Tool>,
    private val maxRounds: Int = 12,
    private val maxTokens: Int = 1024,
    private val onEvent: (AgentEvent) -> Unit = {},
    private val approve: suspend (ToolCall) -> Boolean = { false },
) {
    private val system = Prompt.system(tools)
    private val specs = tools.map { it.spec }

    suspend fun turn(history: MutableList<Message>, userText: String): String {
        history += Message(Role.USER, userText)
        repeat(maxRounds) {
            val prompt = listOf(Message(Role.SYSTEM, system)) + history
            val reply = llm.generate(prompt, maxTokens) { onEvent(AgentEvent.Token(it)) }
            if (reply.isBlank()) {
                history += Message(Role.ASSISTANT, reply)
                return reply
            }
            when (val parsed = Protocol.parse(reply, specs)) {
                is Parsed.None -> {
                    history += Message(Role.ASSISTANT, reply)
                    return reply
                }
                is Parsed.Broken -> {
                    history += Message(Role.ASSISTANT, reply)
                    history += Message(
                        Role.USER,
                        "That tool block could not be read: ${parsed.reason} " +
                            "Reply again with one <tool name=\"list_files\"></tool> block.",
                    )
                }
                is Parsed.Call -> {
                    history += Message(Role.ASSISTANT, reply)
                    val call = parsed.call
                    onEvent(AgentEvent.ToolCalled(call))
                    val tool = tools.firstOrNull { it.spec.name == call.name }
                    val declined = tool != null && tool.asks && !approve(call)
                    val result = when {
                        tool == null -> ToolResult(
                            "There is no tool called \"${call.name}\". Tools: " +
                                tools.joinToString { it.spec.name },
                            ok = false,
                        )
                        declined -> ToolResult(
                            "The user declined this command. Do not run it again; explain or try another way.",
                            ok = false,
                        )
                        else -> runCatching { tool.run(call.args) }
                            .getOrElse { ToolResult("The tool failed: ${it.message}", ok = false) }
                    }
                    if (declined) onEvent(AgentEvent.Declined(call))
                    else onEvent(AgentEvent.ToolRan(call.name, result))
                    val flag = if (result.ok) "" else " ok=\"false\""
                    history += Message(
                        Role.USER,
                        "<tool_result name=\"${call.name}\"$flag>\n${result.text}\n</tool_result>",
                    )
                }
            }
        }
        val stop = "Stopped after $maxRounds rounds without an answer."
        history += Message(Role.ASSISTANT, stop)
        return stop
    }
}
