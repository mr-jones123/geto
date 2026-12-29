package io.github.mrjones123.geto.ui

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ThinkingParserTest {
    @Test
    fun `separates closed think block from visible answer`() {
        val parsed = ThinkingParser.parse("<think>Let me check 2+2.</think>\nThe answer is 4.")
        assertThat(parsed.thinking).isEqualTo("Let me check 2+2.")
        assertThat(parsed.answer).isEqualTo("The answer is 4.")
        assertThat(parsed.isThinking).isFalse()
    }

    @Test
    fun `hides unclosed think block while streaming`() {
        val parsed = ThinkingParser.parse("<think>Working through step 1", streaming = true)
        assertThat(parsed.thinking).isEqualTo("Working through step 1")
        assertThat(parsed.answer).isEmpty()
        assertThat(parsed.isThinking).isTrue()
    }

    @Test
    fun `handles orphan closing tag when prompt prefilled think`() {
        val parsed = ThinkingParser.parse("Internal reasoning here.\n</think>\nFinal reply.")
        assertThat(parsed.thinking).isEqualTo("Internal reasoning here.")
        assertThat(parsed.answer).isEqualTo("Final reply.")
        assertThat(parsed.isThinking).isFalse()
    }

    @Test
    fun `strips partial trailing tag while streaming`() {
        val parsed = ThinkingParser.parse("Hello </thi", streaming = true)
        assertThat(parsed.answer).isEqualTo("Hello ")
    }

    @Test
    fun `merges explicit reasoning without duplicating inline think`() {
        val parsed = ThinkingParser.parse("Final answer", explicitReasoning = "Deep thought")
        assertThat(parsed.thinking).isEqualTo("Deep thought")
        assertThat(parsed.answer).isEqualTo("Final answer")
    }

    @Test
    fun `detects prompt prefilled open thinking tag`() {
        assertThat(ThinkingParser.prefilledOpenTag("<|im_start|>assistant\n<think>\n")).isEqualTo("<think>")
        assertThat(ThinkingParser.prefilledOpenTag("<|im_start|>assistant\n")).isNull()
    }
}
