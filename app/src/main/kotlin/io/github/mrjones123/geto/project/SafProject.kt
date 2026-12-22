package io.github.mrjones123.geto.project

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.webkit.MimeTypeMap
import androidx.documentfile.provider.DocumentFile
import java.io.File

/**
 * The project folder through the Storage Access Framework.
 *
 * The user picks the folder once; Android hands over a tree Uri and a persisted grant. All
 * the app's reads and writes go through DocumentFile, which is the simple half of what SAF
 * offers: no atomic replacement, no provider identity checks. That is enough for one agent
 * writing a page it is looking at, and can be hardened later if a provider misbehaves.
 */
class SafProject(private val context: Context, private val tree: Uri) : Project {
    private val root: DocumentFile? = DocumentFile.fromTreeUri(context, tree)

    override val ready: Boolean get() = root?.exists() == true

    override fun realPath(): String? {
        val id = runCatching { DocumentsContract.getTreeDocumentId(tree) }.getOrNull() ?: return null
        val path = physicalPath(id) ?: return null
        return path.takeIf { File(it).isDirectory }
    }

    private fun walk(path: String): DocumentFile? {
        val segments = projectSegments(path) ?: throw ProjectException("\"$path\" is not a path inside the project folder.")
        var current = root ?: return null
        for (segment in segments) current = current.findFile(segment) ?: return null
        return current
    }

    private fun ensureDirectory(segments: List<String>): DocumentFile {
        var current = root ?: throw ProjectException("No project folder is chosen.")
        for (name in segments) {
            val next = current.findFile(name)
            current = when {
                next == null -> current.createDirectory(name)
                    ?: throw ProjectException("Could not create a folder called \"$name\".")
                next.isDirectory -> next
                else -> throw ProjectException("\"$name\" is a file, not a folder.")
            }
        }
        return current
    }

    override fun list(path: String): List<ProjectFile> {
        val dir = walk(path) ?: throw ProjectException("There is no folder called \"$path\".")
        if (!dir.isDirectory) throw ProjectException("\"$path\" is a file, not a folder.")
        val clean = projectSegments(path).orEmpty().joinToString("/")
        return dir.listFiles().sortedWith(compareBy({ !it.isDirectory }, { it.name })).map { f ->
            val name = f.name ?: "?"
            val child = if (clean.isEmpty()) name else "$clean/$name"
            ProjectFile(child, f.isDirectory, if (f.isDirectory) 0L else f.length())
        }
    }

    override fun read(path: String): String {
        val file = walk(path) ?: throw ProjectException("There is no file called \"$path\".")
        if (file.isDirectory) throw ProjectException("\"$path\" is a folder, not a file.")
        val stream = context.contentResolver.openInputStream(file.uri)
            ?: throw ProjectException("Could not open \"$path\" for reading.")
        return stream.use { it.readBytes().toString(Charsets.UTF_8) }
    }

    override fun write(path: String, text: String) {
        val segments = projectSegments(path)
            ?: throw ProjectException("\"$path\" is not a path inside the project folder.")
        if (segments.isEmpty()) throw ProjectException("A file needs a name.")
        val parent = ensureDirectory(segments.dropLast(1))
        val name = segments.last()
        var file = parent.findFile(name)
        if (file != null && file.isDirectory) throw ProjectException("\"$path\" is a folder, not a file.")
        if (file == null) {
            file = parent.createFile(mimeFor(name), name)
                ?: throw ProjectException("Could not create \"$path\".")
        }
        val bytes = text.toByteArray(Charsets.UTF_8)
        val wrote = runCatching {
            context.contentResolver.openOutputStream(file.uri, "wt")?.use { it.write(bytes) }
                ?: throw ProjectException("Could not open \"$path\" for writing.")
        }
        if (wrote.isFailure) {
            // a few providers refuse the truncating mode; plain write still lands the bytes
            runCatching {
                context.contentResolver.openOutputStream(file.uri, "w")?.use { it.write(bytes) }
                    ?: throw ProjectException("Could not open \"$path\" for writing.")
            }.getOrElse { throw ProjectException("Could not write \"$path\": ${it.message}") }
        }
        if (!file.exists()) throw ProjectException("Could not write \"$path\".")
    }

    override fun delete(path: String) {
        val file = walk(path) ?: throw ProjectException("There is no file called \"$path\".")
        if (file.isDirectory) throw ProjectException("\"$path\" is a folder, not a file.")
        if (!file.delete()) throw ProjectException("Could not delete \"$path\".")
    }

    override fun exists(path: String): Boolean = walk(path)?.exists() == true

    override fun isDirectory(path: String): Boolean = walk(path)?.isDirectory == true

    override fun fingerprint(): String {
        var files = 0L
        var bytes = 0L
        var latest = 0L
        fun walk(dir: DocumentFile, depth: Int) {
            if (depth > 4) return
            for (f in dir.listFiles()) {
                val name = f.name ?: continue
                if (f.isDirectory) {
                    if (name != "node_modules" && name != ".git") walk(f, depth + 1)
                } else {
                    files += 1
                    bytes += f.length()
                    if (f.lastModified() > latest) latest = f.lastModified()
                }
            }
        }
        root?.let { walk(it, 0) }
        return "$files:$bytes:$latest"
    }

    private fun mimeFor(name: String): String {
        val extension = name.substringAfterLast('.', "").lowercase()
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)
            ?: "application/octet-stream"
    }
}
