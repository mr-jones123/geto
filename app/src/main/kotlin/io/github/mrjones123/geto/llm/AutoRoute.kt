package io.github.mrjones123.geto.llm

/** The persisted selection that lets Geto choose the backend itself. */
const val AUTO = "Auto"

/** Backends Auto never picks on its own: Hybrid crashed on the SM8850 and is slow; GPUOpenCL is risky on a cold cache. */
private val AUTO_AVOIDED = setOf(DEVICE_HYBRID, "GPUOpenCL")

/** CPU thermal zone temperature, in degrees, at which Auto stops starting turns. */
const val THERMAL_PAUSE_C = 95.0

/** CPU thermal zone temperature Auto must fall back under before it resumes. */
const val THERMAL_RESUME_C = 85.0

/** Available memory below which Auto pauses turns; a 3B model on CPU needs about 3.3 GB resident. */
const val MEMORY_PAUSE_BYTES = 2_500L * 1024 * 1024

const val MEMORY_RESUME_BYTES = 3_500L * 1024 * 1024

/** Available memory below which Auto drops the speculative draft before it pauses turns. */
const val MEMORY_NO_DRAFT_BYTES = 3_000L * 1024 * 1024

/** The device facts Auto looks at. Null means this device does not report the fact. */
data class RouteConditions(
    val thermalC: Double? = null,
    val availableBytes: Long? = null,
    val totalBytes: Long? = null,
    val thermalStatus: Int = 0,
    val lowMemory: Boolean = false,

)

/** What Auto wants right now: which backend, whether the model has to be reloaded, and whether a turn may start. */
data class RouteDecision(
    val device: String,
    val draft: Boolean,
    val paused: Boolean = false,
    val note: String? = null,
)

private fun hot(temp: Double?, wasPaused: Boolean): Boolean {
    val limit = if (wasPaused) THERMAL_RESUME_C else THERMAL_PAUSE_C
    return temp != null && temp >= limit
}

private fun RouteConditions.low(limit: Long): Boolean {
    val threshold = totalBytes?.let { minOf(limit, it / 10 * (limit / 1024) / (MEMORY_PAUSE_BYTES / 1024)) } ?: limit
    return lowMemory || (availableBytes != null && availableBytes < threshold)
}

fun pressurePaused(conditions: RouteConditions, wasPaused: Boolean): Boolean {
    val statusLimit = if (wasPaused) 2 else 3 // Android MODERATE / SEVERE
    return conditions.thermalStatus >= statusLimit || hot(conditions.thermalC, wasPaused) ||
        conditions.low(if (wasPaused) MEMORY_RESUME_BYTES else MEMORY_PAUSE_BYTES)
}

/** The backend Auto prefers: HTP0, else the first registered device that is not avoided, else the CPU. */
fun preferredDevice(registered: List<String>): String {
    val available = deviceOptions(registered)
    if ("HTP0" in available) return "HTP0"
    return available.firstOrNull { it != DEVICE_CPU && it !in AUTO_AVOIDED } ?: DEVICE_CPU
}

private fun pauseNote(conditions: RouteConditions): String {
    val reasons = listOfNotNull(
        "thermal pressure".takeIf { conditions.thermalStatus >= 2 },
        conditions.thermalC?.takeIf { it >= THERMAL_RESUME_C }?.let { "%.0f C".format(it) },
        conditions.availableBytes?.takeIf { conditions.low(MEMORY_RESUME_BYTES) }?.let { "%d MB free".format(it / (1024 * 1024)) },
    )
    return if (reasons.isEmpty()) "Paused until conditions recover" else "Paused (${reasons.joinToString(", ")}) until conditions recover"
}

/**
 * The Auto policy. Never picks Hybrid or a risky OpenCL; prefers the NPU (HTP0), then any other
 * registered device that is not avoided, then the CPU. Lower available memory drops the draft
 * before it pauses turns, and a paused state keeps the loaded device (no reload while under
 * pressure) so recovery only reloads back to the full plan.
 */
fun autoRoute(
    registered: List<String>,
    conditions: RouteConditions,
    wasPaused: Boolean = false,
    draftAttached: Boolean = false,
    currentDevice: String? = null,
): RouteDecision {
    val paused = pressurePaused(conditions, wasPaused)
    val pick = if (conditions.thermalStatus >= 2) DEVICE_CPU else preferredDevice(registered)
    return when {
        paused -> RouteDecision(
            device = currentDevice ?: DEVICE_CPU,
            draft = false,
            paused = true,
            note = pauseNote(conditions),
        )
        else -> RouteDecision(device = pick, draft = draftAllowed(draftAttached, pick, conditions.availableBytes))
    }
}

private fun draftAllowed(draftAttached: Boolean, device: String, mem: Long?): Boolean {
    if (!draftAttached || device == DEVICE_CPU) return false
    return mem == null || mem >= MEMORY_NO_DRAFT_BYTES
}
