package io.github.mrjones123.geto.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

sealed interface MarkdownBlock {
    data class Heading(val level: Int, val text: String) : MarkdownBlock
    data class CodeBlock(val language: String, val code: String) : MarkdownBlock
    data class BulletItem(val text: String, val indent: Int = 0) : MarkdownBlock
    data class NumberedItem(val number: String, val text: String, val indent: Int = 0) : MarkdownBlock
    data class Blockquote(val text: String) : MarkdownBlock
    data class Table(val headers: List<String>, val rows: List<List<String>>) : MarkdownBlock
    data object HorizontalRule : MarkdownBlock
    data class Paragraph(val text: String) : MarkdownBlock
}

/** Pure-Kotlin block + inline Markdown parser (tested on JVM, zero network or native deps). */
object MarkdownParser {
    private val HEADING = Regex("^(#{1,6})\\s+(.+?)\\s*#*$")
    private val HR = Regex("^\\s*([-*_])(\\s*\\1){2,}\\s*$")
    private val BULLET = Regex("^(\\s*)[-*+]\\s+(.+)$")
    private val NUMBERED = Regex("^(\\s*)(\\d+)\\.\\s+(.+)$")
    private val TABLE_SEP = Regex("^\\|?(\\s*:?-{3,}:?\\s*\\|)+(\\s*:?-{3,}:?\\s*)?\\|?$")

