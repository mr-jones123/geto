package io.github.mrjones123.geto.git

import org.eclipse.jgit.api.Git
import org.eclipse.jgit.diff.DiffFormatter
import org.eclipse.jgit.lib.PersonIdent
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Pure-JVM Git operations powered by Eclipse JGit.
 * Runs in-process on any arm64-v8a Android phone/tablet with zero Termux or native git binary.
 */
object GitRunner {
    fun run(repoDir: File, commandLine: String, token: String? = null): Pair<Boolean, String> {
        val args = tokenizeArgs(commandLine.trim())
        if (args.isEmpty()) return false to "git needs a subcommand (init, status, diff, add, commit, log, branch, checkout, clone, pull, push)."
        val sub = if (args[0] == "git") args.drop(1) else args
        if (sub.isEmpty()) return false to "git needs a subcommand."
        val cmd = sub[0].lowercase()
        val rest = sub.drop(1)

        return runCatching {
            when (cmd) {
                "init" -> doInit(repoDir)
                "status" -> doStatus(repoDir)
                "diff" -> doDiff(repoDir)
                "add" -> doAdd(repoDir, rest)
                "commit" -> doCommit(repoDir, rest)
                "log" -> doLog(repoDir, rest)
                "branch" -> doBranch(repoDir, rest)
                "checkout", "switch" -> doCheckout(repoDir, rest)
                "clone" -> doClone(repoDir, rest, token)
                "pull" -> doPull(repoDir, token)
                "push" -> doPush(repoDir, token)
                else -> false to "Unsupported git subcommand \"$cmd\". Supported: init, status, diff, add, commit, log, branch, checkout, clone, pull, push."
            }
        }.getOrElse { e -> false to "git $cmd failed: ${e.message ?: e::class.simpleName}" }
    }

    private fun doInit(dir: File): Pair<Boolean, String> {
        dir.mkdirs()
        Git.init().setDirectory(dir).setInitialBranch("main").call().close()
        return true to "Initialized empty Git repository in ${dir.name}/.git (branch main)."
    }

    private fun doStatus(dir: File): Pair<Boolean, String> = Git.open(dir).use { git ->
        val branch = git.repository.branch ?: "HEAD"
        val st = git.status().call()
        val lines = mutableListOf("On branch $branch")
        if (st.added.isNotEmpty()) lines += "Staged (new): " + st.added.sorted().joinToString(", ")
        if (st.changed.isNotEmpty()) lines += "Staged (modified): " + st.changed.sorted().joinToString(", ")
        if (st.removed.isNotEmpty()) lines += "Staged (deleted): " + st.removed.sorted().joinToString(", ")
        if (st.modified.isNotEmpty()) lines += "Modified: " + st.modified.sorted().joinToString(", ")
        if (st.missing.isNotEmpty()) lines += "Deleted: " + st.missing.sorted().joinToString(", ")
        if (st.untracked.isNotEmpty()) lines += "Untracked: " + st.untracked.sorted().joinToString(", ")
        if (lines.size == 1) lines += "nothing to commit, working tree clean"
        true to lines.joinToString("\n")
    }

    private fun doDiff(dir: File): Pair<Boolean, String> = Git.open(dir).use { git ->
        val out = ByteArrayOutputStream()
        DiffFormatter(out).use { fmt ->
            fmt.setRepository(git.repository)
            val entries = git.diff().setOutputStream(out).call()
            if (entries.isEmpty()) return true to "(no unstaged diff)"
        }
        val text = out.toString(Charsets.UTF_8.name())
        val capped = if (text.length > 8000) text.take(8000) + "\n... (diff truncated)" else text
        true to capped.ifBlank { "(no unstaged diff)" }
    }

    private fun doAdd(dir: File, rest: List<String>): Pair<Boolean, String> = Git.open(dir).use { git ->
        val targets = if (rest.isEmpty() || rest == listOf("-A") || rest == listOf("--all")) listOf(".") else rest.filterNot { it.startsWith("-") }
        val cmd = git.add()
        for (t in targets) cmd.addFilepattern(t)
        cmd.call()
        true to "Staged ${targets.joinToString(" ")}."
    }

