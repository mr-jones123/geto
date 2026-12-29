package io.github.mrjones123.geto.ui

import io.github.mrjones123.geto.agent.Message
import io.github.mrjones123.geto.agent.Role
import io.github.mrjones123.geto.agent.ToolInvocation
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import java.io.File
import java.util.UUID

/** Lightweight summary of a saved conversation for the history drawer. */
data class ThreadSummary(
    val id: String,
    val title: String,
    val updatedAt: Long,
    val messageCount: Int,
)

/** Full persisted conversation: visible UI messages + LLM agent history. */
data class ConversationThread(
    val id: String = UUID.randomUUID().toString(),
    val title: String = "New chat",
    val updatedAt: Long = System.currentTimeMillis(),
    val messages: List<ChatMessage> = emptyList(),
    val history: List<Message> = emptyList(),
) {
    fun summary(): ThreadSummary = ThreadSummary(
        id = id,
        title = title,
        updatedAt = updatedAt,
        messageCount = messages.count { it.role != ChatRole.TOOL },
    )
}

/** Persists conversation threads to a single local JSON file (atomic write via temp file). */
class ConversationStore(private val file: File) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun loadAll(): List<ConversationThread> {
        if (!file.isFile) return emptyList()
        val raw = runCatching { file.readText() }.getOrNull() ?: return emptyList()
        val array = runCatching { json.parseToJsonElement(raw) as? JsonArray }.getOrNull() ?: return emptyList()
        return array.mapNotNull { parseThread(it as? JsonObject ?: return@mapNotNull null) }
            .sortedByDescending { it.updatedAt }
    }

    fun saveAll(threads: List<ConversationThread>) {
        val sorted = threads.sortedByDescending { it.updatedAt }
        val payload = buildJsonArray {
            for (t in sorted) add(encodeThread(t))
        }.toString()
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText(payload)
        if (!tmp.renameTo(file)) {
            file.writeText(payload)
            tmp.delete()
        }
    }

    private fun encodeThread(t: ConversationThread): JsonObject = buildJsonObject {
        put("id", JsonPrimitive(t.id))
        put("title", JsonPrimitive(t.title))
        put("updatedAt", JsonPrimitive(t.updatedAt))
        put("messages", buildJsonArray {
            for (m in t.messages) {
                add(buildJsonObject {
                    put("role", JsonPrimitive(m.role.name))
                    put("text", JsonPrimitive(m.text))
                    if (m.thinking.isNotEmpty()) put("thinking", JsonPrimitive(m.thinking))
                })
            }
        })
        put("history", buildJsonArray {
            for (h in t.history) add(encodeHistoryMessage(h))
        })
    }

    private fun encodeHistoryMessage(h: Message): JsonObject = buildJsonObject {
        put("role", JsonPrimitive(h.role.name))
        put("content", JsonPrimitive(h.content))
        if (h.reasoning.isNotEmpty()) put("reasoning", JsonPrimitive(h.reasoning))
        if (h.toolCallId.isNotEmpty()) put("toolCallId", JsonPrimitive(h.toolCallId))
        if (h.toolName.isNotEmpty()) put("toolName", JsonPrimitive(h.toolName))
        if (h.toolCalls.isNotEmpty()) {
            put("toolCalls", buildJsonArray {
                for (c in h.toolCalls) {
                    add(buildJsonObject {
                        put("id", JsonPrimitive(c.id))
                        put("name", JsonPrimitive(c.name))
                        put("arguments", JsonPrimitive(c.arguments))
                    })
                }
            })
        }
    }

    private fun parseThread(obj: JsonObject): ConversationThread? {
        val id = obj.str("id") ?: return null
        val title = obj.str("title").orEmpty().ifBlank { "New chat" }
        val updatedAt = (obj["updatedAt"] as? JsonPrimitive)?.longOrNull ?: 0L
        val messages = (obj["messages"] as? JsonArray)?.mapNotNull { el ->
            val m = el as? JsonObject ?: return@mapNotNull null
            val role = runCatching { ChatRole.valueOf(m.str("role").orEmpty()) }.getOrNull() ?: return@mapNotNull null
            ChatMessage(role, m.str("text").orEmpty(), m.str("thinking").orEmpty())
        }.orEmpty()
        val history = (obj["history"] as? JsonArray)?.mapNotNull { el ->
            parseHistoryMessage(el as? JsonObject ?: return@mapNotNull null)
        }.orEmpty()
        return ConversationThread(id, title, updatedAt, messages, history)
    }

    private fun parseHistoryMessage(obj: JsonObject): Message? {
        val role = runCatching { Role.valueOf(obj.str("role").orEmpty()) }.getOrNull() ?: return null
        val calls = (obj["toolCalls"] as? JsonArray)?.mapNotNull { el ->
            val c = el as? JsonObject ?: return@mapNotNull null
            val name = c.str("name") ?: return@mapNotNull null
            ToolInvocation(name, c.str("arguments").orEmpty(), c.str("id").orEmpty())
        }.orEmpty()
        return Message(
            role = role,
            content = obj.str("content").orEmpty(),
            toolCalls = calls,
            toolCallId = obj.str("toolCallId").orEmpty(),
            toolName = obj.str("toolName").orEmpty(),
            reasoning = obj.str("reasoning").orEmpty(),
        )
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull

    companion object {
        fun deriveTitle(firstPrompt: String): String {
            val singleLine = firstPrompt.trim().replace(Regex("\\s+"), " ")
            if (singleLine.isEmpty()) return "New chat"
            return if (singleLine.length <= 44) singleLine else singleLine.take(43).trimEnd() + "…"
        }
    }
}
