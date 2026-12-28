package io.github.mrjones123.geto.llm

import io.github.mrjones123.geto.agent.Message
import io.github.mrjones123.geto.agent.Reply
import io.github.mrjones123.geto.agent.ToolSpec
import kotlinx.coroutines.CompletableDeferred

/**
 * A JVM stand-in for llama.cpp: records what was routed and loaded, can hold a load open on a
 * gate, and can fail the next load. The loaded backend is whatever [device] was when load ran.
 */
class DeviceFake(private val registered: List<String> = listOf("CPU", "GPUOpenCL", "Hybrid", "HTP0")) : RoutedLlm {
    override var device: String? = null
    override var gpuLayers = 0
    override var draftPath: String? = null
    override val lastStats: GenStats? = null
    override fun cancel() = Unit
    override fun devices(): List<String> = registered.map { "$it:gpu" }

    private var loaded: Boolean = false
    override val isLoaded: Boolean get() = loaded

    data class Load(val path: String, val device: String?, val gpuLayers: Int, val draft: String?)

    val loads = mutableListOf<Load>()
    var unloads = 0
    var failNext = false

    /** When set, a load waits for this gate before it finishes. */
    var gate: CompletableDeferred<Unit>? = null

    /** When set, generate waits on it before replying; lets a test hold a turn open. */
    var release: CompletableDeferred<Unit>? = null

    override suspend fun generate(
        messages: List<Message>,
        tools: List<ToolSpec>,
        maxTokens: Int,
        enableThinking: Boolean,
        onToken: (String) -> Unit,
    ): Reply {
        release?.await()
        onToken("hi")
        return Reply(content = "hi there")
    }

    override suspend fun load(path: String) {
        loads += Load(path, device, gpuLayers, draftPath)
        gate?.await()
        if (failNext) {
            failNext = false
            loaded = false
            error("native load failed")
        }
        loaded = true
    }

    override fun unload() {
        unloads += 1
        loaded = false
    }

    /** The backend the loaded model runs on: a raw name, never Auto. */
    val loadedDevice: String get() = device ?: DEVICE_CPU

    val lastLoad: Load get() = loads.last()
}
