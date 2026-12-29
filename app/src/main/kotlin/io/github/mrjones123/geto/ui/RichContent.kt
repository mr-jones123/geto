package io.github.mrjones123.geto.ui

/** Parsed segments of an assistant message that may contain LaTeX math or SVG/Mermaid diagrams. */
sealed interface RichBlock {
    data class Text(val text: String) : RichBlock
    data class DisplayMath(val latex: String) : RichBlock
    data class SvgDiagram(val svg: String) : RichBlock
    data class MermaidDiagram(val source: String) : RichBlock
}

object RichContent {
    private val FENCED_DIAGRAM = Regex("```(mermaid|svg)\\s*\\r?\\n([\\s\\S]*?)```", RegexOption.IGNORE_CASE)
    private val FENCED_HTML = Regex("```html?\\s*\\r?\\n([\\s\\S]*?)```", RegexOption.IGNORE_CASE)
    private val DISPLAY_MATH = Regex("\\$\\$([\\s\\S]+?)\\$\\$|\\\\\\[([\\s\\S]+?)\\\\\\]")
    private val INLINE_MATH = Regex("(?<!\\\\)\\$([^$\\r\\n]+?)\\$|\\\\\\((.+?)\\\\\\)")

    /** Extracts a fenced HTML block (or standalone HTML document) for 1-tap Save & Preview. */
    fun extractFirstHtml(text: String): String? {
        FENCED_HTML.find(text)?.let { m ->
            val body = m.groupValues[1].trim()
            if (body.isNotEmpty()) return body
        }
        val lower = text.lowercase()
        val start = lower.indexOf("<!doctype html").takeIf { it >= 0 } ?: lower.indexOf("<html")
        if (start >= 0) {
            val end = lower.indexOf("</html>", start)
            return if (end >= 0) text.substring(start, end + 7).trim() else text.substring(start).trim()
        }
        return null
    }

    /** Fast check so plain messages keep using native Compose Text without a WebView. */
    fun hasRichContent(text: String): Boolean =
        FENCED_DIAGRAM.containsMatchIn(text) ||
            DISPLAY_MATH.containsMatchIn(text) ||
            INLINE_MATH.containsMatchIn(text)

    /** Splits a message into ordered prose, display-math, SVG and Mermaid blocks. */
    fun parseBlocks(text: String): List<RichBlock> {
        val blocks = mutableListOf<RichBlock>()
        var cursor = 0
        for (m in FENCED_DIAGRAM.findAll(text)) {
            if (m.range.first > cursor) {
                parseMathBlocks(text.substring(cursor, m.range.first), blocks)
            }
            val lang = m.groupValues[1].lowercase()
            val body = m.groupValues[2].trim()
            if (body.isNotEmpty()) {
                blocks += if (lang == "svg") RichBlock.SvgDiagram(body) else RichBlock.MermaidDiagram(body)
            }
            cursor = m.range.last + 1
        }
        if (cursor < text.length) {
            parseMathBlocks(text.substring(cursor), blocks)
        }
        return blocks
    }

    private fun parseMathBlocks(segment: String, out: MutableList<RichBlock>) {
        var cursor = 0
        for (m in DISPLAY_MATH.findAll(segment)) {
            if (m.range.first > cursor) {
                val prose = segment.substring(cursor, m.range.first).trim()
                if (prose.isNotEmpty()) out += RichBlock.Text(prose)
            }
            val latex = (m.groupValues[1].ifEmpty { m.groupValues[2] }).trim()
            if (latex.isNotEmpty()) out += RichBlock.DisplayMath(latex)
            cursor = m.range.last + 1
        }
        if (cursor < segment.length) {
            val tail = segment.substring(cursor).trim()
            if (tail.isNotEmpty()) out += RichBlock.Text(tail)
        }
    }

