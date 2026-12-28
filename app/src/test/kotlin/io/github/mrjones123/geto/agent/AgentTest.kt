package io.github.mrjones123.geto.agent

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test

private class FakeLlm(private vararg val replies: Reply) : Llm {
    val prompts = mutableListOf<List<Message>>()
    val toolLists = mutableListOf<List<ToolSpec>>()
    private var next = 0
    override val isLoaded: Boolean = true
    override suspend fun load(path: String) = Unit
    override fun unload() = Unit
    override suspend fun generate(
        messages: List<Message>,
        tools: List<ToolSpec>,
        maxTokens: Int,
        enableThinking: Boolean,
        onToken: (String) -> Unit,
    ): Reply {
        prompts += messages
        toolLists += tools
        val reply = replies[next++]
        if (reply.content.isNotEmpty()) onToken(reply.content)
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
    private fun call(name: String, arguments: String = "{}", id: String = "c1") =
        Reply(toolCalls = listOf(ToolInvocation(name, arguments, id)))

    @Test
    fun `prose ends the turn`() = runTest {
        val llm = FakeLlm(Reply(content = "Done, the page is saved."))
        val agent = Agent(llm, listOf(FakeTool("list_files")))
        val history = mutableListOf<Message>()
        val reply = agent.turn(history, "hi")
        assertThat(reply).isEqualTo("Done, the page is saved.")
        assertThat(history.map { it.role }).containsExactly(Role.USER, Role.ASSISTANT).inOrder()
    }

    @Test
    fun `a tool call runs and its result goes back as a tool message`() = runTest {
        val tool = FakeTool("list_files") { ToolResult("index.html\nstyles.css") }
        val llm = FakeLlm(call("list_files", "{}", "call_1"), Reply(content = "There are two files."))
        val agent = Agent(llm, listOf(tool))
        val history = mutableListOf<Message>()
        val reply = agent.turn(history, "what is here?")
        assertThat(reply).isEqualTo("There are two files.")
        assertThat(tool.calls).hasSize(1)
        val toolMessage = llm.prompts[1].last()
        assertThat(toolMessage.role).isEqualTo(Role.TOOL)
        assertThat(toolMessage.toolCallId).isEqualTo("call_1")
        assertThat(toolMessage.content).contains("index.html")
        assertThat(llm.prompts[1].any { it.role == Role.ASSISTANT && it.toolCalls.isNotEmpty() }).isTrue()
        assertThat(llm.toolLists.first()).hasSize(1)
    }

    @Test
    fun `an unknown tool is told which ones exist`() = runTest {
        val llm = FakeLlm(call("nope"), Reply(content = "Sorry."))
        val agent = Agent(llm, listOf(FakeTool("list_files"), FakeTool("read_file")))
        agent.turn(mutableListOf(), "x")
        val fed = llm.prompts[1].last().content
        assertThat(fed).contains("no tool called \"nope\"")
        assertThat(fed).contains("list_files")
    }

    @Test
    fun `a declined tool does not run and the model is told`() = runTest {
        val tool = FakeTool("run_command", asks = true)
        val llm = FakeLlm(call("run_command", "{\"command\":\"ls\"}"), Reply(content = "I will not run it."))
        val agent = Agent(llm, listOf(tool), approve = { false })
        val reply = agent.turn(mutableListOf(), "x")
        assertThat(reply).isEqualTo("I will not run it.")
        assertThat(tool.calls).isEmpty()
        assertThat(llm.prompts[1].last().content).contains("user declined")
    }

    @Test
    fun `an approved tool runs`() = runTest {
        val tool = FakeTool("run_command", asks = true)
        val llm = FakeLlm(call("run_command"), Reply(content = "Ran it."))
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
        val llm = FakeLlm(call("boom"), Reply(content = "That failed."))
        val agent = Agent(llm, listOf(tool))
        assertThat(agent.turn(mutableListOf(), "x")).isEqualTo("That failed.")
        assertThat(llm.prompts[1].last().content).contains("kaput")
    }

    @Test
    fun `the loop stops at the round cap`() = runTest {
        val tool = FakeTool("list_files")
        val replies = List(10) { call("list_files") }
        val llm = FakeLlm(*replies.toTypedArray())
        val agent = Agent(llm, listOf(tool), maxRounds = 3)
        val reply = agent.turn(mutableListOf(), "x")
        assertThat(reply).contains("Stopped after 3 rounds")
        assertThat(tool.calls).hasSize(3)
    }

    @Test
    fun `tokens are reported as they arrive`() = runTest {
        val events = mutableListOf<AgentEvent>()
        val llm = FakeLlm(Reply(content = "hello"))
        val agent = Agent(llm, emptyList(), onEvent = { events += it })
        agent.turn(mutableListOf(), "x")
        assertThat(events.filterIsInstance<AgentEvent.Token>().single().text).isEqualTo("hello")
    }

    @Test
    fun `an exhausted truncated write stops with its budget instead of retrying`() = runTest {
        val tool = FakeTool(
            ToolSpec("write_file", "", listOf(ArgSpec("path", ArgType.LINE, true), ArgSpec("content", ArgType.TEXT, true))),
        )
        val cut = Reply(
            toolCalls = listOf(ToolInvocation("write_file", "{}", "c1")),
            promptTokens = 15484,
            contextTokens = 16384,
            outputBudget = 900,
            generatedTokens = 900,
            truncated = true,
            contextLimited = true,
        )
        val llm = FakeLlm(cut, Reply(content = "never reached"))
        val agent = Agent(llm, listOf(tool))
        val reply = agent.turn(mutableListOf(), "build it")
        assertThat(tool.calls).isEmpty()
        assertThat(llm.prompts).hasSize(1)
        assertThat(reply).contains("round 1")
        assertThat(reply).contains("15484")
        assertThat(reply).contains("900")
        assertThat(reply).contains("truncated")
    }

    @Test
    fun `a context limited write missing only its content is not run`() = runTest {
        val tool = FakeTool(
            ToolSpec("write_file", "", listOf(ArgSpec("path", ArgType.LINE, true), ArgSpec("content", ArgType.TEXT, true))),
        )
        val cut = Reply(
            toolCalls = listOf(ToolInvocation("write_file", "{\"path\":\"index.html\"}", "c1")),
            promptTokens = 15000,
            contextTokens = 16384,
            outputBudget = 1024,
            generatedTokens = 1024,
            truncated = true,
            contextLimited = true,
        )
        val reply = Agent(FakeLlm(cut), listOf(tool)).turn(mutableListOf(), "x")
        assertThat(tool.calls).isEmpty()
        assertThat(reply).startsWith("Stopped on round 1")
    }

    @Test
    fun `an unrelated malformed argument still reaches the tool`() = runTest {
        val tool = FakeTool(
            ToolSpec("write_file", "", listOf(ArgSpec("path", ArgType.LINE, true), ArgSpec("content", ArgType.TEXT, true))),
        ) { ToolResult("write_file needs a path.", ok = false) }
        val malformed = Reply(toolCalls = listOf(ToolInvocation("write_file", "{}", "c1")))
        val llm = FakeLlm(malformed, Reply(content = "I will try another way."))
        val reply = Agent(llm, listOf(tool)).turn(mutableListOf(), "x")
        assertThat(tool.calls).hasSize(1)
        assertThat(llm.prompts).hasSize(2)
        assertThat(reply).isEqualTo("I will try another way.")
    }

    @Test
    fun `a complete write at the context boundary still runs`() = runTest {
        val tool = FakeTool(
            ToolSpec("write_file", "", listOf(ArgSpec("path", ArgType.LINE, true), ArgSpec("content", ArgType.TEXT, true))),
        )
        val arguments = "{\"path\":\"index.html\",\"content\":\"<h1>Hi</h1>\"}"
        val boundary = Reply(
            toolCalls = listOf(ToolInvocation("write_file", arguments, "c1")),
            promptTokens = 15484,
            contextTokens = 16384,
            outputBudget = 900,
            generatedTokens = 900,
            truncated = true,
            contextLimited = true,
        )
        val llm = FakeLlm(boundary, Reply(content = "Saved."))
        val reply = Agent(llm, listOf(tool)).turn(mutableListOf(), "x")
        assertThat(tool.calls.single()["content"]).isEqualTo("<h1>Hi</h1>")
        assertThat(reply).isEqualTo("Saved.")
    }

    @Test
    fun `arguments reach the tool as strings`() = runTest {
        val tool = FakeTool(ToolSpec("write_file", "", emptyList()))
        val arguments = "{\"path\":\"a.html\",\"content\":\"<h1 class=\\\"x\\\">hi</h1>\",\"n\":3}"
        val llm = FakeLlm(call("write_file", arguments), Reply(content = "ok"))
        Agent(llm, listOf(tool)).turn(mutableListOf(), "x")
        val args = tool.calls.single()
        assertThat(args["path"]).isEqualTo("a.html")
        assertThat(args["content"]).isEqualTo("<h1 class=\"x\">hi</h1>")
        assertThat(args["n"]).isEqualTo("3")
    }
}
