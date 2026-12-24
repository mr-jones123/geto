package io.github.mrjones123.geto

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.mrjones123.geto.llm.Decision
import io.github.mrjones123.geto.llm.NativeLlama
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/**
 * d1-2B answers the same request as llama-server /v1/systemone (golden values recorded on
 * llama-server 0.8.0 b11960 on the Mac with the same Q4_K_M file; the device matches within
 * 0.004, see docs/research/2026-12-24-d1-navigator/parity.txt), and refuses an oversized
 * prompt.
 *
 * adb shell am instrument -w -e model /path/d1-2B-Q4_K_M.gguf \
 *   -e class io.github.mrjones123.geto.D1ParityTest \
 *   io.github.mrjones123.geto.test/androidx.test.runner.AndroidJUnitRunner
 */
@RunWith(AndroidJUnit4::class)
class D1ParityTest {
    private val state = """{"app":"com.android.settings","w":1080,"h":2400,"nodes":[{"id":0,"role":"TextView","text":"Settings","desc":"","b":[0,100,1080,200],"clickable":false,"longClickable":false,"scrollable":false,"editable":false,"focused":false},{"id":1,"role":"EditText","text":"","desc":"Search settings","b":[40,220,1040,320],"clickable":true,"longClickable":false,"scrollable":false,"editable":true,"focused":false},{"id":2,"role":"TextView","text":"Network & internet","desc":"","b":[40,400,1040,500],"clickable":true,"longClickable":false,"scrollable":false,"editable":false,"focused":false},{"id":3,"role":"Button","text":"Battery","desc":"","b":[40,520,1040,620],"clickable":true,"longClickable":true,"scrollable":false,"editable":false,"focused":false}]}"""
    private val questions = """{"next":{"type":"choice","instructions":"Instruction: open the search box\nWhich single action on this screen moves the task forward?","criteria":{"tap:0":"tap TextView \"Settings\" at 0,100,1080,200","tap:1":"tap EditText \"Search settings\" at 40,220,1040,320","tap:2":"tap TextView \"Network & internet\" at 40,400,1040,500","tap:3":"tap Button \"Battery\" at 40,520,1040,620","hold:3":"long press Button \"Battery\" at 40,520,1040,620","scroll:down":"scroll the screen down","scroll:up":"scroll the screen up","scroll:left":"scroll the screen left","scroll:right":"scroll the screen right","back":"go back to the previous screen","home":"go to the home screen","wait":"wait for the screen to change","done":"the task is already complete"}},"ok":{"type":"noul","instructions":"Is the Settings screen open?"}}"""

    @Test
    fun parityWithServer(): Unit = runBlocking {
        Log.i("GetoD1", "PARITY_CASE parityWithServer")
        val arguments = InstrumentationRegistry.getArguments()
        val model = arguments.getString("model") ?: error("model argument is missing")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val llm = NativeLlama(context.applicationInfo.nativeLibraryDir, 8192, 4)
        llm.load(model)
        try {
            assertTrue("not a decision model", llm.isDecision())
            val answers = Decision.parseAnswer(llm.decide(state, questions), "next")
            val ok = Decision.parseAnswer(llm.decide(state, questions), "ok")
            Log.i("GetoD1", "PARITY choice=${answers.choice} pTap1=${answers.probabilities["tap:1"]} " +
                "pDone=${answers.probabilities["done"]} noul=${ok.noul} tokens=${answers.promptTokens} " +
                "prefillMs=${answers.prefillMs}")
            assertEquals("tap:1", answers.choice)
            assertEquals(0.7953, answers.probabilities.getValue("tap:1"), 0.02)
            assertEquals(0.1332, answers.probabilities.getValue("done"), 0.02)
            assertEquals(0.9718, ok.noul ?: 0.0, 0.02)
        } finally {
            llm.unload()
        }
    }

    @Test
    fun oversizedPromptFails(): Unit = runBlocking {
        Log.i("GetoD1", "PARITY_CASE oversizedPromptFails")
        val arguments = InstrumentationRegistry.getArguments()
        val model = arguments.getString("model") ?: error("model argument is missing")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val llm = NativeLlama(context.applicationInfo.nativeLibraryDir, 8192, 4)
        llm.load(model)
        try {
            val huge = """{"app":"x","w":100,"h":100,"nodes":[],"pad":" """ + "lorem ipsum ".repeat(3000) + """"}"""
            val one = Decision.choice("next", "Which action?", listOf("a" to "tap a", "b" to "tap b"))
            try {
                llm.decide(huge, one)
                fail("an oversized prompt should be refused")
            } catch (e: IllegalArgumentException) {
                Log.i("GetoD1", "PARITY_OVERSIZED message=${e.message}")
                assertTrue(e.message.orEmpty().contains("decision prompt is"))
            }
        } finally {
            llm.unload()
        }
    }

    @Test
    fun textModelIsRefused(): Unit = runBlocking {
        Log.i("GetoD1", "PARITY_CASE textModelIsRefused")
        val arguments = InstrumentationRegistry.getArguments()
        val textModel = arguments.getString("textModel") ?: return@runBlocking
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val llm = NativeLlama(context.applicationInfo.nativeLibraryDir, 2048, 4)
        llm.load(textModel)
        try {
            Log.i("GetoD1", "PARITY_TEXT_MODEL isDecision=${llm.isDecision()}")
            assertTrue("a text model must not be a decision model", !llm.isDecision())
            var refused = false
            try {
                llm.decide("{}", Decision.choice("next", "q", listOf("a" to "a", "b" to "b")))
            } catch (e: IllegalStateException) {
                refused = true
                Log.i("GetoD1", "PARITY_TEXT_MODEL refused=${e.message}")
            }
            assertTrue("decide on a text model must throw IllegalStateException", refused)
        } finally {
            llm.unload()
        }
    }
}
