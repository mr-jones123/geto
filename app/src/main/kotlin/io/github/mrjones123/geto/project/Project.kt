package io.github.mrjones123.geto.project

import java.io.File

/** One entry inside the project folder. */
data class ProjectFile(val path: String, val isDirectory: Boolean, val sizeBytes: Long)

/** Something the folder refused, with a sentence for the model. */
class ProjectException(message: String) : Exception(message)

/** The one folder the agent works in. */
interface Project {
    val ready: Boolean

    /** The folder's real path on this phone, which is what Termux needs, or null. */
    fun realPath(): String?

    fun list(path: String): List<ProjectFile>
    fun read(path: String): String
    fun write(path: String, text: String)
    fun delete(path: String)
    fun exists(path: String): Boolean
    fun isDirectory(path: String): Boolean

    /** Changes whenever anything in the folder changes; the preview page polls it. */
    fun fingerprint(): String
}

/**
 * Splits a model-written path into names to walk, or refuses it.
 *
 * The model may have read the path off a web page or a file, so nothing here is repaired:
 * an absolute path, a "..", a colon or a backslash is a different request and is refused.
 * An empty path is the folder itself.
 */
internal fun projectSegments(path: String): List<String>? {
    val stripped = path.trim()
    if (stripped.startsWith("/")) return null
    val trimmed = stripped.trimEnd('/')
    if (trimmed.isEmpty()) return emptyList()
    if (trimmed.length > 512) return null
    if (trimmed.contains('\\') || trimmed.contains(':') || trimmed.contains('\u0000')) return null
    val segments = trimmed.split('/')
    if (segments.size > 12) return null
    if (segments.any { it.isBlank() || it == "." || it == ".." || it.length > 255 }) return null
    return segments
}

/**
 * Where a Storage Access Framework tree lives as a real path.
 *
 * Only the two providers that answer for this phone's storage have one: the primary volume
 * (documents ids like "primary:Documents/geto") and a mounted SD card ("1A2B-3C4D:..."),
 * plus id shapes that already carry an absolute path ("raw:/storage/emulated/0/..."). A
 * cloud provider's document id has no path and gets null, because Termux could not reach
 * it either.
 */
internal fun physicalPath(documentId: String): String? {
    if (documentId.startsWith("raw:")) {
        return documentId.removePrefix("raw:").takeIf { it.startsWith("/") }
    }
    val colon = documentId.indexOf(':')
    if (colon <= 0) return null
    val volume = documentId.substring(0, colon)
    val rest = documentId.substring(colon + 1)
    val root = when {
        volume == "primary" -> "/storage/emulated/0"
        VOLUME_ID.matches(volume) -> "/storage/$volume"
        else -> return null
    }
    return if (rest.isEmpty()) root else "$root/$rest"
}

private val VOLUME_ID = Regex("[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}")

/** Skips the folders that make a fingerprint slow and never hold the page being looked at. */
private val SKIPPED = setOf("node_modules", ".git")

internal fun fingerprintOf(dir: File): String {
    var files = 0L
    var bytes = 0L
    var latest = 0L
    fun walk(current: File, depth: Int) {
        if (depth > 4) return
        current.listFiles().orEmpty().forEach { f ->
            if (f.isDirectory) {
                if (f.name !in SKIPPED) walk(f, depth + 1)
            } else {
                files += 1
                bytes += f.length()
                if (f.lastModified() > latest) latest = f.lastModified()
            }
        }
    }
    walk(dir, 0)
    return "$files:$bytes:$latest"
}

/** A project on a plain directory. Tests drive this; the app uses [SafProject]. */
class DirectoryProject(private val root: File) : Project {
    override val ready: Boolean get() = root.isDirectory

    override fun realPath(): String? = root.absolutePath

    private fun resolve(path: String): File {
        val segments = projectSegments(path)
            ?: throw ProjectException("\"$path\" is not a path inside the project folder.")
        var file = root
        for (segment in segments) file = File(file, segment)
        return file
    }

    override fun list(path: String): List<ProjectFile> {
        val dir = resolve(path)
        if (!dir.isDirectory) throw ProjectException("There is no folder called \"$path\".")
        val clean = projectSegments(path).orEmpty().joinToString("/")
        return dir.listFiles().orEmpty().sortedBy { it.name }.map { f ->
            val child = if (clean.isEmpty()) f.name else "$clean/${f.name}"
            ProjectFile(child, f.isDirectory, if (f.isDirectory) 0L else f.length())
        }
    }

    override fun read(path: String): String {
        val file = resolve(path)
        if (!file.isFile) throw ProjectException("There is no file called \"$path\".")
        return file.readText()
    }

    override fun write(path: String, text: String) {
        val file = resolve(path)
        if (file.isDirectory) throw ProjectException("\"$path\" is a folder, not a file.")
        if (projectSegments(path).isNullOrEmpty()) throw ProjectException("A file needs a name.")
        file.parentFile?.mkdirs()
        file.writeText(text)
    }

    override fun delete(path: String) {
        val file = resolve(path)
        if (!file.isFile) throw ProjectException("There is no file called \"$path\".")
        if (!file.delete()) throw ProjectException("Could not delete \"$path\".")
    }

    override fun exists(path: String): Boolean = resolve(path).exists()

    override fun isDirectory(path: String): Boolean = resolve(path).isDirectory

    override fun fingerprint(): String = fingerprintOf(root)
}
