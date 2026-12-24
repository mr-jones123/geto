package io.github.mrjones123.geto.llm

import android.app.ActivityManager
import android.content.Context
import java.io.File

/** What Auto reads from the device: thermal and memory readings, each nullable when unavailable. */
fun interface PressureSource {
    fun read(): RouteConditions
}

class DevicePressure(
    context: Context,
    private val thermalRoot: File? = null,
) : PressureSource {
    private val power = context.getSystemService(android.os.PowerManager::class.java)
    private val activity = context.getSystemService(ActivityManager::class.java)

    override fun read(): RouteConditions {
        val info = ActivityManager.MemoryInfo()
        activity?.getMemoryInfo(info)
        return RouteConditions(
            thermalStatus = power?.currentThermalStatus ?: 0,
            thermalC = thermalRoot?.let(::temperature),
            availableBytes = info.availMem.takeIf { info.totalMem > 0 },
            totalBytes = info.totalMem.takeIf { it > 0 },
            lowMemory = info.lowMemory,
        )
    }

    private fun temperature(root: File): Double? = root.listFiles().orEmpty().mapNotNull { zone ->
        runCatching {
            if (!File(zone, "type").readText().startsWith("cpu")) return@mapNotNull null
            val raw = File(zone, "temp").readText().trim().toDouble()
            if (raw > 1000) raw / 1000 else raw
        }.getOrNull()
    }.maxOrNull()
}
