package io.github.mrjones123.geto.llm

import android.util.Log
import io.github.mrjones123.geto.agent.Llm
import io.github.mrjones123.geto.agent.Message
import io.github.mrjones123.geto.agent.Reply
import io.github.mrjones123.geto.agent.ToolSpec
import io.github.mrjones123.geto.agent.Wire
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
interface RoutedLlm : Llm {
    var device: String?
    var gpuLayers: Int
    var draftPath: String?
    val lastStats: GenStats?
    fun devices(): List<String>
}

class NativeLlama(
    private val libDir: String,
    private val contextTokens: Int = 4096,
    private val threads: Int = 4,
) : RoutedLlm {
    private var handle: Long = 0L

    init {
        nativeInit(libDir)
    }

    /** Layers to offload to the device below; 0 keeps everything on the CPU. */
    override var gpuLayers: Int = 0

    /**
     * Where the model runs. Null or "CPU" keeps everything on the CPU (so [gpuLayers] is 0).
     * "Hybrid" pins no ggml device, leaving the layers to llama.cpp's scheduler, which splits
     * tensors between the offload backend (ggml-hexagon) and the CPU. Any other name is a ggml
     * device name such as "HTP0" or "GPUOpenCL" and pins the offload to it. An attached draft
     * model follows the target: on the CPU when the target is, hybrid with a hybrid target,
     * and pinned to the same device when the target is.
     */
    override var device: String? = null

    /** A DFlash2 draft GGUF attached for speculative decoding, or null for plain decoding. */
    override var draftPath: String? = null

    /** What the last [generate] cost. */
    override var lastStats: GenStats? = null
        private set

    override val isLoaded: Boolean get() = handle != 0L

    /** The devices this build registered, as name:kind pairs, e.g. CPU:cpu,HTP0:gpu. */
    override fun devices(): List<String> = nativeDevices().split(',').filter { it.isNotEmpty() }

    override suspend fun load(path: String) {
        withContext(generationLane) {
            if (handle != 0L) {
                nativeFree(handle)
                handle = 0L
            }
            handle = nativeLoad(path, contextTokens, threads, gpuLayers, device, draftPath)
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
        tools: List<ToolSpec>,
        maxTokens: Int,
        enableThinking: Boolean,
        onToken: (String) -> Unit,
    ): Reply = withContext(generationLane) {
        val h = handle
        check(h != 0L) { "No model is loaded." }
        val prompt = nativeChatPrompt(
            h,
            Wire.messagesJson(messages),
            Wire.toolsJson(tools),
            enableThinking,
        )
        check(prompt.isNotEmpty()) { "Could not render the prompt with the model's chat template." }
        val start = System.nanoTime()
        var firstToken = 0L
        var tokens = 0
        val raw = nativeGenerate(h, prompt, maxTokens, TokenSink { piece ->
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
        Wire.parseReply(nativeChatParse(h, raw))
    }

    override fun cancel() {
        val h = handle
        if (h != 0L) nativeCancel(h)
    }

    /** True when the loaded model is a decision model (LiquidAI d1 / LFM3-D1). */
    fun isDecision(): Boolean {
        val h = handle
        return h != 0L && nativeIsDecision(h)
    }

    /**
     * Answers decision questions about [stateJson] in one forward pass, no generation.
     * Throws IllegalArgumentException with the native message on a bad prompt (too long,
     * bad question) and IllegalStateException when the model is not a decision model.
     */
    suspend fun decide(stateJson: String, questionsJson: String): String = withContext(generationLane) {
        val h = handle
        check(h != 0L) { "No model is loaded." }
        nativeDecide(h, stateJson, questionsJson)
    }

    private external fun nativeInit(libDir: String)
    private external fun nativeDevices(): String
    private external fun nativeLoad(path: String, nCtx: Int, nThreads: Int, gpuLayers: Int, device: String?, draftPath: String?): Long
    private external fun nativeFree(handle: Long)
    private external fun nativeChatPrompt(handle: Long, messagesJson: String, toolsJson: String, enableThinking: Boolean): String
    private external fun nativeChatParse(handle: Long, text: String): String
    private external fun nativeGenerate(handle: Long, prompt: String, maxTokens: Int, sink: TokenSink): String
    private external fun nativeCancel(handle: Long)
    private external fun nativeIsDecision(handle: Long): Boolean
    private external fun nativeDecide(handle: Long, stateJson: String, questionsJson: String): String

    companion object {
        init {
            System.loadLibrary("geto")
        }
    }
}