    /** Renders a full assistant message into a self-contained offline HTML document (zero network). */
    fun renderHtml(text: String): String {
        val body = buildString {
            for (block in parseBlocks(text)) {
                when (block) {
                    is RichBlock.Text -> {
                        append("<div class=\"prose\">")
                        append(renderProseWithInlineMath(block.text))
                        append("</div>\n")
                    }
                    is RichBlock.DisplayMath -> {
                        append("<div class=\"math-block\">")
                        append(latexToHtml(block.latex))
                        append("</div>\n")
                    }
                    is RichBlock.SvgDiagram -> {
                        append("<div class=\"diagram\">")
                        append(sanitizeSvg(block.svg))
                        append("</div>\n")
                    }
                    is RichBlock.MermaidDiagram -> {
                        append("<div class=\"diagram\">")
                        append(mermaidToSvg(block.source))
                        append("</div>\n")
                    }
                }
            }
        }
        return """
            <!doctype html>
            <html>
            <head>
            <meta charset="utf-8" />
            <meta name="viewport" content="width=device-width, initial-scale=1.0" />
            <style>
              * { box-sizing: border-box; }
              body {
                margin: 0; padding: 2px 0;
                background: #090909; color: #FFFFFF;
                font-family: ui-monospace, "SF Mono", Menlo, monospace;
                font-size: 14px; line-height: 1.5;
              }
              .prose { margin: 4px 0; word-wrap: break-word; }
              .prose p { margin: 4px 0; white-space: pre-wrap; }
              .prose h1, .prose h2, .prose h3, .prose h4 { margin: 8px 0 4px; font-weight: 700; line-height: 1.3; }
              .prose h1 { font-size: 19px; } .prose h2 { font-size: 17px; } .prose h3 { font-size: 15px; }
              .prose code { background: #232323; padding: 1px 4px; border-radius: 4px; font-size: 13px; }
              .prose pre { background: #141414; border: 1px solid #383838; border-radius: 8px; padding: 10px; overflow-x: auto; margin: 6px 0; }
              .prose pre code { background: none; padding: 0; }
              .prose ul, .prose ol { margin: 4px 0; padding-left: 20px; }
              .prose blockquote { margin: 6px 0; padding-left: 10px; border-left: 3px solid #ABABAB; color: #ABABAB; }
              .prose hr { border: 0; border-top: 1px solid #383838; margin: 8px 0; }
              .prose table { border-collapse: collapse; margin: 6px 0; width: 100%; font-size: 13px; }
              .prose th, .prose td { border: 1px solid #383838; padding: 5px 8px; text-align: left; }
              .prose th { background: #191919; }
              .math-inline {
                font-family: Georgia, "Times New Roman", serif;
                font-style: italic;
                padding: 0 2px;
              }
              .math-block {
                margin: 8px 0; padding: 10px 12px;
                background: #191919; border-radius: 10px;
                border-left: 3px solid #FFFFFF;
                font-family: Georgia, "Times New Roman", serif;
                font-size: 15px; overflow-x: auto; text-align: center;
              }
              .frac { display: inline-flex; flex-direction: column; align-items: center; vertical-align: middle; margin: 0 3px; }
              .frac .num { border-bottom: 1px solid #FFFFFF; padding: 0 3px 1px; line-height: 1.15; }
              .frac .den { padding: 1px 3px 0; line-height: 1.15; }
              .sqrt { display: inline-flex; align-items: baseline; }
              .sqrt-body { border-top: 1px solid #FFFFFF; padding: 0 2px; }
              .math-op { font-style: normal; padding: 0 2px; }
              .math-rm { font-style: normal; }
              .math-bf { font-style: normal; font-weight: 700; }
              .diagram {
                margin: 8px 0; padding: 10px;
                background: #191919; border: 1px solid #383838; border-radius: 12px;
                overflow-x: auto; text-align: center;
              }
              .diagram svg { max-width: 100%; height: auto; display: inline-block; }
              pre.mermaid-fallback {
                margin: 0; text-align: left; font-size: 12px; color: #ABABAB;
                font-family: ui-monospace, monospace; white-space: pre-wrap;
              }
            </style>
            </head>
            <body>
            $body
            </body>
            </html>
        """.trimIndent()
    }

    internal fun renderProseWithInlineMath(text: String): String {
        val blocks = MarkdownParser.parseBlocks(text)
        return buildString {
            for (b in blocks) {
                when (b) {
                    is MarkdownBlock.Heading -> append("<h${b.level}>").append(inlineMdAndMath(b.text)).append("</h${b.level}>")
                    is MarkdownBlock.CodeBlock -> append("<pre><code>").append(escapeHtml(b.code)).append("</code></pre>")
                    is MarkdownBlock.BulletItem -> append("<ul><li>").append(inlineMdAndMath(b.text)).append("</li></ul>")
                    is MarkdownBlock.NumberedItem -> append("<ol start=\"${b.number}\"><li>").append(inlineMdAndMath(b.text)).append("</li></ol>")
                    is MarkdownBlock.Blockquote -> append("<blockquote>").append(inlineMdAndMath(b.text)).append("</blockquote>")
                    is MarkdownBlock.HorizontalRule -> append("<hr/>")
                    is MarkdownBlock.Table -> append(renderHtmlTable(b))
                    is MarkdownBlock.Paragraph -> append("<p>").append(inlineMdAndMath(b.text)).append("</p>")
                }
            }
        }
    }

