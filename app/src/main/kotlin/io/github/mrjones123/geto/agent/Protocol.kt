package io.github.mrjones123.geto.agent

/** What a reply turned out to contain. */
sealed interface Parsed {
    /** The reply asked for a tool, and its arguments passed the spec. */
    data class Call(val call: ToolCall) : Parsed

    /** The reply had a tool block, but it could not be read or did not fit the tool. */
    data class Broken(val reason: String) : Parsed

    /** No tool block: the reply is prose for the user. */
    data object None : Parsed
}

/**
 * The tool-call envelope: one `<tool name="...">` block with `<param name="...">` children.
 *
 * Tags rather than JSON because the argument that matters most, write_file's content, is a
 * whole page: quotes and newlines in it need no escaping here, which is where a 3B model
 * reliably breaks in a JSON string. Lenient about quotes and spacing around attributes;
 * strict about a missing name, a missing required argument and an integer that is not one.
 */
object Protocol {
    private val OPEN_TOOL = Regex("<tool\\b([^>]*)>")
    private val OPEN_PARAM = Regex("<param\\b([^>]*)>")
    private val ATTR = Regex("([A-Za-z_][A-Za-z0-9_-]*)\\s*=\\s*(\"([^\"]*)\"|'([^']*)'|([^\\s>]+))")
    private val INTEGER = Regex("[+-]?\\d+")
    private const val CLOSE_TOOL = "</tool>"
    private const val CLOSE_PARAM = "</param>"

    fun parse(reply: String, specs: List<ToolSpec>): Parsed {
        val open = OPEN_TOOL.find(reply) ?: return Parsed.None
        val innerStart = open.range.last + 1
        val close = reply.indexOf(CLOSE_TOOL, innerStart)
        val body = if (close >= 0) reply.substring(innerStart, close) else reply.substring(innerStart)
        val name = attributes(open.groupValues[1])["name"]
            ?: return Parsed.Broken("The <tool> tag has no name attribute.")
        val spec = specs.firstOrNull { it.name == name }

        val args = linkedMapOf<String, String>()
        var position = 0
        while (true) {
            val param = OPEN_PARAM.find(body, position) ?: break
            val key = attributes(param.groupValues[1])["name"]
                ?: return Parsed.Broken("A <param> tag has no name attribute.")
            val valueStart = param.range.last + 1
            val end = body.indexOf(CLOSE_PARAM, valueStart)
            val declared = spec?.args?.firstOrNull { it.name == key }
            if (end < 0) {
                // an unclosed parameter runs to the end of the block; only a TEXT value can
                args[key] = clean(body.substring(valueStart))
                position = body.length
                if (declared != null && declared.type != ArgType.TEXT) {
                    return Parsed.Broken("The value of \"$key\" is missing its </param>.")
                }
                break
            }
            args[key] = clean(body.substring(valueStart, end))
            position = end + CLOSE_PARAM.length
        }

        if (spec == null) return Parsed.Call(ToolCall(name, args))
        for (arg in spec.args) {
            val value = args[arg.name]
            if (value == null) {
                if (arg.required) {
                    return Parsed.Broken("The tool $name needs the argument \"${arg.name}\".")
                }
                continue
            }
            val trimmed = value.trim()
            when (arg.type) {
                ArgType.INTEGER -> if (!INTEGER.matches(trimmed)) {
                    return Parsed.Broken("\"${arg.name}\" must be an integer, got \"$trimmed\".")
                }
                ArgType.LINE -> if (value.contains('\n')) {
                    return Parsed.Broken("\"${arg.name}\" must be on one line.")
                }
                ArgType.TEXT -> Unit
            }
            args[arg.name] = trimmed.takeIf { arg.type != ArgType.TEXT } ?: value
        }
        return Parsed.Call(ToolCall(name, args))
    }

    /** One newline after the opening tag and the one before the closing tag are formatting. */
    private fun clean(raw: String): String {
        var value = raw
        if (value.startsWith("\r\n")) value = value.substring(2)
        else if (value.startsWith("\n")) value = value.substring(1)
        if (value.endsWith("\r\n")) value = value.substring(0, value.length - 2)
        else if (value.endsWith("\n")) value = value.substring(0, value.length - 1)
        return value
    }

    private fun attributes(text: String): Map<String, String> {
        val out = linkedMapOf<String, String>()
        for (match in ATTR.findAll(text)) {
            val key = match.groupValues[1]
            val value = match.groupValues[3].ifEmpty {
                match.groupValues[4].ifEmpty { match.groupValues[5] }
            }
            out[key] = value
        }
        return out
    }
}
