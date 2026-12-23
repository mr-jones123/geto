package io.github.mrjones123.geto.llm

/** Everything on the CPU: the target and any attached draft. */
const val DEVICE_CPU = "CPU"

/** No pinned device: llama.cpp's scheduler splits each tensor between the offload backend and the CPU. */
const val DEVICE_HYBRID = "Hybrid"

/** The device choices for the chip: CPU first, then Hybrid when the chip has offload devices, then the registered ggml device names. */
fun deviceOptions(registered: List<String>): List<String> {
    val names = registered.map { it.trim() }.filter { it.isNotEmpty() }
    val options = mutableListOf(DEVICE_CPU)
    if (names.any { it != DEVICE_CPU }) options += DEVICE_HYBRID
    for (name in names) if (name !in options) options += name
    return options
}