    private fun renderHtmlTable(table: MarkdownBlock.Table): String = buildString {
        append("<table><thead><tr>")
        for (h in table.headers) append("<th>").append(inlineMdAndMath(h)).append("</th>")
        append("</tr></thead><tbody>")
        for (row in table.rows) {
            append("<tr>")
            for (cell in row) append("<td>").append(inlineMdAndMath(cell)).append("</td>")
            append("</tr>")
        }
        append("</tbody></table>")
    }

    private fun inlineMdAndMath(text: String): String {
        val out = StringBuilder()
        var cursor = 0
        for (m in INLINE_MATH.findAll(text)) {
            if (m.range.first > cursor) {
                out.append(inlineMarkdownToHtml(text.substring(cursor, m.range.first)))
            }
            val latex = (m.groupValues[1].ifEmpty { m.groupValues[2] }).trim()
            out.append("<span class=\"math-inline\">").append(latexToHtml(latex)).append("</span>")
            cursor = m.range.last + 1
        }
        if (cursor < text.length) {
            out.append(inlineMarkdownToHtml(text.substring(cursor)))
        }
        return out.toString()
    }

    private fun inlineMarkdownToHtml(text: String): String {
        var s = escapeHtml(text)
        s = s.replace(Regex("`([^`]+)`")) { "<code>${it.groupValues[1]}</code>" }
        s = s.replace(Regex("\\*\\*\\*(.+?)\\*\\*\\*")) { "<strong><em>${it.groupValues[1]}</em></strong>" }
        s = s.replace(Regex("\\*\\*(.+?)\\*\\*")) { "<strong>${it.groupValues[1]}</strong>" }
        s = s.replace(Regex("~~(.+?)~~")) { "<del>${it.groupValues[1]}</del>" }
        s = s.replace(Regex("(?<!\\*)\\*([^\\s*][^*]*?)\\*(?!\\*)")) { "<em>${it.groupValues[1]}</em>" }
        return s
    }

    /** Offline LaTeX-to-HTML converter covering common academic math notation. */
    internal fun latexToHtml(latex: String): String = convertMathText(latex.trim())

    private fun convertMathText(raw: String): String {
        val sb = StringBuilder()
        var i = 0
        while (i < raw.length) {
            val ch = raw[i]
            when {
                ch == '\\' -> {
                    val start = i + 1
                    var end = start
                    while (end < raw.length && raw[end].isLetter()) end++
                    val cmd = if (end > start) raw.substring(start, end) else {
                        if (start < raw.length) { end = start + 1; raw.substring(start, end) } else ""
                    }
                    if (cmd == "frac") {
                        var j = skipWs(raw, end)
                        if (j < raw.length && raw[j] == '{') {
                            val (num, n1) = readBalancedGroup(raw, j)
                            val k = skipWs(raw, n1)
                            if (k < raw.length && raw[k] == '{') {
                                val (den, n2) = readBalancedGroup(raw, k)
                                sb.append("<span class=\"frac\"><span class=\"num\">")
                                    .append(convertMathText(num))
                                    .append("</span><span class=\"den\">")
                                    .append(convertMathText(den))
                                    .append("</span></span>")
                                i = n2
                                continue
                            }
                        }
                    } else if (cmd == "sqrt" || cmd == "text" || cmd == "mathrm" || cmd == "mathbf" || cmd == "mathbb") {
                        val j = skipWs(raw, end)
                        if (j < raw.length && raw[j] == '{') {
                            val (arg, next) = readBalancedGroup(raw, j)
                            when (cmd) {
                                "sqrt" -> sb.append("<span class=\"sqrt\"><span class=\"math-op\">&radic;</span><span class=\"sqrt-body\">")
                                    .append(convertMathText(arg)).append("</span></span>")
                                "text", "mathrm" -> sb.append("<span class=\"math-rm\">").append(escapeHtml(arg)).append("</span>")
                                "mathbf", "mathbb" -> sb.append("<span class=\"math-bf\">").append(escapeHtml(arg)).append("</span>")
                            }
                            i = next
                            continue
                        }
                    }
                    val sym = LATEX_SYMBOLS[cmd]
                    if (sym != null) {
                        sb.append("<span class=\"math-op\">").append(sym).append("</span>")
                    } else if (cmd == "left" || cmd == "right") {
                        // sizing hints: emit following delimiter as-is
                    } else if (cmd == "," || cmd == ";" || cmd == " ") {
                        sb.append("&thinsp;")
                    } else if (cmd == "quad") {
                        sb.append("&emsp;")
                    } else if (cmd == "\\") {
                        sb.append("<br/>")
                    } else if (cmd.isNotEmpty()) {
                        sb.append("<span class=\"math-rm\">").append(escapeHtml(cmd)).append("</span>")
                    }
                    i = end
                }
                ch == '^' || ch == '_' -> {
                    val tag = if (ch == '^') "sup" else "sub"
                    i++
                    if (i < raw.length && raw[i] == '{') {
                        val (inner, next) = readBalancedGroup(raw, i)
                        sb.append("<$tag>").append(convertMathText(inner)).append("</$tag>")
                        i = next
                    } else if (i < raw.length) {
                        sb.append("<$tag>").append(escapeHtml(raw[i].toString())).append("</$tag>")
                        i++
                    }
                }
                ch == '{' || ch == '}' -> i++
                else -> {
                    sb.append(escapeHtml(ch.toString()))
                    i++
                }
            }
        }
        return sb.toString()
    }

