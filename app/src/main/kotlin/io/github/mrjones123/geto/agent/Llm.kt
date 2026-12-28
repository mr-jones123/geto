package io.github.mrjones123.geto.agent

/** What one generation came back with after the model's own template parser read it. */
data class Reply(
    val content: String = "",
    val reasoning: String = "",
    val toolCalls: List<ToolInvocation> = emptyList(),
    /** Tokens in the rendered prompt and the context window it was rendered against. */
    val promptTokens: Int = 0,
    val contextTokens: Int = 0,
    /** The output budget after clamping to the context window, and tokens generated. */
    val outputBudget: Int = 0,
    val generatedTokens: Int = 0,
    /** Generation stopped at the output budget without EOS, and the budget was clamped by context. */
    val truncated: Boolean = false,
    val contextLimited: Boolean = false,
)

/** The model, behind the smallest surface the harness needs. */
interface Llm {
    val isLoaded: Boolean

    /** Loads a GGUF file; the previous model, if any, is freed first. */
    suspend fun load(path: String)

    fun unload()

    /**
     * Renders [messages] with the model's own chat template (its native tool syntax for
     * [tools]) and generates up to [maxTokens]. [onToken] sees each piece as it arrives.
     */
    suspend fun generate(
        messages: List<Message>,
        tools: List<ToolSpec> = emptyList(),
        maxTokens: Int = 1024,
        enableThinking: Boolean = true,
        onToken: (String) -> Unit = {},
    ): Reply

    /** Stops the generation in progress, if there is one. */
    fun cancel()
}
