package io.github.mrjones123.geto.phone

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject

/** Turns one screen into the d1 state JSON and the choice options, deterministically. */
object TreeSerializer {
    private const val MAX_CANDIDATES = 80

    private val GLOBALS = listOf(
        "scroll:down" to "scroll the screen down",
        "scroll:up" to "scroll the screen up",
        "scroll:left" to "scroll the screen left",
        "scroll:right" to "scroll the screen right",
        "back" to "go back to the previous screen",
        "home" to "go to the home screen",
        "wait" to "wait for the screen to change",
        "done" to "the task is already complete",
    )

    fun serialize(screen: Screen): Serialized {
        val kept = cap(screen.nodes.filter { keep(screen, it) }.distinctBy { identity(it) })
        val candidates = kept.mapIndexed { index, node -> Candidate(index, node) }
        val options = candidates.flatMap { candidateOptions(it) } + GLOBALS
        val stateJson = buildJsonObject {
            put("app", JsonPrimitive(screen.app))
            put("w", JsonPrimitive(screen.w))
            put("h", JsonPrimitive(screen.h))
            put("nodes", buildJsonArray {
                for (candidate in candidates) add(nodeJson(candidate))
            })
        }.toString()
        return Serialized(stateJson, options, candidates)
    }

    private fun interactive(node: UiNode): Boolean =
        node.clickable || node.longClickable || node.scrollable || node.editable

    private fun keep(screen: Screen, node: UiNode): Boolean {
        if (node.bounds.size != 4) return false
        val (left, top, right, bottom) = node.bounds
        if (right <= left || bottom <= top) return false
        if (right <= 0 || left >= screen.w || bottom <= 0 || top >= screen.h) return false
        if (!node.enabled) return false
        if (node.text.isBlank() && node.desc.isBlank() && !interactive(node)) return false
        return true
    }

    private fun identity(node: UiNode): List<Any> = listOf(
        node.bounds, node.role, node.text, node.desc,
        node.clickable, node.longClickable, node.scrollable, node.editable, node.focused,
    )

    private fun cap(nodes: List<UiNode>): List<UiNode> {
        if (nodes.size <= MAX_CANDIDATES) return nodes
        val picked = nodes.indices.filter { interactive(nodes[it]) }.take(MAX_CANDIDATES) +
            nodes.indices.filter { !interactive(nodes[it]) }
        return picked.take(MAX_CANDIDATES).sorted().map { nodes[it] }
    }

    private fun label(node: UiNode): String {
        val text = node.text.trim()
        val desc = node.desc.trim()
        return if (text.length > desc.length) text else desc
    }

    private fun candidateOptions(candidate: Candidate): List<Pair<String, String>> {
        val node = candidate.node
        val bounds = node.bounds.joinToString(",")
        val name = label(node)
        val what = if (name.isBlank()) node.role else "${node.role} \"$name\""
        val options = mutableListOf("tap:${candidate.id}" to "tap $what at $bounds")
        if (node.longClickable) options += "hold:${candidate.id}" to "long press $what at $bounds"
        return options
    }

    private fun nodeJson(candidate: Candidate) = buildJsonObject {
        val node = candidate.node
        put("id", JsonPrimitive(candidate.id))
        put("role", JsonPrimitive(node.role))
        put("text", JsonPrimitive(node.text))
        put("desc", JsonPrimitive(node.desc))
        put("b", buildJsonArray { for (v in node.bounds) add(JsonPrimitive(v)) })
        put("clickable", JsonPrimitive(node.clickable))
        put("longClickable", JsonPrimitive(node.longClickable))
        put("scrollable", JsonPrimitive(node.scrollable))
        put("editable", JsonPrimitive(node.editable))
        put("focused", JsonPrimitive(node.focused))
    }
}
