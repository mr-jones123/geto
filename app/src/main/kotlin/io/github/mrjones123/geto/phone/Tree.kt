package io.github.mrjones123.geto.phone

/** One accessibility node on a screen, in screen pixels. */
data class UiNode(
    val id: Int,
    val role: String,
    val text: String = "",
    val desc: String = "",
    val bounds: List<Int>,
    val clickable: Boolean = false,
    val longClickable: Boolean = false,
    val scrollable: Boolean = false,
    val editable: Boolean = false,
    val enabled: Boolean = true,
    val focused: Boolean = false,
    val viewId: String = "",
)

/** One observation: the app package, screen size and nodes in document order. */
data class Screen(val app: String, val w: Int, val h: Int, val nodes: List<UiNode>)

/** A kept node with its renumbered candidate id. */
data class Candidate(val id: Int, val node: UiNode)

/** The state JSON, the choice options and the candidates they refer to. */
data class Serialized(
    val stateJson: String,
    val options: List<Pair<String, String>>,
    val candidates: List<Candidate>,
)