    private fun skipWs(s: String, from: Int): Int {
        var j = from
        while (j < s.length && s[j].isWhitespace()) j++
        return j
    }

    private fun readBalancedGroup(s: String, openIdx: Int): Pair<String, Int> {
        var depth = 0
        var i = openIdx
        while (i < s.length) {
            if (s[i] == '{') depth++
            else if (s[i] == '}') {
                depth--
                if (depth == 0) return s.substring(openIdx + 1, i) to (i + 1)
            }
            i++
        }
        return s.substring(openIdx + 1) to s.length
    }

    /** Strips script tags and event handlers from model-generated SVGs. */
    internal fun sanitizeSvg(svg: String): String =
        svg.replace(Regex("<script[\\s\\S]*?</script>", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\son[a-z]+\\s*=\\s*(\"[^\"]*\"|'[^']*')", RegexOption.IGNORE_CASE), "")

    /**
     * Offline Mermaid-to-SVG renderer for flowcharts/graphs (TD/TB/LR) and sequence diagrams.
     * Falls back cleanly to a code block for other Mermaid diagram types.
     */
    internal fun mermaidToSvg(source: String): String {
        val lines = source.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("%%") }
        if (lines.isEmpty()) return "<pre class=\"mermaid-fallback\"></pre>"
        val header = lines.first().lowercase()
        return when {
            header.startsWith("flowchart") || header.startsWith("graph") -> renderFlowchartSvg(lines)
            header.startsWith("sequencediagram") -> renderSequenceSvg(lines.drop(1))
            else -> "<pre class=\"mermaid-fallback\">${escapeHtml(source)}</pre>"
        }
    }

    private data class Edge(val from: String, val to: String, val label: String)

