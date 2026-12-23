package io.github.mrjones123.geto.llm

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class DevicesTest {
    @Test
    fun noRegisteredDevicesIsCpuOnly() {
        assertThat(deviceOptions(emptyList())).containsExactly("CPU").inOrder()
    }

    @Test
    fun cpuOnlyChipOffersNoHybrid() {
        assertThat(deviceOptions(listOf("CPU"))).containsExactly("CPU").inOrder()
    }

    @Test
    fun anOffloadDeviceAddsHybridBeforeItsName() {
        assertThat(deviceOptions(listOf("CPU", "GPUOpenCL")))
            .containsExactly("CPU", "Hybrid", "GPUOpenCL").inOrder()
    }

    @Test
    fun theRegisteredNamesKeepTheirOrder() {
        assertThat(deviceOptions(listOf("CPU", "GPUOpenCL", "HTP0")))
            .containsExactly("CPU", "Hybrid", "GPUOpenCL", "HTP0").inOrder()
    }

    @Test
    fun duplicatesAreDropped() {
        assertThat(deviceOptions(listOf("CPU", "HTP0", "HTP0", "CPU", "HTP0")))
            .containsExactly("CPU", "Hybrid", "HTP0").inOrder()
    }

    @Test
    fun cpuIsFirstEvenWhenRegisteredLast() {
        assertThat(deviceOptions(listOf("HTP0", "CPU")))
            .containsExactly("CPU", "Hybrid", "HTP0").inOrder()
    }
}
