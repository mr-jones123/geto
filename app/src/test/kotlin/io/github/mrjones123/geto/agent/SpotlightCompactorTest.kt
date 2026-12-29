package io.github.mrjones123.geto.agent

import com.google.common.truth.Truth.assertThat
import io.github.mrjones123.geto.llm.SpotlightScorer
import org.junit.Test

class SpotlightCompactorTest {
    @Test
    fun `foldLines keeps top scored lines and symmetric halo verbatim within budget`() {
        val lines = listOf(
            "line 1 noise",
            "line 2 context before",
            "line 3 CRITICAL port=8443",
            "line 4 context after",
            "line 5 noise",
            "line 6 noise",
            "line 7 noise",
        )
        val scores = floatArrayOf(0.05f, 0.1f, 1.0f, 0.1f, 0.02f, 0.01f, 0.01f)
        val fold = SpotlightCompactor.foldLines(lines, scores, maxTokens = 20, halo = 1)
        assertThat(fold.foldedText).contains("line 2 context before")
        assertThat(fold.foldedText).contains("line 3 CRITICAL port=8443")
        assertThat(fold.foldedText).contains("line 4 context after")
        assertThat(fold.foldedText).contains("... [folded lines 5-7] ...")
    }

    @Test
    fun `compactHistory preserves recent messages and compacts older turns`() {
        val scorer = SpotlightScorer { doc, _ ->
            val lines = doc.lines()
            FloatArray(lines.size) { i ->
                if (lines[i].contains("8443") || lines[i].contains("Gson")) 1.0f else 0.05f
            }
        }
        val compactor = SpotlightCompactor(scorer)
        val history = listOf(
            Message(Role.USER, "We are building ProjectKestrel.\nPort must be 8443.\nNever use Gson."),
            Message(Role.ASSISTANT, "Understood, noted."),
            Message(Role.USER, "Here is a huge log:\n" + (1..40).joinToString("\n") { "INFO heartbeat tick $it ok" }),
            Message(Role.ASSISTANT, "Log looks healthy."),
            Message(Role.USER, "Ready for next step?"),
            Message(Role.ASSISTANT, "Yes, ready."),
        )
        val res = compactor.compactHistory(history, activePrompt = "Confirm port and forbidden lib", tokenBudget = 80)
        assertThat(res.preservedText).contains("8443")
        assertThat(res.preservedText).contains("Gson")
        assertThat(res.preservedText).contains("folded lines")
        assertThat(res.compactedHistory).hasSize(3) // 1 compacted older block + 2 recent
        assertThat(res.compactedTokens).isLessThan(res.originalTokens)
    }
}
