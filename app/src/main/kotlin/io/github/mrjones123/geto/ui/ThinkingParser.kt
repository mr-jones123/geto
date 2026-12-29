package io.github.mrjones123.geto.ui

/** Separated reasoning ("thinking") and visible answer for an assistant message or live stream. */
data class ParsedThinking(
    val thinking: String,
    val answer: String,
    val isThinking: Boolean = false,
)

/**
 * Extracts model reasoning blocks (`<think>...</think>`, `<thought>...</thought>`,
 * `<|thought|>...<|/thought|>`, `<reasoning>...</reasoning>`, and prompt-prefilled blocks that
 * only emit a closing `</think>`) so thinking is kept out of the main answer both while streaming
 * and after completion.
 */
object ThinkingParser {
    private data class TagPair(val open: String, val close: String)
    private data class TagMatch(val index: Int, val pair: TagPair, val isOpen: Boolean)
    private class ParseState(
        val thoughts: MutableList<String> = mutableListOf(),
        val answer: StringBuilder = StringBuilder(),
        var cursor: Int = 0,
        var activeThinking: Boolean = false,
    )

    private val TAGS = listOf(
        TagPair("<think>", "</think>"),
        TagPair("<thought>", "</thought>"),
        TagPair("<|thought|>", "<|/thought|>"),
        TagPair("<reasoning>", "</reasoning>"),
        TagPair("<|begin_of_thought|>", "<|end_of_thought|>"),
    )

    private val ALL_TAG_PREFIXES = TAGS.flatMap { listOf(it.open, it.close) }

    /**
     * Parses [raw] into hidden thinking and visible answer.
     *
     * When [streaming] is true, an unclosed opening tag sets [ParsedThinking.isThinking] = true
     * and any trailing partial tag fragment (e.g. `</thi`) is trimmed from the visible answer so
     * raw tag characters do not flicker on screen.
     */
    fun parse(
        raw: String,
        explicitReasoning: String = "",
        streaming: Boolean = false,
    ): ParsedThinking {
        val st = ParseState()
        if (explicitReasoning.isNotBlank()) st.thoughts += explicitReasoning.trim()

        while (st.cursor < raw.length) {
            val next = findNextTag(raw, st.cursor)
            if (next == null) {
                st.answer.append(raw, st.cursor, raw.length)
                break
            }
            if (next.isOpen) consumeOpenTag(raw, next, streaming, st)
            else consumeOrphanCloseTag(raw, next, st)
        }

        val rawAnswer = st.answer.toString().let { if (streaming) stripTrailingPartialTag(it) else it }
        return ParsedThinking(
            thinking = st.thoughts.distinct().joinToString("\n\n").trim(),
            answer = if (streaming) rawAnswer.trimStart() else rawAnswer.trim(),
            isThinking = st.activeThinking,
        )
    }

    private fun consumeOpenTag(raw: String, match: TagMatch, streaming: Boolean, st: ParseState) {
        if (match.index > st.cursor) st.answer.append(raw, st.cursor, match.index)
        val contentStart = match.index + match.pair.open.length
        val closeIdx = raw.indexOf(match.pair.close, startIndex = contentStart, ignoreCase = true)
        if (closeIdx >= 0) {
            raw.substring(contentStart, closeIdx).trim().takeIf { it.isNotEmpty() }?.let(st.thoughts::add)
            st.cursor = closeIdx + match.pair.close.length
        } else {
            raw.substring(contentStart).trim().takeIf { it.isNotEmpty() }?.let(st.thoughts::add)
            st.activeThinking = streaming
            st.cursor = raw.length
        }
    }

    private fun consumeOrphanCloseTag(raw: String, match: TagMatch, st: ParseState) {
        if (match.index > st.cursor) st.answer.append(raw, st.cursor, match.index)
        st.answer.toString().trim().takeIf { it.isNotEmpty() }?.let(st.thoughts::add)
        st.answer.setLength(0)
        st.cursor = match.index + match.pair.close.length
    }

    private fun findNextTag(text: String, from: Int): TagMatch? {
        var best: TagMatch? = null
        for (pair in TAGS) {
            val openIdx = text.indexOf(pair.open, startIndex = from, ignoreCase = true)
            if (openIdx >= 0 && (best == null || openIdx < best.index)) {
                best = TagMatch(openIdx, pair, isOpen = true)
            }
            val closeIdx = text.indexOf(pair.close, startIndex = from, ignoreCase = true)
            if (closeIdx >= 0 && (best == null || closeIdx < best.index)) {
                best = TagMatch(closeIdx, pair, isOpen = false)
            }
        }
        return best
    }

    private fun stripTrailingPartialTag(text: String): String {
        val lastLt = text.lastIndexOf('<')
        if (lastLt < 0) return text
        val tail = text.substring(lastLt)
        if (tail.length > 24 || '\n' in tail) return text
        val matchesPrefix = ALL_TAG_PREFIXES.any { tag -> tag.startsWith(tail, ignoreCase = true) }
        return if (matchesPrefix) text.substring(0, lastLt) else text
    }

    /** Returns the opening thinking tag if [prompt] ends with one (prompt-prefilled thinking). */
    fun prefilledOpenTag(prompt: String): String? {
        val trimmed = prompt.trimEnd()
        return TAGS.firstOrNull { trimmed.endsWith(it.open, ignoreCase = true) }?.open
    }
}