    fun parseBlocks(markdown: String): List<MarkdownBlock> {
        val lines = markdown.replace("\r\n", "\n").lines()
        val blocks = mutableListOf<MarkdownBlock>()
        var i = 0
        val paragraph = mutableListOf<String>()

        fun flushParagraph() {
            if (paragraph.isNotEmpty()) {
                val joined = paragraph.joinToString("\n").trim()
                if (joined.isNotEmpty()) blocks += MarkdownBlock.Paragraph(joined)
                paragraph.clear()
            }
        }

        while (i < lines.size) {
            val line = lines[i]
            val trimmed = line.trim()

            if (trimmed.isEmpty()) {
                flushParagraph()
                i++
                continue
            }

            // Fenced code block (``` or ~~~)
            if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) {
                flushParagraph()
                val fence = if (trimmed.startsWith("```")) "```" else "~~~"
                val lang = trimmed.removePrefix(fence).trim().substringBefore(' ')
                val codeLines = mutableListOf<String>()
                i++
                while (i < lines.size && !lines[i].trim().startsWith(fence)) {
                    codeLines += lines[i]
                    i++
                }
                if (i < lines.size) i++ // consume closing fence
                blocks += MarkdownBlock.CodeBlock(lang, codeLines.joinToString("\n"))
                continue
            }

            // Horizontal rule
            if (HR.matches(trimmed)) {
                flushParagraph()
                blocks += MarkdownBlock.HorizontalRule
                i++
                continue
            }

            // Heading
            HEADING.matchEntire(trimmed)?.let { m ->
                flushParagraph()
                blocks += MarkdownBlock.Heading(m.groupValues[1].length.coerceIn(1, 4), m.groupValues[2].trim())
                i++
                continue
            }

            // Table (header row + separator row)
            if ('|' in trimmed && i + 1 < lines.size && TABLE_SEP.matches(lines[i + 1].trim())) {
                flushParagraph()
                val headers = splitTableRow(trimmed)
                i += 2
                val rows = mutableListOf<List<String>>()
                while (i < lines.size && '|' in lines[i] && lines[i].trim().isNotEmpty()) {
                    rows += splitTableRow(lines[i].trim())
                    i++
                }
                blocks += MarkdownBlock.Table(headers, rows)
                continue
            }

            // Blockquote
            if (trimmed.startsWith(">")) {
                flushParagraph()
                val quoteLines = mutableListOf<String>()
                while (i < lines.size && lines[i].trim().startsWith(">")) {
                    quoteLines += lines[i].trim().removePrefix(">").removePrefix(" ")
                    i++
                }
                blocks += MarkdownBlock.Blockquote(quoteLines.joinToString("\n").trim())
                continue
            }

            // Bullet list item
            BULLET.matchEntire(line)?.let { m ->
                flushParagraph()
                val indent = (m.groupValues[1].length / 2).coerceAtMost(3)
                blocks += MarkdownBlock.BulletItem(m.groupValues[2].trim(), indent)
                i++
                continue
            }

            // Numbered list item
            NUMBERED.matchEntire(line)?.let { m ->
                flushParagraph()
                val indent = (m.groupValues[1].length / 2).coerceAtMost(3)
                blocks += MarkdownBlock.NumberedItem(m.groupValues[2], m.groupValues[3].trim(), indent)
                i++
                continue
            }

            paragraph += line
            i++
        }
        flushParagraph()
        return blocks
    }

    private fun splitTableRow(row: String): List<String> =
        row.trim().removePrefix("|").removeSuffix("|").split('|').map { it.trim() }

    /** Builds a styled [AnnotatedString] for inline markdown (code, bold, italic, strike, links). */
    fun parseInline(
        text: String,
        codeBg: Color = Color(0xff232323),
        mutedColor: Color = Color(0xffababab),
    ): AnnotatedString = buildAnnotatedString {
        var i = 0
        while (i < text.length) {
            // Escaped character
            if (text[i] == '\\' && i + 1 < text.length && text[i + 1] in "*_`~[]()") {
                append(text[i + 1])
                i += 2
                continue
            }

            // Inline code: `code`
            if (text[i] == '`') {
                val close = text.indexOf('`', startIndex = i + 1)
                if (close > i + 1) {
                    val start = length
                    append(text.substring(i + 1, close))
                    addStyle(
                        SpanStyle(
                            fontFamily = FontFamily.Monospace,
                            background = codeBg,
                            fontSize = 13.sp,
                        ),
                        start,
                        length,
                    )
                    i = close + 1
                    continue
                }
            }

            // Link: [label](url)
            if (text[i] == '[') {
                val closeBracket = text.indexOf(']', startIndex = i + 1)
                if (closeBracket > i + 1 && closeBracket + 1 < text.length && text[closeBracket + 1] == '(') {
                    val closeParen = text.indexOf(')', startIndex = closeBracket + 2)
                    if (closeParen > closeBracket + 2) {
                        val label = text.substring(i + 1, closeBracket)
                        val start = length
                        append(label)
                        addStyle(SpanStyle(textDecoration = TextDecoration.Underline), start, length)
                        i = closeParen + 1
                        continue
                    }
                }
            }

            // Bold + italic: ***text***
            if (text.startsWith("***", i)) {
                val close = text.indexOf("***", startIndex = i + 3)
                if (close > i + 3) {
                    val start = length
                    append(parseInline(text.substring(i + 3, close), codeBg, mutedColor))
                    addStyle(SpanStyle(fontWeight = FontWeight.Bold, fontStyle = FontStyle.Italic), start, length)
                    i = close + 3
                    continue
                }
            }

            // Bold: **text** or __text__
            if (text.startsWith("**", i) || text.startsWith("__", i)) {
                val marker = text.substring(i, i + 2)
                val close = text.indexOf(marker, startIndex = i + 2)
                if (close > i + 2) {
                    val start = length
                    append(parseInline(text.substring(i + 2, close), codeBg, mutedColor))
                    addStyle(SpanStyle(fontWeight = FontWeight.Bold), start, length)
                    i = close + 2
                    continue
                }
            }

            // Strikethrough: ~~text~~
            if (text.startsWith("~~", i)) {
                val close = text.indexOf("~~", startIndex = i + 2)
                if (close > i + 2) {
                    val start = length
                    append(parseInline(text.substring(i + 2, close), codeBg, mutedColor))
                    addStyle(
                        SpanStyle(textDecoration = TextDecoration.LineThrough, color = mutedColor),
                        start,
                        length,
                    )
                    i = close + 2
                    continue
                }
            }

            // Italic: *text* (not followed by space) or _text_ (word boundary)
            if (text[i] == '*' && i + 1 < text.length && !text[i + 1].isWhitespace()) {
                val close = text.indexOf('*', startIndex = i + 1)
                if (close > i + 1 && !text[close - 1].isWhitespace()) {
                    val start = length
                    append(parseInline(text.substring(i + 1, close), codeBg, mutedColor))
                    addStyle(SpanStyle(fontStyle = FontStyle.Italic), start, length)
                    i = close + 1
                    continue
                }
            }
            if (text[i] == '_' &&
                (i == 0 || !text[i - 1].isLetterOrDigit()) &&
                i + 1 < text.length &&
                !text[i + 1].isWhitespace()
            ) {
                val close = text.indexOf('_', startIndex = i + 1)
                if (close > i + 1 &&
                    !text[close - 1].isWhitespace() &&
                    (close + 1 == text.length || !text[close + 1].isLetterOrDigit())
                ) {
                    val start = length
                    append(parseInline(text.substring(i + 1, close), codeBg, mutedColor))
                    addStyle(SpanStyle(fontStyle = FontStyle.Italic), start, length)
                    i = close + 1
                    continue
                }
            }

            append(text[i])
            i++
        }
    }
}

private val MdPanel = Color(0xff191919)
private val MdCodeBg = Color(0xff141414)
private val MdLine = Color(0xff383838)
private val MdMuted = Color(0xffababab)

