package io.github.mrjones123.geto.agent

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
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
    override val spec: ToolSpec,
    override val asks: Boolean = false,
    private val answer: (Map<String, String>) -> ToolResult = { ToolResult("ok") },
) : Tool {
    constructor(name: String, asks: Boolean = false, answer: (Map<String, String>) -> ToolResult = { ToolResult("ok") }) :
        this(ToolSpec(name, "a test tool", emptyList()), asks, answer)

    val calls = mutableListOf<Map<String, String>>()
    override suspend fun run(args: Map<String, String>): ToolResult {
        calls += args
        return answer(args)
    }
}

class AgentTest {
    private fun block(name: String, vararg params: Pair<String, String>): String = buildString {
        append("<tool name=\"$name\">")
        for ((key, value) in params) append("<param name=\"$key\">$value</param>")
        append("</tool>")
    }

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
        val llm = FakeLlm(block("list_files", "path" to ""), "There are two files.")
        val agent = Agent(llm, listOf(tool))
        val history = mutableListOf<Message>()
        val reply = agent.turn(history, "what is here?")
        assertThat(reply).isEqualTo("There are two files.")
        assertThat(tool.calls).hasSize(1)
        assertThat(tool.calls.single().containsKey("path")).isTrue()
        val secondPrompt = llm.prompts[1]
        assertThat(secondPrompt.first().role).isEqualTo(Role.SYSTEM)
        assertThat(secondPrompt.last().content).contains("<tool_result name=\"list_files\">")
        assertThat(secondPrompt.last().content).contains("index.html")
        assertThat(secondPrompt.last().content).contains("</tool_result>")
    }

    @Test
    fun `a failed tool result carries the ok flag`() = runTest {
        val tool = FakeTool("list_files") { ToolResult("no such folder", ok = false) }
        val llm = FakeLlm(block("list_files"), "Sorry.")
        val agent = Agent(llm, listOf(tool))
        agent.turn(mutableListOf(), "x")
        assertThat(llm.prompts[1].last().content).contains("<tool_result name=\"list_files\" ok=\"false\">")
    }

    @Test
    fun `an unknown tool is told which ones exist`() = runTest {
        val llm = FakeLlm(block("nope"), "Sorry.")
        val agent = Agent(llm, listOf(FakeTool("list_files"), FakeTool("read_file")))
        agent.turn(mutableListOf(), "x")
        val fed = llm.prompts[1].last().content
        assertThat(fed).contains("no tool called \"nope\"")
        assertThat(fed).contains("list_files")
    }

    @Test
    fun `a broken block is fed back and the model tries again`() = runTest {
        val tool = FakeTool("list_files")
        val llm = FakeLlm("<tool><param name=\"path\">x</param></tool>", block("list_files"), "Done.")
        val agent = Agent(llm, listOf(tool))
        val reply = agent.turn(mutableListOf(), "x")
        assertThat(reply).isEqualTo("Done.")
        assertThat(llm.prompts[1].last().content).contains("could not be read")
        assertThat(tool.calls).hasSize(1)
    }

    @Test
    fun `a declined tool does not run`() = runTest {
        val tool = FakeTool("run_command", asks = true)
        val llm = FakeLlm(block("run_command", "command" to "ls"), "I will not run it.")
        val agent = Agent(llm, listOf(tool), approve = { false })
        val reply = agent.turn(mutableListOf(), "x")
        assertThat(reply).isEqualTo("I will not run it.")
        assertThat(tool.calls).isEmpty()
        val fed = llm.prompts[1].last().content
        assertThat(fed).contains("user declined")
        assertThat(fed).contains("ok=\"false\"")
    }

    @Test
    fun `an approved tool runs`() = runTest {
        val tool = FakeTool("run_command", asks = true)
        val llm = FakeLlm(block("run_command"), "Ran it.")
        val agent = Agent(llm, listOf(tool), approve = { true })
        agent.turn(mutableListOf(), "x")
        assertThat(tool.calls).hasSize(1)
    }

    @Test
    fun `a crashing tool becomes a message instead of an exception`() = runTest {
        val tool = object : Tool {
            override val spec = ToolSpec("boom", "", emptyList())
            override suspend fun run(args: Map<String, String>): ToolResult = error("kaput")
        }
        val llm = FakeLlm(block("boom"), "That failed.")
        val agent = Agent(llm, listOf(tool))
        assertThat(agent.turn(mutableListOf(), "x")).isEqualTo("That failed.")
        assertThat(llm.prompts[1].last().content).contains("kaput")
    }

    @Test
    fun `the loop stops at the round cap`() = runTest {
        val tool = FakeTool("list_files")
        val replies = List(10) { block("list_files") }
        val llm = FakeLlm(*replies.toTypedArray())
        val agent = Agent(llm, listOf(tool), maxRounds = 3)
        val reply = agent.turn(mutableListOf(), "x")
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
    fun `args reach the tool as strings`() = runTest {
        val tool = FakeTool(
            ToolSpec(
                "write_file",
                "",
                listOf(
                    ArgSpec("path", ArgType.LINE, true),
                    ArgSpec("content", ArgType.TEXT, true),
                ),
            ),
        )
        val llm = FakeLlm(block("write_file", "path" to "a.html", "content" to "<h1 class=\"x\">hi</h1>"), "ok")
        Agent(llm, listOf(tool)).turn(mutableListOf(), "x")
        assertThat(tool.calls.single()["content"]).isEqualTo("<h1 class=\"x\">hi</h1>")
    }
}
