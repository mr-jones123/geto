package io.github.alpharomercoma.kiln.agent

/** One turn of the conversation as the chat template sees it. */
data class Message(val role: Role, val content: String)

enum class Role(val value: String) {
    SYSTEM("system"),
    USER("user"),
    ASSISTANT("assistant"),
}
