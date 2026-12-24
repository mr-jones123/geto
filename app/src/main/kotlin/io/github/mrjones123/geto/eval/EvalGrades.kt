package io.github.mrjones123.geto.eval

/** Grading rules of the 12-task eval, pure functions so plain JVM tests can cover them. */

private val H1 = Regex("<h1\\b[^>]*>([\\s\\S]*?)</h1>", RegexOption.IGNORE_CASE)
private val TAGS = Regex("<[^>]*>")
private val CLASS_ATTR = Regex("class\\s*=\\s*[\"']([^\"']*)[\"']", RegexOption.IGNORE_CASE)
private val BODY_RULE = Regex("\\bbody\\b[^{}]*\\{([^}]*)\\}", RegexOption.IGNORE_CASE)
private val CSS_COMMENT = Regex("/\\*[\\s\\S]*?\\*/")
private val CONSOLE_LOG = Regex("console\\s*\\.\\s*log\\s*\\(\\s*([\"'`])([\\s\\S]*?)\\1", RegexOption.IGNORE_CASE)
private val HEX = Regex("#([0-9a-fA-F]{6}|[0-9a-fA-F]{3})")
private val RGB = Regex("rgba?\\(\\s*(\\d+)\\s*,\\s*(\\d+)\\s*,\\s*(\\d+)", RegexOption.IGNORE_CASE)

private val NAMED = mapOf(
    "black" to 0.0, "white" to 1.0, "gray" to 0.5, "grey" to 0.5,
    "darkgray" to 0.66, "darkgrey" to 0.66, "dimgray" to 0.41, "dimgrey" to 0.41,
    "silver" to 0.75, "lightgray" to 0.83, "lightgrey" to 0.83,
    "whitesmoke" to 0.96, "snow" to 0.99, "ivory" to 0.98,
    "navy" to 0.06, "midnightblue" to 0.09, "darkslategray" to 0.12, "darkslategrey" to 0.12,
    "blue" to 0.11, "red" to 0.21, "green" to 0.28, "purple" to 0.19,
    "maroon" to 0.13, "teal" to 0.25,
)

/** True when an `<h1>` of [html] has [text] in its text (tags inside are ignored, case-insensitive). */
fun htmlHasHeading(html: String, text: String): Boolean =
    H1.findAll(html).any { it.groupValues[1].replace(TAGS, "").contains(text, ignoreCase = true) }

/** True when any element of [html] carries [name] as one of its class tokens. */
fun htmlHasClass(html: String, name: String): Boolean =
    CLASS_ATTR.findAll(html).any { m ->
        m.groupValues[1].split(Regex("\\s+")).any { it.equals(name, ignoreCase = true) }
    }

/** True when the `body` rule of [css] sets a dark background and a light text colour. */
fun cssBodyDarkWithLightText(css: String): Boolean {
    val body = BODY_RULE.find(css.replace(CSS_COMMENT, " "))?.groupValues?.get(1) ?: return false
    var dark: Boolean? = null
    var light: Boolean? = null
    for (decl in body.split(';')) {
        val colon = decl.indexOf(':')
        if (colon < 0) continue
        val prop = decl.substring(0, colon).trim().lowercase()
        val lum = luminance(decl.substring(colon + 1)) ?: continue
        when (prop) {
            "background", "background-color" -> dark = lum < 0.4
            "color" -> light = lum > 0.6
        }
    }
    return dark == true && light == true
}

/** True when [js] calls `console.log` with a string literal that contains [word]. */
fun jsLogs(js: String, word: String): Boolean =
    CONSOLE_LOG.findAll(js).any { it.groupValues[2].contains(word, ignoreCase = true) }

private fun luminance(value: String): Double? {
    val v = value.trim().lowercase()
    RGB.find(v)?.let { m ->
        val r = m.groupValues[1].toInt()
        val g = m.groupValues[2].toInt()
        val b = m.groupValues[3].toInt()
        return (0.299 * r + 0.587 * g + 0.114 * b) / 255.0
    }
    HEX.find(v)?.let { m ->
        val h = m.groupValues[1]
        val full = if (h.length == 3) "${h[0]}${h[0]}${h[1]}${h[1]}${h[2]}${h[2]}" else h
        val r = full.substring(0, 2).toInt(16)
        val g = full.substring(2, 4).toInt(16)
        val b = full.substring(4, 6).toInt(16)
        return (0.299 * r + 0.587 * g + 0.114 * b) / 255.0
    }
    return NAMED[v.split(Regex("\\s+")).firstOrNull().orEmpty()]
}
