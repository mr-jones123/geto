package io.github.mrjones123.geto.llm

import java.io.File

/**
 * The DFlash2 draft sitting beside a model: the same folder, the same base name, a name with
 * Dflash2 in it. Nanbeige4.3-3B-Q4_K_M.gguf pairs with Nanbeige4.3-3B-Dflash2-Q4_K_M.gguf.
 */
fun findDraft(modelPath: String): File? {
    val model = File(modelPath)
    if (model.name.contains("dflash2", ignoreCase = true)) return null
    val base = model.nameWithoutExtension.substringBefore("-Q").substringBefore("-q")
    if (base.isEmpty()) return null
    return model.parentFile?.listFiles()?.sortedBy { it.name }?.firstOrNull { f ->
        f.isFile && f.name.endsWith(".gguf") && f.name.contains("dflash2", ignoreCase = true) &&
            f.name.startsWith(base, ignoreCase = true)
    }
}
