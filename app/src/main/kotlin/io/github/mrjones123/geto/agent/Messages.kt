package io.github.mrjones123.geto.agent

/** One tool call the model asked for, with the arguments as the JSON string the template gave. */
data class ToolInvocation(val name: String, val arguments: String, val id: String = "")

/** One turn of the conversation as the chat template sees it. */
data class Message(
    val role: Role,
    val content: String = "",
    val toolCalls: List<ToolInvocation> = emptyList(),
    val toolCallId: String = "",
    val toolName: String = "",
    val reasoning: String = "",
)

enum class Role(val value: String) {
    SYSTEM("system"),
    USER("user"),
    ASSISTANT("assistant"),
    TOOL("tool"),
}
