package io.github.alpharomercoma.kiln.agent

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Test

private class FakeLlm(private vararg val replies: String) : Llm {
    val prompts = mutableListOf<List<Message>>()
    private var next = 0
    override val isLoaded: Boolean = true
    override suspend fun load(path: String) = Unit
    override fun unload() = Unit
    override suspend fun generate(
        messages: List<Message>,
        maxTokens: Int,
        onToken: (String) -> Unit,
    ): String {
        prompts += messages
        val reply = replies[next++]
        onToken(reply)
        return reply
    }
    override fun cancel() = Unit
}

private class FakeTool(
    override val name: String,
    override val asks: Boolean = false,
    private val answer: (JsonObject) -> ToolResult = { ToolResult("ok") },
) : Tool {
    val calls = mutableListOf<JsonObject>()
    override val description = "a test tool"
    override val parameters = "{}"
    override suspend fun run(args: JsonObject): ToolResult {
        calls += args
        return answer(args)
    }
}

class AgentTest {
    private fun block(name: String, args: String = "{}") = "```tool\n{\"name\":\"$name\",\"args\":$args}\n```"

    @Test
    fun `prose ends the turn`() = runTest {
        val llm = FakeLlm("Done, the page is saved.")
        val agent = Agent(llm, listOf(FakeTool("list_files")))
        val history = mutableListOf<Message>()
        val reply = agent.turn(history, "hi")
        assertThat(reply).isEqualTo("Done, the page is saved.")
        assertThat(history.map { it.role }).containsExactly(Role.USER, Role.ASSISTANT).inOrder()
    }

    @Test
    fun `a tool call runs and its result goes back in the prompt`() = runTest {
        val tool = FakeTool("list_files") { ToolResult("index.html\nstyles.css") }
        val llm = FakeLlm(block("list_files", "{\"path\":\"\"}"), "There are two files.")
        val agent = Agent(llm, listOf(tool))
        val history = mutableListOf<Message>()
        val reply = agent.turn(history, "what is here?")
        assertThat(reply).isEqualTo("There are two files.")
        assertThat(tool.calls).hasSize(1)
        assertThat(tool.calls.single().containsKey("path")).isTrue()
        val secondPrompt = llm.prompts[1]
        assertThat(secondPrompt.first().role).isEqualTo(Role.SYSTEM)
        assertThat(secondPrompt.last().content).contains("Tool list_files returned:")
        assertThat(secondPrompt.last().content).contains("index.html")
    }

    @Test
    fun `an unknown tool is told which ones exist`() = runTest {
        val llm = FakeLlm(block("nope"), "Sorry.")
        val agent = Agent(llm, listOf(FakeTool("list_files"), FakeTool("read_file")))
        val history = mutableListOf<Message>()
        agent.turn(history, "x")
        val fed = llm.prompts[1].last().content
        assertThat(fed).contains("no tool called \"nope\"")
        assertThat(fed).contains("list_files")
    }

    @Test
    fun `a broken block is fed back and the model tries again`() = runTest {
        val tool = FakeTool("list_files")
        val llm = FakeLlm("```tool\nnot json\n```", block("list_files"), "Done.")
        val agent = Agent(llm, listOf(tool))
        val history = mutableListOf<Message>()
        val reply = agent.turn(history, "x")
        assertThat(reply).isEqualTo("Done.")
        assertThat(llm.prompts[1].last().content).contains("could not be read")
        assertThat(tool.calls).hasSize(1)
    }

    @Test
    fun `a declined tool does not run`() = runTest {
        val tool = FakeTool("run_command", asks = true)
        val llm = FakeLlm(block("run_command"), "I will not run it.")
        val agent = Agent(llm, listOf(tool), approve = { false })
        val history = mutableListOf<Message>()
        val reply = agent.turn(history, "x")
        assertThat(reply).isEqualTo("I will not run it.")
        assertThat(tool.calls).isEmpty()
        assertThat(llm.prompts[1].last().content).contains("user declined")
    }

    @Test
    fun `an approved tool runs`() = runTest {
        val tool = FakeTool("run_command", asks = true)
        val llm = FakeLlm(block("run_command"), "Ran it.")
        val agent = Agent(llm, listOf(tool), approve = { true })
        val history = mutableListOf<Message>()
        agent.turn(history, "x")
        assertThat(tool.calls).hasSize(1)
    }

    @Test
    fun `a crashing tool becomes a message instead of an exception`() = runTest {
        val tool = object : Tool {
            override val name = "boom"
            override val description = ""
            override val parameters = "{}"
            override suspend fun run(args: JsonObject): ToolResult = error("kaput")
        }
        val llm = FakeLlm(block("boom"), "That failed.")
        val agent = Agent(llm, listOf(tool))
        val history = mutableListOf<Message>()
        assertThat(agent.turn(history, "x")).isEqualTo("That failed.")
        assertThat(llm.prompts[1].last().content).contains("kaput")
    }

    @Test
    fun `the loop stops at the round cap`() = runTest {
        val tool = FakeTool("list_files")
        val replies = List(10) { block("list_files") }
        val llm = FakeLlm(*replies.toTypedArray())
        val agent = Agent(llm, listOf(tool), maxRounds = 3)
        val history = mutableListOf<Message>()
        val reply = agent.turn(history, "x")
        assertThat(reply).contains("Stopped after 3 rounds")
        assertThat(tool.calls).hasSize(3)
    }

    @Test
    fun `tokens are reported as they arrive`() = runTest {
        val events = mutableListOf<AgentEvent>()
        val llm = FakeLlm("hello")
        val agent = Agent(llm, emptyList(), onEvent = { events += it })
        agent.turn(mutableListOf(), "x")
        assertThat(events.filterIsInstance<AgentEvent.Token>().single().text).isEqualTo("hello")
    }

    @Test
    fun `args reach the tool as json`() = runTest {
        val tool = FakeTool("write_file")
        val llm = FakeLlm(block("write_file", "{\"path\":\"a.html\",\"content\":\"x\"}"), "ok")
        val agent = Agent(llm, listOf(tool))
        agent.turn(mutableListOf(), "x")
        assertThat(tool.calls.single().str("content")).isEqualTo(JsonPrimitive("x").content)
    }
}
