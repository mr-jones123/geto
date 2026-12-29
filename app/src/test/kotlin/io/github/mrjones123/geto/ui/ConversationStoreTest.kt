package io.github.mrjones123.geto.ui

import com.google.common.truth.Truth.assertThat
import io.github.mrjones123.geto.agent.Message
import io.github.mrjones123.geto.agent.Role
import io.github.mrjones123.geto.agent.ToolInvocation
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ConversationStoreTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `round trips threads with thinking and tool history sorted newest first`() {
        val store = ConversationStore(tmp.newFile("conversations.json"))
        val older = ConversationThread(
            id = "t1",
            title = "Older chat",
            updatedAt = 1000L,
            messages = listOf(
                ChatMessage(ChatRole.USER, "Hi"),
                ChatMessage(ChatRole.ASSISTANT, "Hello!", thinking = "Greet politely"),
            ),
            history = listOf(
                Message(Role.USER, "Hi"),
                Message(
                    Role.ASSISTANT,
                    "Hello!",
                    toolCalls = listOf(ToolInvocation("list_files", "{}", "c1")),
                    reasoning = "Greet politely",
                ),
            ),
        )
        val newer = ConversationThread(
            id = "t2",
            title = "Newer chat",
            updatedAt = 2000L,
            messages = listOf(ChatMessage(ChatRole.USER, "Explain Ouro")),
            history = listOf(Message(Role.USER, "Explain Ouro")),
        )
        store.saveAll(listOf(older, newer))

        val loaded = store.loadAll()
        assertThat(loaded.map { it.id }).containsExactly("t2", "t1").inOrder()
        assertThat(loaded[1].messages[1].thinking).isEqualTo("Greet politely")
        assertThat(loaded[1].history[1].toolCalls.single().name).isEqualTo("list_files")
    }

    @Test
    fun `derives concise single line titles`() {
        assertThat(ConversationStore.deriveTitle("  First line\nSecond line  ")).isEqualTo("First line Second line")
        assertThat(ConversationStore.deriveTitle("")).isEqualTo("New chat")
        val long = "a".repeat(60)
        assertThat(ConversationStore.deriveTitle(long).length).isAtMost(44)
    }
}
