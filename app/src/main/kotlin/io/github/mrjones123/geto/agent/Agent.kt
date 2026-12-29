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
    private val maxTokens: Int = 8192,
    private val enableThinking: Boolean = true,
    private val onEvent: (AgentEvent) -> Unit = {},
    private val approve: suspend (ToolCall) -> Boolean = { false },
    private val compactor: SpotlightCompactor? = null,
    private val compactAtTokens: Int = 0,
    private val compactBudgetTokens: Int = 450,
    private val onCompacted: ((CompactionResult) -> Unit)? = null,
) {
    private val system = Prompt.system()
    private val specs = tools.map { it.spec }

    suspend fun turn(history: MutableList<Message>, userText: String): String {
        if (compactor != null && compactAtTokens > 0 &&
            SpotlightCompactor.estimateMessagesTokens(history) >= compactAtTokens
        ) {
            val res = compactor.compactHistory(history, activePrompt = userText, tokenBudget = compactBudgetTokens)
            history.clear()
            history += res.compactedHistory
            onCompacted?.invoke(res)
        }
        history += Message(Role.USER, userText)
        for (round in 1..maxRounds) {
            val prompt = listOf(Message(Role.SYSTEM, system)) + history
            val reply = llm.generate(prompt, specs, maxTokens, enableThinking) {
                onEvent(AgentEvent.Token(it))
            }
            if (reply.toolCalls.isEmpty()) {
                history += Message(Role.ASSISTANT, reply.content, reasoning = reply.reasoning)
                return reply.content.trim()
            }
            val exhausted = exhaustedWrite(reply)
            if (exhausted != null) {
                val stop = exhaustedWriteMessage(round, reply)
                history += Message(Role.ASSISTANT, stop)
                return stop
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

    /** A write whose arguments were cut by a truncated generation, so running it could save partial data. */
    private fun exhaustedWrite(reply: Reply): ToolInvocation? {
        if (!reply.truncated) return null
        return reply.toolCalls.firstOrNull { call ->
            if (call.name != "write_file") return@firstOrNull false
            val spec = tools.firstOrNull { it.spec.name == call.name }?.spec ?: return@firstOrNull true
            val args = Wire.argsMap(call.arguments)
            spec.args.any { it.required && args[it.name] == null }
        }
    }

    private fun exhaustedWriteMessage(round: Int, reply: Reply): String {
        val remaining = if (reply.contextTokens > 0) {
            (reply.contextTokens - reply.promptTokens).coerceAtLeast(0)
        } else {
            reply.outputBudget
        }
        val limit = if (reply.contextLimited) "context limit" else "output limit"
        return "Stopped on round $round: write_file was truncated at the $limit after " +
            "${reply.generatedTokens} of ${reply.outputBudget} output tokens " +
            "(prompt ${reply.promptTokens} of ${reply.contextTokens} tokens, $remaining remaining). " +
            "The write does not fit in the output space, so it was not run and will not be retried."
    }
}
