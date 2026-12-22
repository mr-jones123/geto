package io.github.mrjones123.geto.llm

import android.util.Log
import io.github.mrjones123.geto.agent.Llm
import io.github.mrjones123.geto.agent.Message
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** llama.cpp is not thread-safe, so every call into it runs on this one lane. */
private val generationLane = Dispatchers.IO.limitedParallelism(1)

/** The callback JNI calls for each token piece. */
fun interface TokenSink {
    fun onToken(text: String)
}

/** Timings of one generation, for the screen and the GetoPerf log line. */
data class GenStats(
    val device: String,
    val tokens: Int,
    val ttftMs: Double,
    val decodeTps: Double,
    val totalMs: Double,
) {
    fun line(): String =
        "device=$device tokens=$tokens ttftMs=${"%.1f".format(ttftMs)} " +
            "decodeTps=${"%.2f".format(decodeTps)} totalMs=${"%.1f".format(totalMs)}"
}

/** The GGUF model, through llama.cpp's C API and whichever ggml backends are packaged. */
class NativeLlama(
    private val libDir: String,
    private val contextTokens: Int = 4096,
    private val threads: Int = 4,
) : Llm {
    private var handle: Long = 0L

    init {
        nativeInit(libDir)
    }

    /** Layers to offload to the device below; 0 keeps everything on the CPU. */
    var gpuLayers: Int = 0

    /** The ggml device to offload to (HTP0 and the like), or null for the default. */
    var device: String? = null

    /** What the last [generate] cost. */
    var lastStats: GenStats? = null
        private set

    override val isLoaded: Boolean get() = handle != 0L

    /** The devices this build registered, as name:kind pairs, e.g. CPU:cpu,HTP0:gpu. */
    fun devices(): List<String> = nativeDevices().split(',').filter { it.isNotEmpty() }

    override suspend fun load(path: String) {
        withContext(generationLane) {
            if (handle != 0L) {
                nativeFree(handle)
                handle = 0L
            }
            handle = nativeLoad(path, contextTokens, threads, gpuLayers, device)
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
        val start = System.nanoTime()
        var firstToken = 0L
        var tokens = 0
        val reply = nativeGenerate(h, prompt, maxTokens, TokenSink { piece ->
            if (firstToken == 0L) firstToken = System.nanoTime()
            tokens += 1
            onToken(piece)
        })
        val end = System.nanoTime()
        val firstAt = if (firstToken == 0L) end else firstToken
        val decode = if (tokens > 1 && end > firstAt) {
            (tokens - 1) / ((end - firstAt) / 1_000_000_000.0)
        } else {
            0.0
        }
        lastStats = GenStats(
            device = device ?: "CPU",
            tokens = tokens,
            ttftMs = (firstAt - start) / 1_000_000.0,
            decodeTps = decode,
            totalMs = (end - start) / 1_000_000.0,
        )
        Log.i("GetoPerf", "GEN " + lastStats!!.line())
        reply
    }

    override fun cancel() {
        val h = handle
        if (h != 0L) nativeCancel(h)
    }

    private external fun nativeInit(libDir: String)
    private external fun nativeDevices(): String
    private external fun nativeLoad(path: String, nCtx: Int, nThreads: Int, gpuLayers: Int, device: String?): Long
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
