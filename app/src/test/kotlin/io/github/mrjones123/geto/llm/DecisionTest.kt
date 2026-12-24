package io.github.mrjones123.geto.llm

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test

class DecisionTest {
    @Test
    fun choiceQuestionKeepsOptionOrder() {
        val json = Decision.choice(
            "next",
            "Instruction: open settings",
            listOf("tap:0" to "tap Button at 1,2,3,4", "back" to "go back"),
        )
        val question = Json.parseToJsonElement(json).jsonObject["next"]!!.jsonObject
        assertEquals("choice", question["type"]!!.jsonPrimitive.content)
        assertEquals("Instruction: open settings", question["instructions"]!!.jsonPrimitive.content)
        val criteria = question["criteria"]!!.jsonObject
        assertEquals(listOf("tap:0", "back"), criteria.keys.toList())
        assertEquals("tap Button at 1,2,3,4", criteria["tap:0"]!!.jsonPrimitive.content)
    }

    @Test
    fun noulQuestionHasInstructionsAndType() {
        val json = Decision.noul("check", "Is the screen loaded?")
        val question = Json.parseToJsonElement(json).jsonObject["check"]!!.jsonObject
        assertEquals("noul", question["type"]!!.jsonPrimitive.content)
        assertEquals("Is the screen loaded?", question["instructions"]!!.jsonPrimitive.content)
    }

    @Test
    fun parseChoiceAnswer() {
        val raw = """{"next":{"type":"choice","choice":"tap:1","confidence":0.625,"probabilities":{"tap:1":0.625,"back":0.375},"promptTokens":321,"prefillMs":45.25}}"""
        val answer = Decision.parseAnswer(raw, "next")
        assertEquals("choice", answer.type)
        assertEquals("tap:1", answer.choice)
        assertEquals(0.625, answer.confidence, 0.00001)
        assertEquals(0.625, answer.probabilities["tap:1"]!!, 0.00001)
        assertEquals(0.375, answer.probabilities["back"]!!, 0.00001)
        assertEquals(321, answer.promptTokens)
        assertEquals(45.25, answer.prefillMs, 0.00001)
    }

    @Test
    fun parseNoulAnswer() {
        val raw = """{"q":{"type":"noul","noul":0.93,"promptTokens":12,"prefillMs":1.5}}"""
        val answer = Decision.parseAnswer(raw, "q")
        assertEquals("noul", answer.type)
        assertEquals(0.93, answer.noul!!, 0.00001)
        assertEquals(12, answer.promptTokens)
        assertEquals(1.5, answer.prefillMs, 0.00001)
    }

    @Test(expected = IllegalArgumentException::class)
    fun parseMissingQuestionFails() {
        Decision.parseAnswer("{}", "next")
    }
}
