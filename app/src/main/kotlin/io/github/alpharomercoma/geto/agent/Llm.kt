package io.github.alpharomercoma.geto.agent

/** The model, behind the smallest surface the harness needs. */
interface Llm {
    val isLoaded: Boolean

    /** Loads a GGUF file; the previous model, if any, is freed first. */
    suspend fun load(path: String)

    fun unload()

    /**
     * Renders [messages] with the model's chat template and generates up to [maxTokens].
     * [onToken] is called as text arrives. Returns the whole reply.
     */
    suspend fun generate(
        messages: List<Message>,
        maxTokens: Int = 1024,
        onToken: (String) -> Unit = {},
    ): String

    /** Stops the generation in progress, if there is one. */
    fun cancel()
}