    private fun renderFlowchartSvg(lines: List<String>): String {
        val header = lines.first().uppercase()
        val horizontal = header.contains("LR") || header.contains("RL")
        val labels = LinkedHashMap<String, String>()
        val edges = mutableListOf<Edge>()
        val edgeRegex = Regex("^([A-Za-z0-9_]+)(?:\\[([^\\]]+)\\]|\\(([^)]+)\\)|\\{([^}]+)\\})?\\s*[-=.]+>(?:\\|([^|]+)\\|)?\\s*([A-Za-z0-9_]+)(?:\\[([^\\]]+)\\]|\\(([^)]+)\\)|\\{([^}]+)\\})?")
        for (line in lines.drop(1)) {
            val m = edgeRegex.find(line) ?: continue
            val aId = m.groupValues[1]
            val aLabel = listOf(m.groupValues[2], m.groupValues[3], m.groupValues[4]).firstOrNull { it.isNotEmpty() }?.trim('"')
            val edgeLabel = m.groupValues[5].trim()
            val bId = m.groupValues[6]
            val bLabel = listOf(m.groupValues[7], m.groupValues[8], m.groupValues[9]).firstOrNull { it.isNotEmpty() }?.trim('"')
            if (aLabel != null || aId !in labels) labels[aId] = aLabel ?: aId
            if (bLabel != null || bId !in labels) labels[bId] = bLabel ?: bId
            edges += Edge(aId, bId, edgeLabel)
        }
        if (labels.isEmpty()) return "<pre class=\"mermaid-fallback\">${escapeHtml(lines.joinToString("\n"))}</pre>"

        val nodeIds = labels.keys.toList()
        val boxW = 148
        val boxH = 42
        val gap = 46
        val pad = 20
        val coords = LinkedHashMap<String, Pair<Int, Int>>()
        nodeIds.forEachIndexed { idx, id ->
            val x = if (horizontal) pad + idx * (boxW + gap) else pad
            val y = if (horizontal) pad else pad + idx * (boxH + gap)
            coords[id] = x to y
        }
        val width = if (horizontal) pad * 2 + nodeIds.size * boxW + (nodeIds.size - 1) * gap else boxW + pad * 2 + 80
        val height = if (horizontal) boxH + pad * 2 + 30 else pad * 2 + nodeIds.size * boxH + (nodeIds.size - 1) * gap

        return buildString {
            append("<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 $width $height\" width=\"$width\" height=\"$height\">")
            append("<defs><marker id=\"arrow\" viewBox=\"0 0 10 10\" refX=\"9\" refY=\"5\" markerWidth=\"6\" markerHeight=\"6\" orient=\"auto-start-reverse\"><path d=\"M 0 0 L 10 5 L 0 10 z\" fill=\"#FFFFFF\"/></marker></defs>")
            for (e in edges) {
                val (x1, y1) = coords[e.from] ?: continue
                val (x2, y2) = coords[e.to] ?: continue
                val sx = if (horizontal) x1 + boxW else x1 + boxW / 2
                val sy = if (horizontal) y1 + boxH / 2 else y1 + boxH
                val ex = if (horizontal) x2 else x2 + boxW / 2
                val ey = if (horizontal) y2 + boxH / 2 else y2
                append("<line x1=\"$sx\" y1=\"$sy\" x2=\"$ex\" y2=\"$ey\" stroke=\"#ABABAB\" stroke-width=\"1.8\" marker-end=\"url(#arrow)\"/>")
                if (e.label.isNotEmpty()) {
                    val mx = (sx + ex) / 2
                    val my = (sy + ey) / 2 - 4
                    append("<text x=\"$mx\" y=\"$my\" text-anchor=\"middle\" font-size=\"11\" fill=\"#ABABAB\">${escapeHtml(e.label)}</text>")
                }
            }
            for ((id, label) in labels) {
                val (x, y) = coords[id] ?: continue
                append("<rect x=\"$x\" y=\"$y\" width=\"$boxW\" height=\"$boxH\" rx=\"8\" fill=\"#090909\" stroke=\"#FFFFFF\" stroke-width=\"1.4\"/>")
                append("<text x=\"${x + boxW / 2}\" y=\"${y + boxH / 2 + 4}\" text-anchor=\"middle\" font-size=\"12\" fill=\"#FFFFFF\">${escapeHtml(label.take(22))}</text>")
            }
            append("</svg>")
        }
    }

