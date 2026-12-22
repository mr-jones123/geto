package io.github.mrjones123.geto.hub

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder

/** One downloadable GGUF file in a Hugging Face repository. */
data class HfFile(val path: String, val sizeBytes: Long)

/**
 * The Hugging Face side of the model picker: no token, public repositories only.
 *
 * One tree call lists every file in a repository, and the GGUF files are picked out of it
 * with the size the LFS metadata gives, because a plain Hugging Face tree entry can report
 * a small pointer size for a multi-gigabyte file.
 */
object Hf {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private val REPO = Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")

    /** "owner/name", or a huggingface.co URL to a repo or a file, becomes "owner/name". */
    fun repoId(input: String): String? {
        val trimmed = input.trim()
            .removePrefix("https://")
            .removePrefix("http://")
            .removePrefix("huggingface.co/")
            .removeSuffix("/")
        val candidate = trimmed.substringBefore("/resolve/").substringBefore("/tree/")
        return candidate.takeIf { REPO.matches(it) }
    }

    fun treeUrl(repo: String) = "https://huggingface.co/api/models/$repo/tree/main?recursive=true"

    fun downloadUrl(repo: String, path: String): String =
        "https://huggingface.co/$repo/resolve/main/" +
            path.split('/').joinToString("/") {
                URLEncoder.encode(it, "UTF-8").replace("+", "%20")
            }

    suspend fun listGguf(client: OkHttpClient, repo: String): List<HfFile> {
        val request = Request.Builder().url(treeUrl(repo)).build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) error("Hugging Face answered ${response.code} for $repo.")
            return parseTree(response.body.string())
        }
    }

    /** Files only, .gguf only, the lfs size when present, smallest first. */
    internal fun parseTree(text: String): List<HfFile> {
        val array = json.parseToJsonElement(text) as? JsonArray ?: return emptyList()
        return array.mapNotNull { element ->
            val entry = element as? JsonObject ?: return@mapNotNull null
            val type = entry.string("type").orEmpty()
            val path = entry.string("path").orEmpty()
            if (type != "file" || !path.endsWith(".gguf", ignoreCase = true)) {
                return@mapNotNull null
            }
            val plain = (entry["size"] as? JsonPrimitive)?.longOrNull
            val lfs = ((entry["lfs"] as? JsonObject)?.get("size") as? JsonPrimitive)?.longOrNull
            HfFile(path, lfs ?: plain ?: 0L)
        }.sortedBy { it.sizeBytes }
    }

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull
}
