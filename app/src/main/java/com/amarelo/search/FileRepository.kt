package com.amarelo.search

import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.util.Locale

data class FileIndex(
    val files: List<IndexedFile>,
    val roots: List<StorageRoot>,
    val truncated: Boolean,
    val scannedAt: Long
) {
    val totalSize: Long get() = files.sumOf { it.size }
}

/**
 * Scans the real storage and performs real file operations. The optimized tree consumes
 * [FileIndex] entries but never duplicates their contents.
 */
class FileRepository(private val context: Context) {

    fun storageRoots(): List<StorageRoot> {
        val result = LinkedHashMap<String, StorageRoot>()
        val primary = Environment.getExternalStorageDirectory()

        fun add(dir: File?, label: String) {
            if (dir == null) return
            try {
                if (!dir.exists() || !dir.isDirectory || !dir.canRead()) return
                val canonical = dir.canonicalPath
                if (result.containsKey(canonical)) return
                result[canonical] = StorageRoot(dir.absoluteFile, label)
            } catch (_: Throwable) {
                // Ignore volumes we cannot inspect.
            }
        }

        add(primary, "Armazenamento interno")

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                val manager = context.getSystemService(StorageManager::class.java)
                manager?.storageVolumes?.forEach { volume ->
                    val dir = runCatching { volume.directory }.getOrNull()
                    if (dir == null) return@forEach
                    if (primary != null && dir.absolutePath == primary.absolutePath) return@forEach
                    val label = runCatching { volume.getDescription(context) }
                        .getOrNull()
                        ?.takeIf { it.isNotBlank() }
                        ?: "Armazenamento removível"
                    add(dir, label)
                }
            } catch (_: Throwable) {
                // Some OEMs restrict StorageManager; the fallback below still works.
            }
        } else {
            try {
                context.getExternalFilesDirs(null)?.forEach { appDir ->
                    var candidate: File? = appDir
                    repeat(4) { candidate = candidate?.parentFile }
                    add(candidate, "Armazenamento removível")
                }
            } catch (_: Throwable) {
                // Ignore.
            }
        }

        // Fallback for volumes that StorageManager did not report (common on some devices).
        runCatching {
            File("/storage").listFiles()?.forEach { dir ->
                if (dir.name != "emulated" && dir.name != "self" && !dir.name.startsWith(".")) {
                    add(dir, if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                        "Armazenamento removível (${dir.name})"
                    } else {
                        dir.name
                    })
                }
            }
        }

        return result.values.toList()
    }

    fun buildIndex(onProgress: (Int) -> Unit): FileIndex {
        val roots = storageRoots()
        val files = ArrayList<IndexedFile>()
        val visited = HashSet<String>()
        var truncated = false

        fun walk(dir: File, root: StorageRoot, depth: Int) {
            if (truncated || depth > 64) return
            val canonical = try {
                dir.canonicalPath
            } catch (_: Throwable) {
                dir.absolutePath
            }
            if (!visited.add(canonical)) return
            val children = try {
                dir.listFiles()
            } catch (_: Throwable) {
                null
            } ?: return

            for (child in children) {
                if (truncated) return
                if (files.size >= MAX_INDEXED_FILES) {
                    truncated = true
                    return
                }
                val name = child.name
                if (name.startsWith(".")) continue
                val absolute = child.absolutePath
                val relative = absolute.removePrefix(root.dir.absolutePath).trimStart('/')
                if (child.isDirectory) {
                    if (!shouldSkipDirectory(name, relative)) {
                        walk(child, root, depth + 1)
                    }
                } else if (child.isFile) {
                    if (isJunkFile(name)) continue
                    val mime = FileTypes.mimeOf(name)
                    val category = FileTypes.categoryOf(name, mime)
                    val conversationApp = if (category == FileCategory.AUDIO) {
                        FileTypes.conversationApp(absolute)
                    } else {
                        null
                    }
                    val relativeDir = relative.substringBeforeLast('/', "")
                    files.add(
                        IndexedFile(
                            path = absolute,
                            name = name,
                            size = child.length(),
                            lastModified = child.lastModified(),
                            category = category,
                            conversationApp = conversationApp,
                            rootLabel = root.label,
                            rootPath = root.dir.absolutePath,
                            relativeDir = relativeDir,
                            mime = mime
                        )
                    )
                    if (files.size % 250 == 0) onProgress(files.size)
                }
            }
        }

        roots.forEach { root -> walk(root.dir, root, 0) }
        onProgress(files.size)
        return FileIndex(
            files = files.sortedBy { it.name.lowercase(Locale.ROOT) },
            roots = roots,
            truncated = truncated,
            scannedAt = System.currentTimeMillis()
        )
    }

    private fun shouldSkipDirectory(name: String, relative: String): Boolean {
        if (name.startsWith(".")) return true
        if (name.equals("LOST.DIR", ignoreCase = true)) return true
        if (name.equals("lost+found", ignoreCase = true)) return true
        if (name.equals("System Volume Information", ignoreCase = true)) return true
        if (name == "\$RECYCLE.BIN") return true
        val rel = relative.trim('/')
        if (rel.equals("Android/data", ignoreCase = true)) return true
        if (rel.startsWith("Android/data/", ignoreCase = true)) return true
        if (rel.equals("Android/obb", ignoreCase = true)) return true
        if (rel.startsWith("Android/obb/", ignoreCase = true)) return true
        return false
    }

    private fun isJunkFile(name: String): Boolean =
        name.equals("Thumbs.db", ignoreCase = true) ||
            name.equals("desktop.ini", ignoreCase = true) ||
            name.equals(".nomedia", ignoreCase = true)

    fun listRealDirectory(dir: File): List<File> {
        val children = try {
            dir.listFiles()
        } catch (_: Throwable) {
            null
        } ?: return emptyList()
        return children.sortedWith(
            compareByDescending<File> { it.isDirectory }
                .thenBy { it.name.lowercase(Locale.ROOT) }
        )
    }

    fun renameReal(source: File, newName: String): File? {
        val destination = File(source.parentFile, newName)
        if (destination.exists()) return null
        if (source.renameTo(destination)) return destination
        return try {
            if (!copyRecursively(source, destination)) return null
            if (!deleteRecursively(source)) {
                runCatching { deleteRecursively(destination) }
                return null
            }
            if (destination.exists()) destination else null
        } catch (_: Throwable) {
            runCatching { deleteRecursively(destination) }
            null
        }
    }

    fun moveReal(source: File, destinationDir: File): File? {
        if (!destinationDir.isDirectory) return null
        val destination = File(destinationDir, source.name)
        if (destination.exists()) return null
        if (source.renameTo(destination)) return destination
        return try {
            if (!copyRecursively(source, destination)) return null
            if (!deleteRecursively(source)) {
                runCatching { deleteRecursively(destination) }
                return null
            }
            if (destination.exists()) destination else null
        } catch (_: Throwable) {
            runCatching { deleteRecursively(destination) }
            null
        }
    }

    fun deleteRecursively(file: File): Boolean {
        if (file.isDirectory && !isSymlink(file)) {
            try {
                file.listFiles()?.forEach { child -> deleteRecursively(child) }
            } catch (_: Throwable) {
                // Fall through to delete(); it will fail if the folder is still populated.
            }
        }
        return try {
            file.delete()
        } catch (_: Throwable) {
            false
        }
    }

    private fun copyRecursively(source: File, destination: File): Boolean {
        if (source.isDirectory) {
            if (isSymlink(source)) return false
            if (!destination.isDirectory && !destination.mkdirs()) return false
            val children = source.listFiles() ?: return false
            for (child in children) {
                if (!copyRecursively(child, File(destination, child.name))) return false
            }
            destination.setLastModified(source.lastModified())
            return true
        }
        destination.parentFile?.mkdirs()
        return try {
            source.inputStream().use { input ->
                destination.outputStream().use { output ->
                    input.copyTo(output, DEFAULT_BUFFER_SIZE)
                }
            }
            destination.setLastModified(source.lastModified())
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun isSymlink(file: File): Boolean {
        return try {
            val mode = Os.lstat(file.absolutePath).st_mode
            (mode and OsConstants.S_IFMT) == OsConstants.S_IFLNK
        } catch (_: Throwable) {
            false
        }
    }

    fun withDeleted(index: FileIndex, path: String): FileIndex {
        val prefix = path.trimEnd('/') + "/"
        return index.copy(files = index.files.filterNot { it.path == path || it.path.startsWith(prefix) })
    }

    fun withRenamed(index: FileIndex, oldPath: String, newPath: String): FileIndex {
        val oldClean = oldPath.trimEnd('/')
        val prefix = "$oldClean/"
        val updated = index.files.map { file ->
            if (file.path == oldClean || file.path.startsWith(prefix)) {
                val target = newPath + file.path.removePrefix(oldClean)
                reindexFile(file, target, index.roots)
            } else {
                file
            }
        }
        return index.copy(files = updated)
    }

    private fun reindexFile(file: IndexedFile, newPath: String, roots: List<StorageRoot>): IndexedFile {
        val newFile = File(newPath)
        val name = newFile.name
        val root = roots
            .filter {
                newPath == it.dir.absolutePath ||
                    newPath.startsWith(it.dir.absolutePath.trimEnd('/') + "/")
            }
            .maxByOrNull { it.dir.absolutePath.length }
        val rootPath = root?.dir?.absolutePath ?: file.rootPath
        val relative = if (newPath.startsWith(rootPath)) {
            newPath.removePrefix(rootPath).trimStart('/')
        } else {
            name
        }
        val mime = FileTypes.mimeOf(name)
        val category = FileTypes.categoryOf(name, mime)
        return file.copy(
            path = newPath,
            name = name,
            size = if (newFile.exists()) newFile.length() else file.size,
            lastModified = if (newFile.exists()) newFile.lastModified() else file.lastModified,
            category = category,
            conversationApp = if (category == FileCategory.AUDIO) {
                FileTypes.conversationApp(newPath)
            } else {
                null
            },
            rootLabel = root?.label ?: file.rootLabel,
            rootPath = rootPath,
            relativeDir = relative.substringBeforeLast('/', ""),
            mime = mime
        )
    }

    companion object {
        private const val MAX_INDEXED_FILES = 200_000
    }
}
