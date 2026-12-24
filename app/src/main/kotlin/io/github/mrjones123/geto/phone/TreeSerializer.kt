package io.github.mrjones123.geto.phone

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject

/** Turns one screen into the d1 state JSON and the choice options, deterministically. */
object TreeSerializer {
    private const val MAX_CANDIDATES = 80
    private const val MAX_TEXT = 80
    private val SPACES = Regex("\\s+")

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

    private fun clip(value: String): String {
        val flat = value.trim().replace(SPACES, " ")
        return if (flat.length <= MAX_TEXT) flat else flat.take(MAX_TEXT - 3) + "..."
    }

    private fun label(node: UiNode): String {
        val text = clip(node.text)
        val desc = clip(node.desc)
        return if (text.length > desc.length) text else desc
    }

    private fun details(node: UiNode): String {
        val name = label(node)
        val id = node.viewId.trim().takeIf { it.isNotEmpty() }?.let { " id:${clip(it)}" } ?: ""
        return when {
            name.isNotEmpty() -> "${node.role} \"$name\"$id"
            id.isNotEmpty() -> "${node.role}$id"
            else -> node.role
        }
    }

    private fun candidateOptions(candidate: Candidate): List<Pair<String, String>> {
        val node = candidate.node
        val bounds = node.bounds.joinToString(",")
        val what = details(node)
        val options = mutableListOf("tap:${candidate.id}" to "tap $what at $bounds")
        if (node.longClickable) options += "hold:${candidate.id}" to "long press $what at $bounds"
        return options
    }

    private fun nodeJson(candidate: Candidate) = buildJsonObject {
        val node = candidate.node
        put("id", JsonPrimitive(candidate.id))
        put("role", JsonPrimitive(node.role))
        put("text", JsonPrimitive(clip(node.text)))
        put("desc", JsonPrimitive(clip(node.desc)))
        if (node.viewId.isNotBlank()) put("viewId", JsonPrimitive(clip(node.viewId)))
        put("b", buildJsonArray { for (v in node.bounds) add(JsonPrimitive(v)) })
        put("clickable", JsonPrimitive(node.clickable))
        put("longClickable", JsonPrimitive(node.longClickable))
        put("scrollable", JsonPrimitive(node.scrollable))
        put("editable", JsonPrimitive(node.editable))
        put("focused", JsonPrimitive(node.focused))
    }
}