@Composable
fun MarkdownView(text: String, modifier: Modifier = Modifier) {
    val blocks = remember(text) { MarkdownParser.parseBlocks(text) }
    val baseStyle = MaterialTheme.typography.bodyMedium
    val fg = MaterialTheme.colorScheme.onBackground

    SelectionContainer {
        Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for (block in blocks) {
                when (block) {
                    is MarkdownBlock.Heading -> {
                        val size = when (block.level) {
                            1 -> 20.sp
                            2 -> 17.sp
                            3 -> 15.sp
                            else -> 14.sp
                        }
                        Text(
                            text = MarkdownParser.parseInline(block.text),
                            style = baseStyle.copy(
                                fontSize = size,
                                lineHeight = (size.value * 1.35f).sp,
                                fontWeight = FontWeight.Bold,
                            ),
                            color = fg,
                            modifier = Modifier.padding(top = if (block.level <= 2) 4.dp else 2.dp),
                        )
                    }
                    is MarkdownBlock.Paragraph -> {
                        Text(
                            text = MarkdownParser.parseInline(block.text),
                            style = baseStyle,
                            color = fg,
                        )
                    }
                    is MarkdownBlock.BulletItem -> {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = (block.indent * 14).dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text("•", style = baseStyle, color = MdMuted)
                            Text(
                                text = MarkdownParser.parseInline(block.text),
                                style = baseStyle,
                                color = fg,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    is MarkdownBlock.NumberedItem -> {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = (block.indent * 14).dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text("${block.number}.", style = baseStyle, color = MdMuted)
                            Text(
                                text = MarkdownParser.parseInline(block.text),
                                style = baseStyle,
                                color = fg,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    is MarkdownBlock.Blockquote -> {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(IntrinsicSize.Min),
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(3.dp)
                                    .fillMaxHeight()
                                    .background(MdMuted, RoundedCornerShape(2.dp)),
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(
                                text = MarkdownParser.parseInline(block.text),
                                style = baseStyle,
                                color = MdMuted,
                                modifier = Modifier.padding(vertical = 2.dp),
                            )
                        }
                    }
                    is MarkdownBlock.CodeBlock -> CodeBlockCard(block.language, block.code)
                    is MarkdownBlock.Table -> MarkdownTable(block.headers, block.rows)
                    MarkdownBlock.HorizontalRule -> HorizontalDivider(
                        color = MdLine,
                        modifier = Modifier.padding(vertical = 4.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun CodeBlockCard(language: String, code: String) {
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1500)
            copied = false
        }
    }
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MdCodeBg,
        border = BorderStroke(1.dp, MdLine),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MdPanel)
                    .padding(horizontal = 12.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = language.ifBlank { "code" },
                    style = MaterialTheme.typography.labelSmall,
                    color = MdMuted,
                )
                TextButton(
                    onClick = {
                        clipboard.setText(AnnotatedString(code))
                        copied = true
                    },
                ) {
                    Text(
                        text = if (copied) "Copied" else "Copy",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (copied) Color.White else MdMuted,
                    )
                }
            }
            HorizontalDivider(color = MdLine)
            Text(
                text = code,
                style = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = FontFamily.Monospace,
                    lineHeight = 18.sp,
                ),
                color = Color.White,
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(12.dp),
            )
        }
    }
}

@Composable
private fun MarkdownTable(headers: List<String>, rows: List<List<String>>) {
    val colCount = maxOf(headers.size, rows.maxOfOrNull { it.size } ?: 0)
    if (colCount == 0) return
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MdCodeBg,
        border = BorderStroke(1.dp, MdLine),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.horizontalScroll(rememberScrollState())) {
            Row(modifier = Modifier.background(MdPanel)) {
                for (c in 0 until colCount) {
                    Text(
                        text = MarkdownParser.parseInline(headers.getOrElse(c) { "" }),
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                        color = Color.White,
                        modifier = Modifier
                            .widthIn(min = 96.dp, max = 220.dp)
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                    )
                }
            }
            HorizontalDivider(color = MdLine)
            rows.forEachIndexed { idx, row ->
                Row {
                    for (c in 0 until colCount) {
                        Text(
                            text = MarkdownParser.parseInline(row.getOrElse(c) { "" }),
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.White,
                            modifier = Modifier
                                .widthIn(min = 96.dp, max = 220.dp)
                                .padding(horizontal = 10.dp, vertical = 7.dp),
                        )
                    }
                }
                if (idx < rows.lastIndex) HorizontalDivider(color = MdLine.copy(alpha = 0.5f))
            }
        }
    }
}
