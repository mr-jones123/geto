package io.github.mrjones123.geto.agent

/** What the turn is doing, for the screen to show while it happens. */
sealed interface AgentEvent {
    data class Token(val text: String) : AgentEvent
    data class ToolCalled(val call: ToolCall) : AgentEvent
    data class ToolRan(val name: String, val result: ToolResult) : AgentEvent
    data class Declined(val call: ToolCall) : AgentEvent
}

/**
 * The loop: render with the model's own template, generate, read its native tool calls,
 * run them, feed the results back as tool messages.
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
    private val enableThinking: Boolean = true,
    private val onEvent: (AgentEvent) -> Unit = {},
    private val approve: suspend (ToolCall) -> Boolean = { false },
) {
    private val system = Prompt.system()
    private val specs = tools.map { it.spec }

    suspend fun turn(history: MutableList<Message>, userText: String): String {
        history += Message(Role.USER, userText)
        repeat(maxRounds) {
            val prompt = listOf(Message(Role.SYSTEM, system)) + history
            val reply = llm.generate(prompt, specs, maxTokens, enableThinking) {
                onEvent(AgentEvent.Token(it))
            }
            if (reply.toolCalls.isEmpty()) {
                history += Message(Role.ASSISTANT, reply.content)
                return reply.content.trim()
            }
            history += Message(Role.ASSISTANT, reply.content, toolCalls = reply.toolCalls, reasoning = reply.reasoning)
            for (invocation in reply.toolCalls) {
                val call = ToolCall(invocation.name, Wire.argsMap(invocation.arguments))
                onEvent(AgentEvent.ToolCalled(call))
                val tool = tools.firstOrNull { it.spec.name == invocation.name }
                val declined = tool != null && tool.asks && !approve(call)
                val result = when {
                    tool == null -> ToolResult(
                        "There is no tool called \"${invocation.name}\". Tools: " +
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
                history += Message(
                    Role.TOOL,
                    content = result.text,
                    toolCallId = invocation.id,
                    toolName = invocation.name,
                )
            }
        }
        val stop = "Stopped after $maxRounds rounds without an answer."
        history += Message(Role.ASSISTANT, stop)
        return stop
    }
}
