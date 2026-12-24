package io.github.mrjones123.geto.llm

import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class DevicePressureTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val context: android.content.Context
        get() = org.robolectric.RuntimeEnvironment.getApplication()

    private fun zone(name: String, type: String, temp: String) {
        val dir = tmp.newFolder(name)
        File(dir, "type").writeText(type + "\n")
        File(dir, "temp").writeText(temp + "\n")
    }

    @Test
    fun `reads the hottest cpu zone in degrees and ignores the battery`() {
        zone("cooling_device0", "battery", "45000")
        zone("cpu-0-4-1", "cpu-0-4-1", "52000")
        zone("cpu-1-0-1", "cpu-1-0-1", "88000")
        zone("nsphvx-1", "npu", "105000")
        val pressure = DevicePressure(context, tmp.root)
        assertThat(pressure.read().thermalC).isWithin(0.01).of(88.0)
    }

    @Test
    fun `supports zones reported in degrees`() {
        zone("cpu-0", "cpu", "99")
        val pressure = DevicePressure(context, tmp.root)
        assertThat(pressure.read().thermalC).isWithin(0.01).of(99.0)
    }

    @Test
    fun `missing zones read as unknown`() {
        val pressure = DevicePressure(context, File(tmp.root, "none"))
        assertThat(pressure.read().thermalC).isNull()
    }
}
