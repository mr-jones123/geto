package io.github.mrjones123.geto.ui

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class RichContentTest {
    @Test
    fun `plain prose is not flagged as rich content`() {
        assertThat(RichContent.hasRichContent("Hello world, this is plain text.")).isFalse()
        assertThat(RichContent.hasRichContent("Price is 5 dollars.")).isFalse()
    }

    @Test
    fun `detects latex math and fenced mermaid or svg diagrams`() {
        assertThat(RichContent.hasRichContent("Energy is \$E = mc^2\$.")).isTrue()
        assertThat(RichContent.hasRichContent("Formula:\n\$\$\\frac{a}{b}\$\$")).isTrue()
        assertThat(RichContent.hasRichContent("```mermaid\nflowchart LR\nA[Pass 1] --> B[Pass 2]\n```")).isTrue()
        assertThat(RichContent.hasRichContent("```svg\n<svg><circle r=\"5\"/></svg>\n```")).isTrue()
    }

    @Test
    fun `parses mixed text, display math, and mermaid blocks in order`() {
        val msg = """
            Intro with ${'$'}x^2${'$'}.
            $$
            \frac{1}{2} + \sqrt{x}
            $$
            ```mermaid
            flowchart LR
            A[Pass 1] -->|hidden| B[Pass 2]
            ```
            Done.
        """.trimIndent()
        val blocks = RichContent.parseBlocks(msg)
        assertThat(blocks).hasSize(4)
        assertThat(blocks[0]).isInstanceOf(RichBlock.Text::class.java)
        assertThat(blocks[1]).isInstanceOf(RichBlock.DisplayMath::class.java)
        assertThat(blocks[2]).isInstanceOf(RichBlock.MermaidDiagram::class.java)
        assertThat(blocks[3]).isInstanceOf(RichBlock.Text::class.java)
    }

    @Test
    fun `renders fractions, roots, greek symbols, and scripts offline`() {
        val html = RichContent.latexToHtml("\\frac{\\alpha + 1}{\\sqrt{x_i^2}}")
        assertThat(html).contains("class=\"frac\"")
        assertThat(html).contains("&alpha;")
        assertThat(html).contains("&radic;")
        assertThat(html).contains("<sub>i</sub>")
        assertThat(html).contains("<sup>2</sup>")
    }

    @Test
    fun `renders mermaid flowchart and sequence diagram to inline svg`() {
        val flow = RichContent.mermaidToSvg("flowchart LR\nA[Input] -->|KV| B[Output]")
        assertThat(flow).contains("<svg")
        assertThat(flow).contains("Input")
        assertThat(flow).contains("Output")
        assertThat(flow).contains("KV")

        val seq = RichContent.mermaidToSvg("sequenceDiagram\nA->>B: forward pass")
        assertThat(seq).contains("<svg")
        assertThat(seq).contains("forward pass")
    }

    @Test
    fun `strips script tags from model-generated svg`() {
        val safe = RichContent.sanitizeSvg("<svg onload=\"evil()\"><script>alert(1)</script><rect/></svg>")
        assertThat(safe).doesNotContain("<script")
        assertThat(safe).doesNotContain("onload")
        assertThat(safe).contains("<rect/>")
    }

    @Test
    fun `extracts fenced html for 1-tap save and preview`() {
        val msg = "Here is your page:\n```html\n<!doctype html><h1>Hi</h1>\n```\nEnjoy!"
        assertThat(RichContent.extractFirstHtml(msg)).isEqualTo("<!doctype html><h1>Hi</h1>")
        assertThat(RichContent.extractFirstHtml("No html here.")).isNull()
    }
}
