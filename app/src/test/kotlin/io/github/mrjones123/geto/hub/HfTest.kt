package io.github.mrjones123.geto.hub

import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class HfTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `repo ids are taken from names and huggingface urls`() {
        assertThat(Hf.repoId("Qwen/Qwen2.5-1.5B-Instruct-GGUF"))
            .isEqualTo("Qwen/Qwen2.5-1.5B-Instruct-GGUF")
        assertThat(Hf.repoId("https://huggingface.co/Nanbeige/Nanbeige4.3-3B-GGUF"))
            .isEqualTo("Nanbeige/Nanbeige4.3-3B-GGUF")
        assertThat(Hf.repoId("https://huggingface.co/Nanbeige/Nanbeige4.3-3B-GGUF/tree/main"))
            .isEqualTo("Nanbeige/Nanbeige4.3-3B-GGUF")
        assertThat(Hf.repoId("https://huggingface.co/Nanbeige/Nanbeige4.3-3B-GGUF/resolve/main/x.gguf"))
            .isEqualTo("Nanbeige/Nanbeige4.3-3B-GGUF")
        assertThat(Hf.repoId("  Qwen/Qwen2.5-1.5B-Instruct-GGUF/  "))
            .isEqualTo("Qwen/Qwen2.5-1.5B-Instruct-GGUF")
    }

    @Test
    fun `junk is refused`() {
        assertThat(Hf.repoId("")).isNull()
        assertThat(Hf.repoId("nanbeige")).isNull()
        assertThat(Hf.repoId("https://example.com/a/b")).isNull()
        assertThat(Hf.repoId("owner/name/extra")).isNull()
    }

    @Test
    fun `only gguf files come back, lfs size first, smallest first`() {
        val tree = """
            [
              {"type":"file","path":"README.md","size":10},
              {"type":"directory","path":"sub"},
              {"type":"file","path":"model-fp16.gguf","size":135,"lfs":{"size":3560416288}},
              {"type":"file","path":"model-q2.gguf","size":752880160}
            ]
        """.trimIndent()
        assertThat(Hf.parseTree(tree)).containsExactly(
            HfFile("model-q2.gguf", 752880160L),
            HfFile("model-fp16.gguf", 3560416288L),
        ).inOrder()
    }

    @Test
    fun `a path with a space is encoded in the download url`() {
        val url = Hf.downloadUrl("owner/name", "sub dir/my model.gguf")
        assertThat(url).isEqualTo("https://huggingface.co/owner/name/resolve/main/sub%20dir/my%20model.gguf")
    }

    @Test
    fun `keyword search builds gguf-filtered url and parses repo hits`() {
        val url = Hf.searchUrl("ouro 1.4b", limit = 10)
        assertThat(url).contains("search=ouro+1.4b")
        assertThat(url).contains("filter=gguf")
        assertThat(url).contains("limit=10")

        val payload = """
            [
              {"id":"BrandeisPatrick/Ouro-1.4B-GGUF","downloads":702,"likes":1},
              {"modelId":"BrandeisPatrick/Ouro-2.6B-GGUF","downloads":717,"likes":2}
            ]
        """.trimIndent()
        assertThat(Hf.parseSearchResults(payload)).containsExactly(
            HfRepo("BrandeisPatrick/Ouro-1.4B-GGUF", 702L, 1),
            HfRepo("BrandeisPatrick/Ouro-2.6B-GGUF", 717L, 2),
        ).inOrder()
    }

    @Test
    fun `the download target keeps only the basename`() {
        val downloader = HfDownloader(okhttp3.OkHttpClient(), tmp.newFolder("models"))
        assertThat(downloader.target("../../evil.gguf").absolutePath)
            .isEqualTo(tmp.root.resolve("models/evil.gguf").absolutePath)
        assertThat(downloader.target("a/b/c.gguf").name).isEqualTo("c.gguf")
    }
}
