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
    val promptTokens: Int = 0,
    val contextTokens: Int = 0,
    val outputBudget: Int = 0,
    val truncated: Boolean = false,
) {
    fun line(): String =
        "device=$device tokens=$tokens ttftMs=${"%.1f".format(ttftMs)} " +
            "decodeTps=${"%.2f".format(decodeTps)} totalMs=${"%.1f".format(totalMs)} " +
            "promptTokens=$promptTokens contextTokens=$contextTokens outputBudget=$outputBudget truncated=$truncated"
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
    /** 0 = model's full trained context window (llama_model_n_ctx_train), with safe OOM fallback. */
    private val contextTokens: Int = 0,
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

    /** Greedy argmax sampling instead of the default sampler; lookahead verification uses it. */
    var greedy: Boolean = false

    /** Lookahead verification row budget including the root; 0 or 1 keeps plain decoding. */
    var lookaheadRows: Int = 0

    /** Draft table mode: "replay", "prediction" or "hybrid"; replay is the default. */
    var lookaheadMode: String = "replay"

    /** Top-k width captured from Nanbeige's first loop for the prediction source. */
    var lookaheadTopK: Int = 4

    /** Maximum entries in each bounded suffix table for one request. */
    var lookaheadTableEntries: Int = 65536

    /** Opt-in tree draft shape; chain is the default. */
    var lookaheadTree: Boolean = false

    /** Capture-only control: log first-pass predictions for plain greedy decoding. */
    var capturePredictions: Boolean = false

    /** Token IDs of the last generation and the rendered prompt it ran on, for traces and replay. */
    var lastTokenIds: List<Int> = emptyList()
        private set
    var lastPromptTokenIds: List<Int> = emptyList()
        private set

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
            val candidates = if (contextTokens == 0) {
                listOf(0, 32_768, 16_384, 8_192, 4_096, 2_048)
            } else {
                listOf(contextTokens)
            }
            var loaded = 0L
            val deviceOrder = if (device != null && device != "CPU") listOf(device, "CPU") else listOf(device)
            outer@ for (dev in deviceOrder) {
                val layers = if (dev == "CPU") 0 else gpuLayers
                for (ctx in candidates) {
                    loaded = nativeLoad(path, ctx, threads, layers, dev, draftPath)
                    if (loaded != 0L) break@outer
                }
            }
            handle = loaded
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
        if (enableThinking) {
            io.github.mrjones123.geto.ui.ThinkingParser.prefilledOpenTag(prompt)?.let(onToken)
        }
        val start = System.nanoTime()
        var firstToken = 0L
        var pieces = 0
        val raw = nativeGenerate(h, prompt, maxTokens, TokenSink { piece ->
            if (firstToken == 0L) firstToken = System.nanoTime()
            pieces += 1
            onToken(piece)
        }, greedy, lookaheadRows, lookaheadModeInt(), lookaheadTopK, lookaheadTableEntries, lookaheadTree, capturePredictions)
        val end = System.nanoTime()
        val meta = nativeLastGeneration(h)
        val generated = meta.getOrElse(3) { pieces.toLong() }.toInt()
        lastTokenIds = nativeLastTokenIds(h).toList()
        lastPromptTokenIds = nativeLastPromptIds(h).toList()
        val firstAt = if (firstToken == 0L) end else firstToken
        val decode = if (generated > 1 && end > firstAt) {
            (generated - 1) / ((end - firstAt) / 1_000_000_000.0)
        } else {
            0.0
        }
        val flags = meta.getOrElse(4) { 0L }
        lastStats = GenStats(
            device = device ?: "CPU",
            tokens = generated,
            ttftMs = (firstAt - start) / 1_000_000.0,
            decodeTps = decode,
            totalMs = (end - start) / 1_000_000.0,
            promptTokens = meta.getOrElse(0) { 0L }.toInt(),
            contextTokens = meta.getOrElse(1) { 0L }.toInt(),
            outputBudget = meta.getOrElse(2) { 0L }.toInt(),
            truncated = flags and 1L != 0L,
        )
        Log.i("GetoPerf", "GEN " + lastStats!!.line())
        Wire.parseReply(nativeChatParse(h, raw)).copy(
            promptTokens = meta.getOrElse(0) { 0L }.toInt(),
            contextTokens = meta.getOrElse(1) { 0L }.toInt(),
            outputBudget = meta.getOrElse(2) { 0L }.toInt(),
            generatedTokens = generated,
            truncated = flags and 1L != 0L,
            contextLimited = flags and 2L != 0L,
        )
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

    /** Runs a fixed-context batch-width scaling sweep (M = 1,2,4,5,8,16,32) and logs ms + row-0 top-2 margins. */
    suspend fun rowScalingProbe(prompt: String, widthsCsv: String = "1,2,4,5,8,16,32", repeats: Int = 3): String =
        withContext(generationLane) {
            val h = handle
            check(h != 0L) { "No model is loaded." }
            nativeRowScalingProbe(h, prompt, widthsCsv, repeats)
        }

    private external fun nativeInit(libDir: String)
    private external fun nativeDevices(): String
    private external fun nativeLoad(path: String, nCtx: Int, nThreads: Int, gpuLayers: Int, device: String?, draftPath: String?): Long
    private external fun nativeFree(handle: Long)
    private external fun nativeChatPrompt(handle: Long, messagesJson: String, toolsJson: String, enableThinking: Boolean): String
    private external fun nativeChatParse(handle: Long, text: String): String
    private fun lookaheadModeInt(): Int = when (lookaheadMode) {
        "prediction" -> 1
        "hybrid" -> 2
        else -> 0
    }

    private external fun nativeGenerate(
        handle: Long,
        prompt: String,
        maxTokens: Int,
        sink: TokenSink,
        greedy: Boolean,
        lookaheadRows: Int,
        lookaheadMode: Int,
        lookaheadTopK: Int,
        lookaheadTableEntries: Int,
        lookaheadTree: Boolean,
        capturePredictions: Boolean,
    ): String
    private external fun nativeLastTokenIds(handle: Long): IntArray
    private external fun nativeLastPromptIds(handle: Long): IntArray
    private external fun nativeLastGeneration(handle: Long): LongArray
    private external fun nativeCancel(handle: Long)
    private external fun nativeIsDecision(handle: Long): Boolean
    private external fun nativeDecide(handle: Long, stateJson: String, questionsJson: String): String
    private external fun nativeRowScalingProbe(handle: Long, prompt: String, widthsCsv: String, repeats: Int): String

    companion object {
        init {
            System.loadLibrary("geto")
        }

        /** Sets a process env var (e.g. GGML_HEXAGON_FA_SELECT) before backend init. */
        fun setEnv(key: String, value: String) = nativeSetEnv(key, value)

        @JvmStatic
        private external fun nativeSetEnv(key: String, value: String)
    }
}
