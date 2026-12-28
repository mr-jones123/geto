package io.github.mrjones123.geto.ui

import android.app.Application
import com.google.common.truth.Truth.assertThat
import io.github.mrjones123.geto.llm.AUTO
import io.github.mrjones123.geto.llm.DeviceFake
import io.github.mrjones123.geto.llm.RouteConditions
import io.github.mrjones123.geto.llm.RouteConditionsFake
import io.github.mrjones123.geto.llm.THERMAL_PAUSE_C
import io.github.mrjones123.geto.llm.THERMAL_RESUME_C
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class AutoRoutingViewModelTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val dispatcher = StandardTestDispatcher()
    private val scope = TestScope(dispatcher)
    private val pressure = RouteConditionsFake(RouteConditions(thermalC = 50.0, availableBytes = 6L * 1024 * 1024 * 1024))
    private lateinit var model: String
    private lateinit var draft: File

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        model = File(tmp.root, "Nanbeige4.3-3B-Q4_K_M.gguf").apply { writeText("x") }.absolutePath
        draft = File(tmp.root, "Nanbeige4.3-3B-Dflash2-Q4_K_M.gguf").apply { writeText("x") }
        prefs().edit().putString("model", model).apply()
    }

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun app(): Application = RuntimeEnvironment.getApplication()

    private fun prefs() = app().getSharedPreferences("geto", 0)

    private fun vm(devices: DeviceFake = DeviceFake()): ChatViewModel =
        ChatViewModel(app(), pressure = pressure, pressureIntervalMs = 60_000L, backend = devices)

    private fun settle() = scope.testScheduler.advanceTimeBy(50)

    /** Lets the once-a-minute pressure check fire and the work it starts finish. */
    private fun tickPressure() {
        scope.testScheduler.advanceTimeBy(60_001)
        scope.testScheduler.advanceTimeBy(50)
    }

    @Test
    fun `a new install starts in Auto, picks HTP0, and keeps Auto out of the raw options`() {
        val devices = DeviceFake()
        val vm = vm(devices)
        settle()
        assertThat(vm.state.value.mode).isEqualTo(AUTO)
        assertThat(vm.state.value.devices).containsExactly("CPU", "Hybrid", "GPUOpenCL", "HTP0").inOrder()
        assertThat(vm.state.value.device).isEqualTo("HTP0")
        assertThat(devices.lastLoad.device).isEqualTo("HTP0")
    }

    @Test
    fun `Auto never chooses Hybrid or OpenCL and falls back to the CPU`() {
        val devices = DeviceFake(listOf("CPU", "GPUOpenCL", "Hybrid"))
        val vm = vm(devices)
        settle()
        assertThat(vm.state.value.mode).isEqualTo(AUTO)
        assertThat(vm.state.value.device).isEqualTo("CPU")
        assertThat(devices.lastLoad.device).isNull()
        assertThat(devices.lastLoad.gpuLayers).isEqualTo(0)
    }

    @Test
    fun `a saved manual choice is respected and the model loads on it`() {
        prefs().edit().putString("mode", "CPU").apply()
        val devices = DeviceFake()
        val vm = vm(devices)
        settle()
        assertThat(vm.state.value.mode).isEqualTo("CPU")
        assertThat(vm.state.value.device).isEqualTo("CPU")
        assertThat(devices.lastLoad.device).isNull()
        // A legacy prefs file that only has the old device key is a saved manual choice too.
        prefs().edit().clear().putString("device", "GPUOpenCL").putString("model", model).apply()
        val legacy = vm(DeviceFake())
        settle()
        assertThat(legacy.state.value.mode).isEqualTo("GPUOpenCL")
        assertThat(legacy.state.value.device).isEqualTo("GPUOpenCL")
    }

    @Test
    fun `selectDevice switches to a manual backend and back to Auto`() {
        val devices = DeviceFake()
        val vm = vm(devices)
        settle()
        vm.selectDevice("CPU")
        settle()
        assertThat(vm.state.value.mode).isEqualTo("CPU")
        assertThat(vm.state.value.device).isEqualTo("CPU")
        assertThat(prefs().getString("mode", null)).isEqualTo("CPU")
        // Manual survives a new ViewModel, the app restarted.
        val restarted = vm(DeviceFake())
        settle()
        assertThat(restarted.state.value.mode).isEqualTo("CPU")
        restarted.selectDevice(AUTO)
        settle()
        assertThat(restarted.state.value.mode).isEqualTo(AUTO)
        assertThat(restarted.state.value.device).isEqualTo("HTP0")
        assertThat(prefs().getString("mode", null)).isEqualTo(AUTO)
    }

    @Test
    fun `an unknown backend is ignored`() {
        val vm = vm()
        settle()
        vm.selectDevice("NotADevice")
        settle()
        assertThat(vm.state.value.mode).isEqualTo(AUTO)
        assertThat(vm.state.value.device).isEqualTo("HTP0")
    }

    @Test
    fun `Auto pauses on critical heat, refuses turns and manual pivots, and recovers with hysteresis`() {
        val devices = DeviceFake()
        val vm = vm(devices)
        settle()
        val loadsBefore = devices.loads.size
        pressure.current = pressure.current.copy(thermalC = THERMAL_PAUSE_C)
        tickPressure()
        assertThat(vm.state.value.paused).isTrue()
        assertThat(vm.state.value.routeNote).contains("Paused")
        assertThat(devices.loads.size).isEqualTo(loadsBefore)
        vm.send("hello")
        settle()
        assertThat(vm.state.value.busy).isFalse()
        assertThat(vm.state.value.messages).isEmpty()
        assertThat(vm.state.value.notice).contains("Paused")
        vm.selectDevice("CPU")
        settle()
        assertThat(vm.state.value.mode).isEqualTo(AUTO)
        // Not hot enough to resume yet: hysteresis holds the pause.
        pressure.current = pressure.current.copy(thermalC = THERMAL_RESUME_C + 1)
        tickPressure()
        assertThat(vm.state.value.paused).isTrue()
        pressure.current = pressure.current.copy(thermalC = THERMAL_RESUME_C - 1)
        tickPressure()
        assertThat(vm.state.value.paused).isFalse()
        assertThat(devices.loads.size).isEqualTo(loadsBefore)
        assertThat(vm.state.value.device).isEqualTo("HTP0")
    }

    @Test
    fun `a pick made while a load runs is taken, not replayed later`() {
        val devices = DeviceFake()
        val vm = vm(devices)
        settle()
        // The user picks CPU; hold the reload open, then try other picks during it.
        val gate = CompletableDeferred<Unit>()
        devices.gate = gate
        vm.selectDevice("CPU")
        settle()
        assertThat(vm.state.value.loadingModel).isTrue()
        vm.selectDevice("HTP0")
        vm.selectDevice(AUTO)
        settle()
        assertThat(vm.state.value.mode).isEqualTo("CPU")
        devices.gate = null
        gate.complete(Unit)
        settle()
        assertThat(devices.loads.size).isEqualTo(2)
        assertThat(vm.state.value.device).isEqualTo("CPU")
        assertThat(devices.loadedDevice).isEqualTo("CPU")
    }

    @Test
    fun `send is refused while a load runs`() {
        val devices = DeviceFake().apply { gate = CompletableDeferred() }
        val vm = vm(devices)
        settle()
        assertThat(vm.state.value.loadingModel).isTrue()
        vm.send("hello")
        settle()
        assertThat(vm.state.value.busy).isFalse()
        assertThat(vm.state.value.messages).isEmpty()
        devices.gate?.complete(Unit)
        settle()
        assertThat(vm.state.value.loadingModel).isFalse()
    }

    @Test
    fun `low memory drops the draft, then pauses`() {
        val devices = DeviceFake(listOf("CPU", "HTP0"))
        val vm = vm(devices)
        settle()
        assertThat(devices.lastLoad.draft).isEqualTo(draft.absolutePath)
        assertThat(vm.state.value.draftName).isEqualTo(draft.name)
        val outOfDraft = 2_800L * 1024 * 1024
        pressure.current = pressure.current.copy(availableBytes = outOfDraft)
        tickPressure()
        assertThat(vm.state.value.paused).isFalse()
        assertThat(vm.state.value.draftName).isNull()
        assertThat(devices.lastLoad.draft).isNull()
        assertThat(devices.lastLoad.device).isEqualTo("HTP0")
        val loadsAtDraftDrop = devices.loads.size
        pressure.current = pressure.current.copy(availableBytes = 2_000L * 1024 * 1024)
        tickPressure()
        assertThat(vm.state.value.paused).isTrue()
        assertThat(devices.loads.size).isEqualTo(loadsAtDraftDrop)
    }

    @Test
    fun `Auto never reloads on pressure and select waits for a manual pick after recovery`() {
        val devices = DeviceFake()
        val vm = vm(devices)
        settle()
        val loadsBefore = devices.loads.size
        pressure.current = pressure.current.copy(thermalC = THERMAL_PAUSE_C)
        tickPressure()
        assertThat(vm.state.value.paused).isTrue()
        assertThat(devices.loads.size).isEqualTo(loadsBefore)
        vm.selectDevice("CPU")
        settle()
        assertThat(vm.state.value.mode).isEqualTo(AUTO)
        pressure.current = pressure.current.copy(thermalC = 50.0)
        tickPressure()
        assertThat(vm.state.value.paused).isFalse()
        assertThat(devices.loads.size).isEqualTo(loadsBefore)
        // Now the user's pick lands, between turns.
        vm.selectDevice("CPU")
        settle()
        assertThat(vm.state.value.mode).isEqualTo("CPU")
        assertThat(devices.loads.size).isEqualTo(loadsBefore + 1)
        assertThat(devices.loadedDevice).isEqualTo("CPU")
    }

    @Test
    fun `heat while a turn runs only records the pause and the turn ends normally`() {
        val devices = DeviceFake()
        val vm = vm(devices)
        settle()
        val loadsBefore = devices.loads.size
        // The monitor never reloads the model: pause and recovery only change the state.
        pressure.current = pressure.current.copy(thermalC = THERMAL_PAUSE_C)
        tickPressure()
        assertThat(vm.state.value.paused).isTrue()
        assertThat(devices.loads.size).isEqualTo(loadsBefore)
        pressure.current = pressure.current.copy(thermalC = 50.0)
        tickPressure()
        assertThat(vm.state.value.paused).isFalse()
        assertThat(devices.loads.size).isEqualTo(loadsBefore)
    }

    @Test
    fun `guards pick and select while a load runs`() {
        val devices = DeviceFake().apply { gate = CompletableDeferred() }
        val vm = vm(devices)
        settle()
        assertThat(vm.state.value.loadingModel).isTrue()
        vm.selectDevice("CPU")
        vm.cycleDevice()
        settle()
        assertThat(vm.state.value.mode).isEqualTo(AUTO)
        assertThat(vm.state.value.device).isEqualTo("HTP0")
        assertThat(devices.loads.size).isEqualTo(1)
        devices.gate?.complete(Unit)
        settle()
        assertThat(vm.state.value.loadingModel).isFalse()
        assertThat(vm.state.value.modelName).isEqualTo(File(model).name)
    }

    @Test
    fun `a failed load reports and a retry works`() {
        val devices = DeviceFake().apply { failNext = true }
        val vm = vm(devices)
        settle()
        assertThat(vm.state.value.loadingModel).isFalse()
        assertThat(vm.state.value.notice).contains("Could not load")
        vm.selectDevice("HTP0")
        settle()
        assertThat(devices.loadedDevice).isEqualTo("HTP0")
    }
}