    private fun doCommit(dir: File, rest: List<String>): Pair<Boolean, String> = Git.open(dir).use { git ->
        val stageAll = "-a" in rest || "-am" in rest
        if (stageAll) git.add().addFilepattern(".").call()
        val msgIdx = rest.indexOfFirst { it == "-m" || it == "-am" }
        val msg = if (msgIdx >= 0 && msgIdx + 1 < rest.size) rest[msgIdx + 1] else rest.joinToString(" ").trim()
        if (msg.isBlank()) return false to "git commit needs a message: git commit -m \"your message\""
        val ident = PersonIdent("Geto", "geto@local")
        val rev = git.commit().setAuthor(ident).setCommitter(ident).setMessage(msg).call()
        true to "[${git.repository.branch} ${rev.name.take(7)}] $msg"
    }

    private fun doLog(dir: File, rest: List<String>): Pair<Boolean, String> = Git.open(dir).use { git ->
        val limit = rest.firstOrNull { it.startsWith("-") && it.drop(1).all(Char::isDigit) }?.drop(1)?.toIntOrNull()
            ?: rest.indexOf("-n").takeIf { it >= 0 }?.let { rest.getOrNull(it + 1)?.toIntOrNull() }
            ?: 10
        val commits = runCatching { git.log().setMaxCount(limit.coerceIn(1, 50)).call().toList() }.getOrElse { emptyList() }
        if (commits.isEmpty()) return true to "(no commits yet)"
        true to commits.joinToString("\n") { c -> "${c.name.take(7)} ${c.shortMessage}" }
    }

    private fun doBranch(dir: File, rest: List<String>): Pair<Boolean, String> = Git.open(dir).use { git ->
        if (rest.isEmpty()) {
            val current = git.repository.branch
            val branches = git.branchList().call().map { ref ->
                val short = ref.name.removePrefix("refs/heads/")
                if (short == current) "* $short" else "  $short"
            }
            return true to branches.joinToString("\n").ifBlank { "(no branches yet)" }
        }
        val name = rest.last()
        git.branchCreate().setName(name).call()
        true to "Created branch $name."
    }

    private fun doCheckout(dir: File, rest: List<String>): Pair<Boolean, String> = Git.open(dir).use { git ->
        val create = "-b" in rest || "-c" in rest
        val name = rest.lastOrNull { !it.startsWith("-") } ?: return false to "git checkout needs a branch name."
        git.checkout().setCreateBranch(create).setName(name).call()
        true to "Switched to ${if (create) "a new " else ""}branch '$name'."
    }

    private fun doClone(dir: File, rest: List<String>, token: String?): Pair<Boolean, String> {
        val url = rest.firstOrNull { !it.startsWith("-") } ?: return false to "git clone needs a repository URL."
        val target = rest.dropWhile { it != url }.drop(1).firstOrNull()?.let { File(dir, it) } ?: dir
        val cmd = Git.cloneRepository().setURI(url).setDirectory(target)
        creds(token)?.let(cmd::setCredentialsProvider)
        cmd.call().close()
        return true to "Cloned $url into ${target.name}."
    }

    private fun doPull(dir: File, token: String?): Pair<Boolean, String> = Git.open(dir).use { git ->
        val cmd = git.pull()
        creds(token)?.let(cmd::setCredentialsProvider)
        val res = cmd.call()
        true to if (res.isSuccessful) "Pulled latest changes." else "Pull finished with conflicts or warnings."
    }

    private fun doPush(dir: File, token: String?): Pair<Boolean, String> = Git.open(dir).use { git ->
        val cmd = git.push()
        creds(token)?.let(cmd::setCredentialsProvider)
        val results = cmd.call().toList()
        val summary = results.joinToString("\n") { it.messages.ifBlank { "pushed" } }.trim()
        true to summary.ifBlank { "Pushed to remote." }
    }

    private fun creds(token: String?): UsernamePasswordCredentialsProvider? =
        token?.takeIf { it.isNotBlank() }?.let { UsernamePasswordCredentialsProvider("x-access-token", it) }

    /** Shell-like tokenizer supporting single and double quoted strings. */
    internal fun tokenizeArgs(line: String): List<String> {
        val out = mutableListOf<String>()
        val cur = StringBuilder()
        var quote: Char? = null
        var i = 0
        while (i < line.length) {
            val ch = line[i]
            when {
                quote != null -> {
                    if (ch == quote) quote = null else cur.append(ch)
                }
                ch == '"' || ch == '\'' -> quote = ch
                ch.isWhitespace() -> {
                    if (cur.isNotEmpty()) {
                        out += cur.toString()
                        cur.setLength(0)
                    }
                }
                else -> cur.append(ch)
            }
            i++
        }
        if (cur.isNotEmpty()) out += cur.toString()
        return out
    }
}
