package io.github.mrjones123.geto.llm

/** A JVM stand-in for the device readings. */
class RouteConditionsFake(var current: RouteConditions = RouteConditions()) : PressureSource {
    override fun read(): RouteConditions = current
}
