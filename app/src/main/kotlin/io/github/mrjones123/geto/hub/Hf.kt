package io.github.mrjones123.geto.hub

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder

/** One downloadable GGUF file in a Hugging Face repository. */
data class HfFile(val path: String, val sizeBytes: Long)

/** One GGUF-hosting repository returned by a Hugging Face keyword search. */
data class HfRepo(val id: String, val downloads: Long = 0L, val likes: Int = 0)

/**
 * The Hugging Face side of the model picker: no token, public repositories only.
 *
 * Supports both keyword search (`searchGguf`, filtered to GGUF repos sorted by downloads) and
 * listing all `.gguf` files in a specific repository (`listGguf`), with LFS sizes preferred.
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

    fun searchUrl(query: String, limit: Int = 25): String {
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        return "https://huggingface.co/api/models?search=$encoded&filter=gguf&sort=downloads&direction=-1&limit=$limit"
    }

    fun treeUrl(repo: String) = "https://huggingface.co/api/models/$repo/tree/main?recursive=true"

    fun downloadUrl(repo: String, path: String): String =
        "https://huggingface.co/$repo/resolve/main/" +
            path.split('/').joinToString("/") {
                URLEncoder.encode(it, "UTF-8").replace("+", "%20")
            }

    suspend fun searchGguf(client: OkHttpClient, query: String, limit: Int = 25): List<HfRepo> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()
        val request = Request.Builder().url(searchUrl(trimmed, limit)).build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) error("Hugging Face search answered ${response.code}.")
            return parseSearchResults(response.body.string())
        }
    }

    suspend fun listGguf(client: OkHttpClient, repo: String): List<HfFile> {
        val request = Request.Builder().url(treeUrl(repo)).build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) error("Hugging Face answered ${response.code} for $repo.")
            return parseTree(response.body.string())
        }
    }

    internal fun parseSearchResults(text: String): List<HfRepo> {
        val array = json.parseToJsonElement(text) as? JsonArray ?: return emptyList()
        return array.mapNotNull { element ->
            val entry = element as? JsonObject ?: return@mapNotNull null
            val id = entry.string("id") ?: entry.string("modelId") ?: return@mapNotNull null
            val downloads = (entry["downloads"] as? JsonPrimitive)?.longOrNull ?: 0L
            val likes = (entry["likes"] as? JsonPrimitive)?.intOrNull ?: 0
            HfRepo(id = id, downloads = downloads, likes = likes)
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