    private fun renderSequenceSvg(lines: List<String>): String {
        val participants = LinkedHashSet<String>()
        val messages = mutableListOf<Triple<String, String, String>>()
        val msgRegex = Regex("^([A-Za-z0-9_]+)\\s*-+>>?\\s*([A-Za-z0-9_]+)\\s*:\\s*(.+)$")
        for (line in lines) {
            if (line.startsWith("participant ", ignoreCase = true)) {
                val name = line.substringAfter(" ").substringBefore(" as ").trim()
                if (name.isNotEmpty()) participants += name
            } else {
                val m = msgRegex.find(line) ?: continue
                val from = m.groupValues[1]
                val to = m.groupValues[2]
                val msg = m.groupValues[3].trim()
                participants += from
                participants += to
                messages += Triple(from, to, msg)
            }
        }
        if (participants.isEmpty()) return "<pre class=\"mermaid-fallback\">${escapeHtml(lines.joinToString("\n"))}</pre>"

        val list = participants.toList()
        val colW = 130
        val pad = 24
        val topH = 34
        val rowH = 38
        val width = pad * 2 + list.size * colW
        val height = pad * 2 + topH + (messages.size + 1) * rowH
        val cx = list.withIndex().associate { (i, name) -> name to (pad + i * colW + colW / 2) }

        return buildString {
            append("<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 $width $height\" width=\"$width\" height=\"$height\">")
            append("<defs><marker id=\"sarrow\" viewBox=\"0 0 10 10\" refX=\"9\" refY=\"5\" markerWidth=\"6\" markerHeight=\"6\" orient=\"auto\"><path d=\"M 0 0 L 10 5 L 0 10 z\" fill=\"#FFFFFF\"/></marker></defs>")
            for (name in list) {
                val x = cx[name] ?: continue
                append("<line x1=\"$x\" y1=\"${pad + topH}\" x2=\"$x\" y2=\"${height - pad}\" stroke=\"#383838\" stroke-dasharray=\"4,4\"/>")
                append("<rect x=\"${x - 48}\" y=\"$pad\" width=\"96\" height=\"$topH\" rx=\"6\" fill=\"#090909\" stroke=\"#FFFFFF\"/>")
                append("<text x=\"$x\" y=\"${pad + 21}\" text-anchor=\"middle\" font-size=\"12\" fill=\"#FFFFFF\">${escapeHtml(name)}</text>")
            }
            messages.forEachIndexed { idx, (from, to, msg) ->
                val x1 = cx[from] ?: return@forEachIndexed
                val x2 = cx[to] ?: return@forEachIndexed
                val y = pad + topH + (idx + 1) * rowH
                append("<line x1=\"$x1\" y1=\"$y\" x2=\"$x2\" y2=\"$y\" stroke=\"#ABABAB\" stroke-width=\"1.8\" marker-end=\"url(#sarrow)\"/>")
                append("<text x=\"${(x1 + x2) / 2}\" y=\"${y - 6}\" text-anchor=\"middle\" font-size=\"11\" fill=\"#FFFFFF\">${escapeHtml(msg.take(28))}</text>")
            }
            append("</svg>")
        }
    }

    internal fun escapeHtml(text: String): String =
        text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private val LATEX_SYMBOLS = mapOf(
        "alpha" to "&alpha;", "beta" to "&beta;", "gamma" to "&gamma;", "delta" to "&delta;",
        "epsilon" to "&epsilon;", "varepsilon" to "&epsilon;", "zeta" to "&zeta;", "eta" to "&eta;",
        "theta" to "&theta;", "lambda" to "&lambda;", "mu" to "&mu;", "nu" to "&nu;",
        "xi" to "&xi;", "pi" to "&pi;", "rho" to "&rho;", "sigma" to "&sigma;",
        "tau" to "&tau;", "phi" to "&phi;", "varphi" to "&phi;", "chi" to "&chi;",
        "psi" to "&psi;", "omega" to "&omega;",
        "Gamma" to "&Gamma;", "Delta" to "&Delta;", "Theta" to "&Theta;", "Lambda" to "&Lambda;",
        "Pi" to "&Pi;", "Sigma" to "&Sigma;", "Phi" to "&Phi;", "Psi" to "&Psi;", "Omega" to "&Omega;",
        "sum" to "&sum;", "prod" to "&prod;", "int" to "&int;", "infty" to "&infin;",
        "partial" to "&part;", "nabla" to "&nabla;", "pm" to "&plusmn;", "mp" to "&#8723;",
        "times" to "&times;", "cdot" to "&middot;", "div" to "&divide;",
        "le" to "&le;", "leq" to "&le;", "ge" to "&ge;", "geq" to "&ge;",
        "ne" to "&ne;", "neq" to "&ne;", "approx" to "&asymp;", "equiv" to "&equiv;",
        "to" to "&rarr;", "rightarrow" to "&rarr;", "leftarrow" to "&larr;",
        "Rightarrow" to "&rArr;", "Leftarrow" to "&lArr;", "iff" to "&hArr;",
        "in" to "&isin;", "notin" to "&notin;", "subset" to "&sub;", "subseteq" to "&sube;",
        "cup" to "&cup;", "cap" to "&cap;", "forall" to "&forall;", "exists" to "&exist;",
        "dots" to "&hellip;", "cdots" to "&ctdot;", "ldots" to "&hellip;",
    )
}
