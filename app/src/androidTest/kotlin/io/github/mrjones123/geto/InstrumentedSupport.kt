package io.github.mrjones123.geto

import io.github.mrjones123.geto.agent.Tool
import io.github.mrjones123.geto.agent.ToolResult
import io.github.mrjones123.geto.shell.Shell
import io.github.mrjones123.geto.shell.ShellResult
import java.io.File

/** Shell stand-in for an instrumented run: captures commands and runs them through the shim. */
internal class RecordingShell(private val shim: File) : Shell {
    val commands = mutableListOf<String>()
    override val installed: Boolean = true
    override fun permissionGranted(): Boolean = true
    override suspend fun run(command: String, workdir: String, timeoutSeconds: Int): ShellResult {
        commands += "$command|$workdir"
        return evalShell(command, workdir, timeoutSeconds, shim)
    }
}

/** Tool wrapper for an instrumented run: records each call before delegating. */
internal class RecordingTool(
    private val delegate: Tool,
    private val calls: MutableList<Pair<String, Map<String, String>>>,
) : Tool {
    override val spec = delegate.spec
    override val asks = delegate.asks
    override suspend fun run(args: Map<String, String>): ToolResult {
        calls += spec.name to args
        return delegate.run(args)
    }
}
