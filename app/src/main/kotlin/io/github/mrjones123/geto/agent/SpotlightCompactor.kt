package io.github.mrjones123.geto.agent

import io.github.mrjones123.geto.llm.SpotlightScorer

data class FoldResult(
    val foldedText: String,
    val keptLineIndices: List<Int>,
    val totalLines: Int,
    val estimatedTokens: Int,
)

data class CompactionResult(
    val compactedHistory: List<Message>,
    val preservedText: String,
    val originalTokens: Int,
    val compactedTokens: Int,
    val keptLines: Int,
    val totalLines: Int,
    val elapsedMs: Long,
)

/**
 * Zero-generation conversation compactor powered by a tiny Spotlight attention scorer.
 *
 * Older turns are serialized into verbatim lines, scored by multi-cue attention (active query,
 * user requirements/decisions, and tools/outputs) minus a neutral baseline, and folded with a
 * symmetric neighbor halo to fit [tokenBudget].
 */
class SpotlightCompactor(
    private val scorer: SpotlightScorer,
) {
    fun compactHistory(
        history: List<Message>,
        activePrompt: String,
        tokenBudget: Int = 400,
        keepRecentMessages: Int = 2,
        halo: Int = 1,
    ): CompactionResult {
        val t0 = System.nanoTime()
        val splitIdx = (history.size - keepRecentMessages).coerceAtLeast(0)
        if (splitIdx == 0) {
            val orig = estimateMessagesTokens(history)
            return CompactionResult(history, "", orig, orig, 0, 0, 0L)
        }

        val older = history.subList(0, splitIdx)
        val recent = history.subList(splitIdx, history.size)
        val lines = serializeMessages(older)
        val document = lines.joinToString("\n")
        val originalTokens = estimateTokens(document)

        val cues = listOf(
            activePrompt.ifBlank { "current user goal and question" },
            "user requirements, constraints, decisions, names, codes, and numbers",
            "file paths, commands run, tool outputs, errors, and code changes",
        )
        val scores = scorer.scoreLines(document, cues)
        val fold = foldLines(lines, scores, maxTokens = tokenBudget, halo = halo)

        val compactedMsg = Message(
            role = Role.USER,
            content = "[Earlier conversation — verbatim Spotlight excerpts]\n${fold.foldedText}",
        )
        val newHistory = listOf(compactedMsg) + recent
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
        return CompactionResult(
            compactedHistory = newHistory,
            preservedText = fold.foldedText,
            originalTokens = originalTokens,
            compactedTokens = fold.estimatedTokens,
            keptLines = fold.keptLineIndices.size,
            totalLines = fold.totalLines,
            elapsedMs = elapsedMs,
        )
    }

    companion object {
        fun estimateTokens(text: String): Int = ((text.length + 3) / 4).coerceAtLeast(1)

        fun estimateMessagesTokens(messages: List<Message>): Int =
            messages.sumOf { m -> estimateTokens(m.content) + m.toolCalls.sumOf { estimateTokens(it.arguments) } }

        fun serializeMessages(messages: List<Message>): List<String> {
            val out = mutableListOf<String>()
            for (m in messages) {
                val tag = when (m.role) {
                    Role.USER -> "[USER]"
                    Role.ASSISTANT -> "[ASSISTANT]"
                    Role.TOOL -> "[TOOL ${m.toolName.ifBlank { "output" }}]"
                    Role.SYSTEM -> "[SYSTEM]"
                }
                val bodyLines = m.content.replace("\r\n", "\n").lines().filter { it.isNotBlank() }
                if (bodyLines.isEmpty() && m.toolCalls.isNotEmpty()) {
                    for (c in m.toolCalls) out += "$tag call ${c.name}(${c.arguments.take(240)})"
                } else {
                    bodyLines.forEachIndexed { idx, line ->
                        out += if (idx == 0) "$tag $line" else "  $line"
                    }
                }
            }
            return out
        }

        /**
         * Budget-constrained halo folding matching openspotlight-mini Section 3.7:
         * ranks lines by descending score, keeps center + symmetric halo while within [maxTokens],
         * and replaces dropped spans with `... [folded lines A-B] ...`.
         */
        fun foldLines(
            lines: List<String>,
            scores: FloatArray,
            maxTokens: Int,
            halo: Int = 1,
        ): FoldResult {
            if (lines.isEmpty()) return FoldResult("", emptyList(), 0, 0)
            val costs = IntArray(lines.size) { i -> estimateTokens(lines[i]) }
            val ranked = lines.indices.sortedWith(
                compareByDescending<Int> { i -> if (i < scores.size) scores[i] else 0f }
                    .thenBy { it },
            )
            val kept = BooleanArray(lines.size)
            var used = 0

            fun tryKeep(idx: Int): Boolean {
                if (idx !in lines.indices || kept[idx]) return true
                if (used + costs[idx] > maxTokens && used > 0) return false
                kept[idx] = true
                used += costs[idx]
                return true
            }

            for (center in ranked) {
                if (!tryKeep(center)) continue
                for (d in 1..halo) {
                    tryKeep(center - d)
                    tryKeep(center + d)
                }
                if (used >= maxTokens) break
            }

            val sb = StringBuilder()
            val keptIndices = mutableListOf<Int>()
            var i = 0
            while (i < lines.size) {
                if (kept[i]) {
                    if (sb.isNotEmpty()) sb.append('\n')
                    sb.append(lines[i])
                    keptIndices += i
                    i++
                } else {
                    val start = i
                    while (i < lines.size && !kept[i]) i++
                    val end = i - 1
                    if (sb.isNotEmpty()) sb.append('\n')
                    sb.append("... [folded lines ${start + 1}-${end + 1}] ...")
                }
            }
            return FoldResult(
                foldedText = sb.toString(),
                keptLineIndices = keptIndices,
                totalLines = lines.size,
                estimatedTokens = used,
            )
        }
    }
}
