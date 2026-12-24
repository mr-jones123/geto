package io.github.mrjones123.geto.phone

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TreeSerializerTest {
    private fun node(
        id: Int = 0,
        role: String = "Button",
        text: String = "",
        desc: String = "",
        bounds: List<Int> = listOf(10, 10, 50, 50),
        clickable: Boolean = false,
        longClickable: Boolean = false,
        scrollable: Boolean = false,
        editable: Boolean = false,
        enabled: Boolean = true,
        focused: Boolean = false,
        viewId: String = "",
    ) = UiNode(id, role, text, desc, bounds, clickable, longClickable, scrollable, editable, enabled, focused, viewId)

    private val screen = Screen("com.app", 100, 200, emptyList())

    @Test
    fun dropsOffScreenZeroAreaDisabledAndBlankNodes() {
        val nodes = listOf(
            node(id = 1, bounds = listOf(10, 10, 50, 50), text = "keep"),
            node(id = 2, bounds = listOf(-30, 10, -5, 50), text = "left"),
            node(id = 3, bounds = listOf(110, 10, 150, 50), text = "right"),
            node(id = 4, bounds = listOf(10, -30, 50, -5), text = "top"),
            node(id = 5, bounds = listOf(10, 210, 50, 250), text = "bottom"),
            node(id = 6, bounds = listOf(10, 10, 10, 50), text = "zero"),
            node(id = 7, bounds = listOf(10, 10, 50, 50), text = "disabled", enabled = false),
            node(id = 8, bounds = listOf(10, 10, 50, 50)),
            node(id = 9, bounds = listOf(10, 10, 50, 50), clickable = true),
            node(id = 10, bounds = listOf(10, -10, 50, 50), text = "partial"),
        )
        val kept = TreeSerializer.serialize(Screen("com.app", 100, 200, nodes)).candidates.map { it.node.id }
        assertEquals(listOf(1, 9, 10), kept)
    }

    @Test
    fun dropsExactDuplicatesKeepingTheFirst() {
        val first = node(id = 1, text = "Save", clickable = true)
        val copy = node(id = 2, text = "Save", clickable = true)
        val other = node(id = 3, text = "Save", bounds = listOf(11, 10, 50, 50), clickable = true)
        val kept = TreeSerializer.serialize(Screen("com.app", 100, 200, listOf(first, copy, other)))
        assertEquals(listOf(1, 3), kept.candidates.map { it.node.id })
    }

    @Test
    fun capsAt80InteractiveFirstThenDocumentOrder() {
        val nodes = (0 until 100).map { i ->
            node(id = 1000 + i, text = "n$i", clickable = i % 10 == 5)
        }
        val result = TreeSerializer.serialize(Screen("com.app", 100, 200, nodes))
        assertEquals(80, result.candidates.size)
        assertEquals((0 until 80).toList(), result.candidates.map { it.id })
        val originalIds = result.candidates.map { it.node.id }
        assertEquals((1000 until 1100).filter { (it - 1000) % 10 == 5 }.toList(), originalIds.filter { (it - 1000) % 10 == 5 })
        assertEquals(originalIds.sorted(), originalIds)
        assertTrue(originalIds.contains(1085))
        assertTrue(originalIds.contains(1095))
        assertFalse(originalIds.contains(1099))
    }

    @Test
    fun buildsTapAndHoldDescriptions() {
        val offered = node(id = 1, text = "  Save  ", desc = "Save button", clickable = true, bounds = listOf(1, 2, 3, 4))
        val holdable = node(id = 2, role = "ImageView", longClickable = true, bounds = listOf(5, 6, 7, 8))
        val plain = node(id = 3, text = "Plain", clickable = true, bounds = listOf(9, 10, 11, 12))
        val options = TreeSerializer.serialize(Screen("com.app", 100, 200, listOf(offered, holdable, plain))).options
        assertEquals("tap:0" to "tap Button \"Save button\" at 1,2,3,4", options[0])
        assertEquals("tap:1" to "tap ImageView at 5,6,7,8", options[1])
        assertEquals("hold:1" to "long press ImageView at 5,6,7,8", options[2])
        assertEquals("tap:2" to "tap Button \"Plain\" at 9,10,11,12", options[3])
        assertFalse(options.any { it.first == "hold:0" })
        assertFalse(options.any { it.first == "hold:2" })
    }

    @Test
    fun labelIsTheLongerTrimmedTextOrDesc() {
        val byText = node(id = 1, text = "Longer text", desc = "Short", clickable = true)
        val byDesc = node(id = 2, text = "Short", desc = "Longer desc", clickable = true)
        val options = TreeSerializer.serialize(Screen("com.app", 100, 200, listOf(byText, byDesc))).options
        assertTrue(options[0].second.contains("\"Longer text\""))
        assertTrue(options[1].second.contains("\"Longer desc\""))
    }

    @Test
    fun nonInteractiveNodesStayInStateAndGetTapOptions() {
        val static = node(id = 1, role = "TextView", text = "Header", clickable = false, bounds = listOf(1, 2, 3, 4))
        val button = node(id = 2, role = "Button", text = "Go", clickable = true, bounds = listOf(5, 6, 7, 8))
        val result = TreeSerializer.serialize(Screen("com.app", 100, 200, listOf(static, button)))
        assertEquals(2, result.candidates.size)
        assertTrue(result.stateJson.contains("\"text\":\"Header\""))
        assertTrue(result.options.any { it.first == "tap:1" })
        assertTrue(result.options.any { it.first == "tap:0" })
    }

    @Test
    fun globalOptionsComeLastInFixedOrder() {
        val options = TreeSerializer.serialize(screen).options
        assertEquals(
            listOf(
                "scroll:down" to "scroll the screen down",
                "scroll:up" to "scroll the screen up",
                "scroll:left" to "scroll the screen left",
                "scroll:right" to "scroll the screen right",
                "back" to "go back to the previous screen",
                "home" to "go to the home screen",
                "wait" to "wait for the screen to change",
                "done" to "the task is already complete",
            ),
            options,
        )
    }

    @Test
    fun stateJsonHasFixedKeysAndRenumberedIds() {
        val input = Screen("com.x", 10, 20, listOf(node(id = 42, text = "Go", clickable = true, bounds = listOf(1, 2, 3, 4))))
        val result = TreeSerializer.serialize(input)
        assertEquals(
            "{\"app\":\"com.x\",\"w\":10,\"h\":20,\"nodes\":[" +
                "{\"id\":0,\"role\":\"Button\",\"text\":\"Go\",\"desc\":\"\",\"b\":[1,2,3,4]," +
                "\"clickable\":true,\"longClickable\":false,\"scrollable\":false,\"editable\":false,\"focused\":false}]}",
            result.stateJson,
        )
        assertEquals(0, result.candidates.single().id)
    }

    @Test
    fun stateJsonKeyOrderHoldsForEmptyAndMultiNodeScreens() {
        val empty = TreeSerializer.serialize(screen).stateJson
        assertEquals(
            listOf("app", "w", "h", "nodes"),
            Json.parseToJsonElement(empty).jsonObject.keys.toList(),
        )
        val two = TreeSerializer.serialize(
            Screen("a", 100, 200, listOf(node(id = 1, text = "a"), node(id = 2, text = "b"))),
        ).stateJson
        val node = Json.parseToJsonElement(two).jsonObject["nodes"]!!.let {
            (it as kotlinx.serialization.json.JsonArray).first().jsonObject
        }
        assertEquals(
            listOf("id", "role", "text", "desc", "b", "clickable", "longClickable", "scrollable", "editable", "focused"),
            node.keys.toList(),
        )
    }


    @Test
    fun viewIdLabelsBlankNodesAndDisambiguatesOptions() {
        val blank = node(id = 1, role = "ImageView", bounds = listOf(1, 2, 3, 4), clickable = true, viewId = "fab")
        val labeled = node(id = 2, text = "Save", bounds = listOf(5, 6, 7, 8), clickable = true, viewId = "save_btn")
        val result = TreeSerializer.serialize(Screen("com.app", 100, 200, listOf(blank, labeled)))
        assertEquals("tap:0" to "tap ImageView id:fab at 1,2,3,4", result.options[0])
        assertEquals("tap:1" to "tap Button \"Save\" id:save_btn at 5,6,7,8", result.options[1])
        assertTrue(result.stateJson.contains("\"id\":0,\"role\":\"ImageView\",\"text\":\"\",\"desc\":\"\",\"viewId\":\"fab\""))
    }

    @Test
    fun clipsLongTextAndCollapsesWhitespace() {
        val long = "Line one\n\n\t" + "word ".repeat(40)
        val input = node(id = 1, text = long, bounds = listOf(1, 2, 3, 4), clickable = true)
        val result = TreeSerializer.serialize(Screen("com.app", 100, 200, listOf(input)))
        val option = result.options[0].second
        val shown = option.substringAfter('"').substringBefore('"')
        assertEquals(80, shown.length)
        assertTrue(shown.endsWith("..."))
        assertTrue(option.contains("at 1,2,3,4"))
        assertTrue(result.stateJson.contains("\"text\":\"${shown}\""))
    }

    @Test
    fun serializeIsDeterministic() {
        val nodes = (0 until 10).map { i ->
            node(id = i, text = "t$i", longClickable = i % 2 == 0, bounds = listOf(1, 1, 10 + i, 10 + i))
        }
        val input = Screen("com.app", 100, 200, nodes)
        assertEquals(TreeSerializer.serialize(input), TreeSerializer.serialize(input))
    }

    // Exhaustive prune domain: 6 bounds placements x 2 interactive flags x 3 label states = 36 states.
    @Test
    fun exhaustivePrune36States() {
        val placements = listOf(
            listOf(10, 10, 50, 50) to true,
            listOf(-30, 10, -5, 50) to false,
            listOf(110, 10, 150, 50) to false,
            listOf(10, -30, 50, -5) to false,
            listOf(10, 210, 50, 250) to false,
            listOf(10, 10, 10, 50) to false,
        )
        val labels = listOf(Triple("", "", false), Triple("Save", "", true), Triple("", "Close", true))
        var states = 0
        for ((bounds, onScreen) in placements) {
            for (interactive in listOf(false, true)) {
                for ((text, desc, labeled) in labels) {
                    states++
                    val candidate = node(bounds = bounds, text = text, desc = desc, clickable = interactive)
                    val kept = TreeSerializer.serialize(Screen("com.app", 100, 200, listOf(candidate))).candidates
                    assertEquals(onScreen && (interactive || labeled), kept.isNotEmpty())
                }
            }
        }
        assertEquals(36, states)
    }
}
