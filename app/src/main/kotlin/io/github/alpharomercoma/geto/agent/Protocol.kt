package io.github.alpharomercoma.geto.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/** One thing the model asked a tool to do. */
data class ToolCall(val name: String, val args: JsonObject)

/** What a reply turned out to contain. */
sealed interface Parsed {
    /** The reply asked for a tool, and the call is well formed enough to run. */
    data class Call(val call: ToolCall) : Parsed

    /** The reply had a tool block, but nothing in it could be read as a call. */
    data class Broken(val reason: String) : Parsed

    /** No tool block: the reply is prose for the user. */
    data object None : Parsed
}

/**
 * The tool-call protocol.
 *
 * Ours rather than the chat template's, because a 3B model's template may have no tool
 * dialect at all, and the ones that do disagree with each other. A fenced block with one JSON
 * object works on any model that can be told the format, and is cheap to repair when a small
 * model leaves a newline inside a string or a trailing comma before the brace.
 */
object Protocol {
    private const val FENCE = "```tool"

    private val json = Json { isLenient = true; ignoreUnknownKeys = true }

    fun parse(reply: String): Parsed {
        val start = reply.indexOf(FENCE)
        if (start < 0) return Parsed.None
        val body = reply.substring(start + FENCE.length)
            .removePrefix("\r").removePrefix("\n")
        val end = body.indexOf("```")
        val raw = (if (end >= 0) body.substring(0, end) else body).trim()
        if (raw.isEmpty()) return Parsed.Broken("The tool block was empty.")
        val fixed = repair(raw)
        val element = runCatching { json.parseToJsonElement(fixed) }.getOrNull()
        val obj = element as? JsonObject
            ?: return Parsed.Broken("The tool block was not a JSON object: $raw")
        val name = obj.str("name") ?: obj.str("tool")
            ?: return Parsed.Broken("The tool block has no \"name\" field.")
        val argsElement = obj["args"] ?: obj["arguments"] ?: obj["parameters"]
        val args: JsonObject = when (argsElement) {
            null -> JsonObject(obj.filterKeys { it != "name" && it != "tool" })
            is JsonObject -> argsElement
            is JsonPrimitive -> {
                val inner = argsElement.contentOrNull.orEmpty()
                if (inner.isBlank()) JsonObject(emptyMap())
                else runCatching { json.parseToJsonElement(repair(inner)) as? JsonObject }.getOrNull()
                    ?: return Parsed.Broken("The \"args\" field of $name was not a JSON object.")
            }
            else -> return Parsed.Broken("The \"args\" field of $name was not a JSON object.")
        }
        return Parsed.Call(ToolCall(name, args))
    }

    /**
     * Fixes the two things small models leave in JSON most often: a literal newline or tab
     * inside a string, and a comma before a closing brace or bracket.
     */
    internal fun repair(text: String): String {
        val out = StringBuilder(text.length + 16)
        var inString = false
        var escaped = false
        for (ch in text) {
            if (inString) {
                when {
                    escaped -> { out.append(ch); escaped = false }
                    ch == '\\' -> { out.append(ch); escaped = true }
                    ch == '"' -> { out.append(ch); inString = false }
                    ch == '\n' -> out.append("\\n")
                    ch == '\r' -> {}
                    ch == '\t' -> out.append("\\t")
                    ch < ' ' -> out.append("\\u%04x".format(ch.code))
                    else -> out.append(ch)
                }
            } else {
                when (ch) {
                    '"' -> { inString = true; out.append(ch) }
                    else -> out.append(ch)
                }
            }
        }
        return out.toString().replace(Regex(",(\\s*[}\\]])"), "$1")
    }
}

fun JsonObject.str(key: String): String? =
    (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() }

fun JsonObject.int(key: String): Int? =
    (this[key] as? JsonPrimitive)?.intOrNull
