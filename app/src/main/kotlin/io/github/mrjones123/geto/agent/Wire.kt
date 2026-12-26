package io.github.mrjones123.geto.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull

/**
 * The OpenAI-shaped JSON that common_chat_msgs_parse_oaicompat and
 * common_chat_tools_parse_oaicompat read in llama.cpp: messages with a tool role and
 * tool_calls, tools as function schemas.
 */
object Wire {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun toolsJson(specs: List<ToolSpec>): String =
        buildJsonArray { for (spec in specs) add(specJson(spec)) }.toString()

    fun specJson(spec: ToolSpec): JsonObject = buildJsonObject {
        put("type", JsonPrimitive("function"))
        put("function", buildJsonObject {
            put("name", JsonPrimitive(spec.name))
            put("description", JsonPrimitive(spec.summary))
            put("parameters", buildJsonObject {
                put("type", JsonPrimitive("object"))
                put("properties", buildJsonObject {
                    for (arg in spec.args) {
                        put(arg.name, buildJsonObject {
                            put("type", JsonPrimitive(if (arg.type == ArgType.INTEGER) "integer" else "string"))
                            if (arg.note.isNotBlank()) put("description", JsonPrimitive(arg.note))
                        })
                    }
                })
                put("required", JsonArray(spec.args.filter { it.required }.map { JsonPrimitive(it.name) }))
            })
        })
    }

    fun messagesJson(messages: List<Message>): String = buildJsonArray {
        for (m in messages) {
            add(buildJsonObject {
                put("role", JsonPrimitive(m.role.value))
                when (m.role) {
                    Role.TOOL -> {
                        put("tool_call_id", JsonPrimitive(m.toolCallId))
                        put("name", JsonPrimitive(m.toolName))
                        put("content", JsonPrimitive(m.content))
                    }
                    Role.ASSISTANT -> {
                        put("content", JsonPrimitive(m.content))
                        if (m.reasoning.isNotEmpty()) put("reasoning", JsonPrimitive(m.reasoning))
                        if (m.toolCalls.isNotEmpty()) {
                            put("tool_calls", buildJsonArray {
                                for (c in m.toolCalls) {
                                    add(buildJsonObject {
                                        put("id", JsonPrimitive(c.id))
                                        put("type", JsonPrimitive("function"))
                                        put("function", buildJsonObject {
                                            put("name", JsonPrimitive(c.name))
                                            val args = runCatching {
                                                json.parseToJsonElement(c.arguments) as? JsonObject
                                            }.getOrNull()
                                            put("arguments", JsonPrimitive(if (args != null) c.arguments else "{}"))
                                        })
                                    })
                                }
                            })
                        }
                    }
                    else -> put("content", JsonPrimitive(m.content))
                }
            })
        }
    }.toString()

    /** Reads the JSON nativeChatParse returns; plain text is content when the JSON is absent. */
    fun parseReply(text: String): Reply {
        val obj = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull()
            ?: return Reply(content = text)
        val content = (obj["content"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val reasoning = (obj["reasoning"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val calls = (obj["tool_calls"] as? JsonArray)?.mapNotNull { element ->
            val call = element as? JsonObject ?: return@mapNotNull null
            val name = (call["name"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            val arguments = (call["arguments"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            val id = (call["id"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            ToolInvocation(name, arguments.ifEmpty { "{}" }, id)
        }.orEmpty()
        return Reply(content, reasoning, calls)
    }

    /** One call's arguments JSON string as the string map the tools take. */
    fun argsMap(arguments: String): Map<String, String> {
        val obj = runCatching { json.parseToJsonElement(arguments) as? JsonObject }.getOrNull()
            ?: return emptyMap()
        val out = linkedMapOf<String, String>()
        for ((key, value) in obj) {
            out[key] = when (value) {
                is JsonPrimitive -> value.contentOrNull ?: ""
                else -> value.toString()
            }
        }
        return out
    }
}
