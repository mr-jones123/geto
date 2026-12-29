package io.github.mrjones123.geto.ui

import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class MarkdownParserTest {
    @Test
    fun `parses headings, code blocks, lists, quotes, tables, and rules`() {
        val md = """
            # Title
            Intro paragraph.

            - First bullet
            - Second bullet

            1. Step one
            2. Step two

            > A quoted note

            ```kotlin
            fun hi() = 42
            ```

            | Model | Size |
            | --- | --- |
            | Ouro-1.4B | 1.5 GB |

            ---
        """.trimIndent()
        val blocks = MarkdownParser.parseBlocks(md)
        assertThat(blocks[0]).isEqualTo(MarkdownBlock.Heading(1, "Title"))
        assertThat(blocks[1]).isEqualTo(MarkdownBlock.Paragraph("Intro paragraph."))
        assertThat(blocks[2]).isEqualTo(MarkdownBlock.BulletItem("First bullet", 0))
        assertThat(blocks[3]).isEqualTo(MarkdownBlock.BulletItem("Second bullet", 0))
        assertThat(blocks[4]).isEqualTo(MarkdownBlock.NumberedItem("1", "Step one", 0))
        assertThat(blocks[5]).isEqualTo(MarkdownBlock.NumberedItem("2", "Step two", 0))
        assertThat(blocks[6]).isEqualTo(MarkdownBlock.Blockquote("A quoted note"))
        assertThat(blocks[7]).isEqualTo(MarkdownBlock.CodeBlock("kotlin", "fun hi() = 42"))
        assertThat(blocks[8]).isEqualTo(MarkdownBlock.Table(listOf("Model", "Size"), listOf(listOf("Ouro-1.4B", "1.5 GB"))))
        assertThat(blocks[9]).isEqualTo(MarkdownBlock.HorizontalRule)
    }

    @Test
    fun `parses inline bold, italic, code, and preserves snake_case`() {
        val annotated = MarkdownParser.parseInline("Use **bold**, *italics*, `code()`, and my_var_name.")
        assertThat(annotated.text).isEqualTo("Use bold, italics, code(), and my_var_name.")
        assertThat(annotated.spanStyles.any { it.item.fontWeight == FontWeight.Bold }).isTrue()
        assertThat(annotated.spanStyles.any { it.item.fontStyle == FontStyle.Italic }).isTrue()
    }
}
