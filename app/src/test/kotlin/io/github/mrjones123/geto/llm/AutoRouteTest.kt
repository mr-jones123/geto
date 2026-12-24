package io.github.mrjones123.geto.llm

import com.google.common.truth.Truth.assertThat
import org.junit.Test

private const val GB = 1024L * 1024 * 1024

class AutoRouteTest {
    @Test
    fun `prefers HTP0 when registered`() {
        assertThat(autoRoute(listOf("CPU", "GPUOpenCL", "HTP0"), RouteConditions()).device).isEqualTo("HTP0")
    }

    @Test
    fun `never picks Hybrid or a risky OpenCL on its own`() {
        assertThat(autoRoute(listOf("CPU", "GPUOpenCL"), RouteConditions()).device).isEqualTo("CPU")
        assertThat(autoRoute(listOf("CPU", "Hybrid"), RouteConditions()).device).isEqualTo("CPU")
        assertThat(autoRoute(listOf("CPU", "GPUOpenCL", "Hybrid"), RouteConditions()).device).isEqualTo("CPU")
    }

    @Test
    fun `falls back to CPU with no devices`() {
        assertThat(autoRoute(emptyList(), RouteConditions()).device).isEqualTo("CPU")
    }

    @Test
    fun `another safe registered device beats CPU when there is no HTP0`() {
        assertThat(autoRoute(listOf("CPU", "GPUOpenCL", "Vulkan1"), RouteConditions()).device).isEqualTo("Vulkan1")
    }

    @Test
    fun `draft follows an accelerator but not the CPU`() {
        assertThat(autoRoute(listOf("CPU", "HTP0"), RouteConditions(), draftAttached = true).draft).isTrue()
        assertThat(autoRoute(listOf("CPU"), RouteConditions(), draftAttached = true).draft).isFalse()
        assertThat(autoRoute(listOf("CPU", "HTP0"), RouteConditions(), draftAttached = false).draft).isFalse()
    }

    @Test
    fun `moderate memory drops the draft before pausing`() {
        val decision = autoRoute(
            listOf("CPU", "HTP0"),
            RouteConditions(availableBytes = (MEMORY_NO_DRAFT_BYTES - 100 * 1024 * 1024)),
            draftAttached = true,
        )
        assertThat(decision.paused).isFalse()
        assertThat(decision.device).isEqualTo("HTP0")
        assertThat(decision.draft).isFalse()
    }

    @Test
    fun `critical thermal and memory pause Auto`() {
        assertThat(autoRoute(listOf("CPU", "HTP0"), RouteConditions(thermalC = THERMAL_PAUSE_C)).paused).isTrue()
        assertThat(autoRoute(listOf("CPU", "HTP0"), RouteConditions(availableBytes = MEMORY_PAUSE_BYTES - 1)).paused).isTrue()
        assertThat(autoRoute(listOf("CPU", "HTP0"), RouteConditions(thermalC = 40.0, availableBytes = 6 * GB)).paused).isFalse()
    }

    @Test
    fun `pause recovers only below the resume thresholds`() {
        assertThat(pressurePaused(RouteConditions(thermalC = THERMAL_PAUSE_C), wasPaused = false)).isTrue()
        assertThat(pressurePaused(RouteConditions(thermalC = THERMAL_PAUSE_C), wasPaused = true)).isTrue()
        assertThat(pressurePaused(RouteConditions(thermalC = THERMAL_RESUME_C - 0.5), wasPaused = true)).isFalse()
        assertThat(
            pressurePaused(RouteConditions(availableBytes = MEMORY_PAUSE_BYTES + 10), wasPaused = true),
        ).isTrue()
        assertThat(
            pressurePaused(RouteConditions(availableBytes = MEMORY_RESUME_BYTES), wasPaused = true),
        ).isFalse()
    }

    @Test
    fun `a paused route keeps the loaded device and drops the draft without reloading`() {
        val paused = autoRoute(
            listOf("CPU", "HTP0"),
            RouteConditions(thermalC = 100.0),
            draftAttached = true,
            currentDevice = "HTP0",
        )
        assertThat(paused.device).isEqualTo("HTP0")
        assertThat(paused.draft).isFalse()
        assertThat(paused.note).contains("Paused")
        val recovered = autoRoute(listOf("CPU", "HTP0"), RouteConditions(thermalC = 60.0), wasPaused = true, draftAttached = true)
        assertThat(recovered.paused).isFalse()
        assertThat(recovered.device).isEqualTo("HTP0")
        assertThat(recovered.draft).isTrue()
    }

    @Test
    fun `Android thermal levels shift from Hexagon to CPU then pause until cool`() {
        val devices = listOf("CPU", "HTP0")
        for (level in 0..6) for (paused in listOf(true, false)) {
            val route = autoRoute(devices, RouteConditions(thermalStatus = level), paused)
            assertThat(route.paused).isEqualTo(level >= 3 || (paused && level == 2))
            if (!route.paused) assertThat(route.device).isEqualTo(if (level < 2) "HTP0" else "CPU")
        }
    }
}
