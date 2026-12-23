package io.github.mrjones123.geto.llm

import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DraftTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun pairsTheNanbeigeModelWithItsDflash2Draft() {
        val model = tmp.newFile("Nanbeige4.3-3B-Q4_K_M.gguf")
        val draft = tmp.newFile("Nanbeige4.3-3B-Dflash2-Q4_K_M.gguf")
        tmp.newFile("LFM3-1.7B-Q4_K_M.gguf")
        tmp.newFile("LFM3-1.7B-Dflash2-Q4_K_M.gguf")
        assertThat(findDraft(model.absolutePath)?.absolutePath).isEqualTo(draft.absolutePath)
    }

    @Test
    fun findsNoDraftWhenTheFolderHasNone() {
        val model = tmp.newFile("Qwen3.5-2B-Q4_K_M.gguf")
        assertThat(findDraft(model.absolutePath)).isNull()
    }

    @Test
    fun aDraftIsNotPairedWithItself() {
        val draft = tmp.newFile("Nanbeige4.3-3B-Dflash2-Q4_K_M.gguf")
        assertThat(findDraft(draft.absolutePath)).isNull()
    }

    @Test
    fun doesNotPairPrematurePrefixMatches() {
        val model = File(tmp.root, "Nanbeige4.3-3B-Q4_K_M.gguf").apply { writeText("m") }
        tmp.newFile("Nanbeige4.3-Dflash2-Q4_K_M.gguf")
        assertThat(findDraft(model.absolutePath)).isNull()
    }
}
