package io.github.alpharomercoma.geto.llm

import io.github.alpharomercoma.geto.agent.Llm
import io.github.alpharomercoma.geto.agent.Message
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** llama.cpp is not thread-safe, so every call into it runs on this one lane. */
private val generationLane = Dispatchers.IO.limitedParallelism(1)

/** The callback JNI calls for each token piece. */
fun interface TokenSink {
    fun onToken(text: String)
}

/** The GGUF model, through llama.cpp's C API. */
class NativeLlama(
    private val contextTokens: Int = 4096,
    private val threads: Int = 4,
) : Llm {
    private var handle: Long = 0L

    override val isLoaded: Boolean get() = handle != 0L

    override suspend fun load(path: String) {
        withContext(generationLane) {
            if (handle != 0L) {
                nativeFree(handle)
                handle = 0L
            }
            handle = nativeLoad(path, contextTokens, threads)
            check(handle != 0L) { "Could not load the model from $path." }
        }
    }

    override fun unload() {
        if (handle != 0L) {
            nativeFree(handle)
            handle = 0L
        }
    }

    override suspend fun generate(
        messages: List<Message>,
        maxTokens: Int,
        onToken: (String) -> Unit,
    ): String = withContext(generationLane) {
        val h = handle
        check(h != 0L) { "No model is loaded." }
        val roles = Array(messages.size) { messages[it].role.value }
        val contents = Array(messages.size) { messages[it].content }
        val fromTemplate = nativeRender(h, roles, contents)
        val prompt = fromTemplate.ifEmpty { chatMl(messages) }
        nativeGenerate(h, prompt, maxTokens, TokenSink { onToken(it) })
    }

    override fun cancel() {
        val h = handle
        if (h != 0L) nativeCancel(h)
    }

    private external fun nativeLoad(path: String, nCtx: Int, nThreads: Int): Long
    private external fun nativeFree(handle: Long)
    private external fun nativeRender(handle: Long, roles: Array<String>, contents: Array<String>): String
    private external fun nativeGenerate(handle: Long, prompt: String, maxTokens: Int, sink: TokenSink): String
    private external fun nativeCancel(handle: Long)

    companion object {
        init {
            System.loadLibrary("geto")
        }
    }
}

/** ChatML, which is what every model we run understands, when its own template cannot be used. */
internal fun chatMl(messages: List<Message>): String = buildString {
    for (message in messages) {
        append("<|im_start|>").append(message.role.value).append('\n')
            .append(message.content).append("<|im_end|>\n")
    }
    append("<|im_start|>assistant\n")
}
