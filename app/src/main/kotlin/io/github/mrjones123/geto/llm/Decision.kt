package io.github.mrjones123.geto.llm

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** One answer of a decision model: a choice with its probabilities, or a no/yes probability. */
data class DecisionAnswer(
    val type: String,
    val choice: String?,
    val confidence: Double,
    val probabilities: Map<String, Double>,
    val noul: Double?,
    val promptTokens: Int = 0,
    val prefillMs: Double = 0.0,
)

/** The questions JSON nativeDecide takes and the answers JSON it returns. */
object Decision {
    /** One choice question: criteria keys keep the given order, which the model sees as A, B, ... */
    fun choice(name: String, instructions: String, options: List<Pair<String, String>>): String =
        buildJsonObject {
            put(name, buildJsonObject {
                put("type", JsonPrimitive("choice"))
                put("instructions", JsonPrimitive(instructions))
                put("criteria", buildJsonObject {
                    for ((key, description) in options) put(key, JsonPrimitive(description))
                })
            })
        }.toString()

    fun noul(name: String, instructions: String): String =
        buildJsonObject {
            put(name, buildJsonObject {
                put("type", JsonPrimitive("noul"))
                put("instructions", JsonPrimitive(instructions))
            })
        }.toString()

    fun parseAnswer(json: String, name: String): DecisionAnswer {
        val value = Json.parseToJsonElement(json).jsonObject[name]?.jsonObject
            ?: throw IllegalArgumentException("no answer for question \"$name\" in $json")
        val type = value["type"]?.jsonPrimitive?.content ?: ""
        val choice = value["choice"]?.jsonPrimitive?.content
        val confidence = value["confidence"]?.jsonPrimitive?.doubleOrNull ?: 0.0
        val probabilities = value["probabilities"]?.jsonObject?.entries?.associate { (k, v) ->
            k to (v.jsonPrimitive.doubleOrNull ?: 0.0)
        } ?: emptyMap()
        val noul = value["noul"]?.jsonPrimitive?.doubleOrNull
        val promptTokens = value["promptTokens"]?.jsonPrimitive?.intOrNull ?: 0
        val prefillMs = value["prefillMs"]?.jsonPrimitive?.doubleOrNull ?: 0.0
        return DecisionAnswer(type, choice, confidence, probabilities, noul, promptTokens, prefillMs)
    }
}
