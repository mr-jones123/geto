package io.github.mrjones123.geto.llm

import java.io.Closeable
import java.io.File

/** Zero-generation line relevance scorer (returns normalized [0, 1] scores per line). */
fun interface SpotlightScorer {
    fun scoreLines(document: String, cues: List<String>): FloatArray
}

/**
 * Native JNI wrapper for the zero-generation Spotlight attention compactor in libgeto.so.
 * Runs a single chunked CPU prefill pass on Qwen3.5-0.8B (layers [3, 7, 11]) with zero output
 * tokens and neutral-query subtraction.
 */
class NativeSpotlight(
    private val contextTokens: Int = 8192,
    private val threads: Int = 4,
) : SpotlightScorer, Closeable {
    private var handle: Long = 0L

    val isLoaded: Boolean get() = handle != 0L

    fun load(path: String): Boolean {
        close()
        handle = nativeLoad(path, contextTokens, threads)
        return handle != 0L
    }

    override fun scoreLines(document: String, cues: List<String>): FloatArray {
        val h = handle
        if (h == 0L || document.isEmpty()) return FloatArray(0)
        return nativeScoreLines(h, document, cues.toTypedArray())
    }

    override fun close() {
        if (handle != 0L) {
            nativeFree(handle)
            handle = 0L
        }
    }

    private external fun nativeLoad(path: String, nCtx: Int, nThreads: Int): Long
    private external fun nativeScoreLines(handle: Long, document: String, cues: Array<String>): FloatArray
    private external fun nativeFree(handle: Long)

    companion object {
        init {
            System.loadLibrary("geto")
        }

        /** Finds a tiny Qwen3.5-0.8B spotlight GGUF in [modelsDir], if present. */
        fun findModel(modelsDir: File): File? =
            modelsDir.listFiles { f ->
                f.isFile && f.name.endsWith(".gguf", ignoreCase = true) &&
                    (f.name.contains("Qwen3.5-0.8B", ignoreCase = true) ||
                        f.name.contains("spotlight", ignoreCase = true))
            }?.minByOrNull { it.length() }
    }
}
