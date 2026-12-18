package com.amarelo.search

import android.database.Cursor
import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import android.util.Base64
import java.io.File
import java.io.FileNotFoundException
import java.nio.charset.StandardCharsets

/**
 * Expõe o armazenamento do aparelho para o seletor de arquivos do Android (SAF).
 *
 * Com isso o Amarelo Search aparece como provedor em telas de "Abrir", "Anexar arquivo",
 * "Escolher foto" etc. de outros apps, inclusive quando eles usam ACTION_OPEN_DOCUMENT ou
 * ACTION_GET_CONTENT. O Android não permite que um app se imponha como único seletor: o
 * usuário escolhe o provedor na lista (ou define o app como padrão nas configurações, quando
 * o aparelho oferece essa opção).
 */
class AmareloDocumentsProvider : DocumentsProvider() {

    private val repo: FileRepository by lazy {
        FileRepository(context ?: throw IllegalStateException("Contexto indisponível"))
    }

    override fun onCreate(): Boolean = true

    override fun queryRoots(projection: Array<out String>?): Cursor {
        val columns = projection ?: DEFAULT_ROOT_PROJECTION
        val cursor = MatrixCursor(columns)
        val roots = repo.storageRoots().ifEmpty {
            val primary = Environment.getExternalStorageDirectory()
            if (primary.exists()) listOf(StorageRoot(primary, "Armazenamento interno"))
            else emptyList()
        }
        roots.forEach { root ->
            val row = cursor.newRow()
            for (column in columns) {
                when (column) {
                    Root.COLUMN_ROOT_ID -> row.add(documentId(root.dir))
                    Root.COLUMN_DOCUMENT_ID -> row.add(documentId(root.dir))
                    Root.COLUMN_TITLE -> row.add(root.label)
                    Root.COLUMN_SUMMARY -> row.add(root.dir.absolutePath)
                    Root.COLUMN_ICON -> row.add(R.drawable.ic_folder)
                    Root.COLUMN_FLAGS -> row.add(
                        Root.FLAG_LOCAL_ONLY or
                            Root.FLAG_SUPPORTS_CREATE or
                            Root.FLAG_SUPPORTS_IS_CHILD
                    )
                    Root.COLUMN_AVAILABLE_BYTES -> row.add(
                        runCatching { root.dir.usableSpace }.getOrDefault(-1L)
                    )
                    else -> row.add(null)
                }
            }
        }
        return cursor
    }

    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor {
        val file = fileForDocumentId(documentId)
        return documentCursor(file, projection)
    }

    override fun queryChildDocuments(
        parentDocumentId: String,
        projection: Array<out String>?,
        sortOrder: String?
    ): Cursor {
        val parent = fileForDocumentId(parentDocumentId)
        if (!parent.isDirectory) throw FileNotFoundException(parent.absolutePath)
        val columns = projection ?: DEFAULT_DOCUMENT_PROJECTION
        val cursor = MatrixCursor(columns)
        repo.listRealDirectory(parent)
            .asSequence()
            .filter { !it.name.startsWith(".") }
            .filter { it.exists() }
            .forEach { child ->
                addDocumentRow(cursor, columns, child)
            }
        return cursor
    }

    override fun querySearchDocuments(
        rootId: String,
        query: String,
        projection: Array<out String>?
    ): Cursor {
        val columns = projection ?: DEFAULT_DOCUMENT_PROJECTION
        val cursor = MatrixCursor(columns)
        val root = fileForDocumentId(rootId)
        val term = query.trim()
        if (term.isEmpty()) return cursor
        val matches = ArrayList<File>()
        val queue = ArrayDeque<File>()
        val visited = HashSet<String>()
        queue.add(root)
        var inspected = 0
        while (queue.isNotEmpty() && inspected < SEARCH_LIMIT && matches.size < SEARCH_LIMIT) {
            val dir = queue.removeFirst()
            val canonical = runCatching { dir.canonicalPath }.getOrDefault(dir.absolutePath)
            if (!visited.add(canonical)) continue
            val children = runCatching { dir.listFiles() }.getOrNull() ?: continue
            for (child in children) {
                if (child.name.startsWith(".")) continue
                inspected++
                if (child.name.contains(term, ignoreCase = true)) matches.add(child)
                if (child.isDirectory) queue.add(child)
                if (inspected >= SEARCH_LIMIT || matches.size >= SEARCH_LIMIT) break
            }
        }
        matches.sortedWith(compareBy(AlphaOrder) { it.name }).forEach { file ->
            addDocumentRow(cursor, columns, file)
        }
        return cursor
    }

    override fun openDocument(
        documentId: String,
        mode: String,
        signal: CancellationSignal?
    ): ParcelFileDescriptor {
        val file = fileForDocumentId(documentId)
        if (!file.isFile) throw FileNotFoundException(file.absolutePath)
        val accessMode = ParcelFileDescriptor.parseMode(mode)
        return ParcelFileDescriptor.open(file, accessMode)
    }

    override fun createDocument(
        parentDocumentId: String,
        mimeType: String,
        displayName: String
    ): String {
        val parent = fileForDocumentId(parentDocumentId)
        if (!parent.isDirectory) throw FileNotFoundException(parent.absolutePath)
        val safeName = sanitizeName(displayName).ifBlank {
            if (mimeType == Document.MIME_TYPE_DIR) "Nova pasta" else "Novo arquivo"
        }
        val file = uniqueFile(parent, safeName)
        val created = if (mimeType == Document.MIME_TYPE_DIR) {
            file.mkdirs()
        } else {
            runCatching { file.createNewFile() }.getOrDefault(false)
        }
        if (!created) throw FileNotFoundException(file.absolutePath)
        notifyChanged(parent)
        return documentId(file)
    }

    override fun deleteDocument(documentId: String) {
        val file = fileForDocumentId(documentId)
        if (isRoot(file)) throw FileNotFoundException(file.absolutePath)
        val parent = file.parentFile
        if (!repo.deleteRecursively(file)) throw FileNotFoundException(file.absolutePath)
        parent?.let(::notifyChanged)
    }

    override fun renameDocument(documentId: String, displayName: String): String {
        val source = fileForDocumentId(documentId)
        if (isRoot(source)) throw FileNotFoundException(source.absolutePath)
        val safeName = sanitizeName(displayName).ifBlank { source.name }
        val renamed = repo.renameReal(source, safeName)
            ?: throw FileNotFoundException(source.absolutePath)
        source.parentFile?.let(::notifyChanged)
        return documentId(renamed)
    }

    override fun moveDocument(
        sourceDocumentId: String,
        sourceParentDocumentId: String,
        targetParentDocumentId: String
    ): String {
        val source = fileForDocumentId(sourceDocumentId)
        val target = fileForDocumentId(targetParentDocumentId)
        if (isRoot(source)) throw FileNotFoundException(source.absolutePath)
        if (!target.isDirectory) throw FileNotFoundException(target.absolutePath)
        val moved = repo.moveReal(source, target)
            ?: throw FileNotFoundException(source.absolutePath)
        source.parentFile?.let(::notifyChanged)
        notifyChanged(target)
        return documentId(moved)
    }

    override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean {
        return try {
            val parent = fileForDocumentId(parentDocumentId)
            val child = fileForDocumentId(documentId)
            val parentPath = parent.canonicalPath
            val childPath = child.canonicalPath
            childPath.startsWith(parentPath + File.separator)
        } catch (_: Throwable) {
            false
        }
    }

    override fun getDocumentType(documentId: String): String {
        val file = fileForDocumentId(documentId)
        return if (file.isDirectory) Document.MIME_TYPE_DIR else FileTypes.mimeOf(file.name)
    }

    private fun documentCursor(file: File, projection: Array<out String>?): Cursor {
        val columns = projection ?: DEFAULT_DOCUMENT_PROJECTION
        val cursor = MatrixCursor(columns)
        addDocumentRow(cursor, columns, file)
        return cursor
    }

    private fun addDocumentRow(
        cursor: MatrixCursor,
        columns: Array<out String>,
        file: File
    ) {
        val row = cursor.newRow()
        val directory = file.isDirectory
        for (column in columns) {
            when (column) {
                Document.COLUMN_DOCUMENT_ID -> row.add(documentId(file))
                Document.COLUMN_DISPLAY_NAME -> row.add(file.name)
                Document.COLUMN_MIME_TYPE -> row.add(
                    if (directory) Document.MIME_TYPE_DIR else FileTypes.mimeOf(file.name)
                )
                Document.COLUMN_SIZE -> row.add(if (directory) null else file.length())
                Document.COLUMN_LAST_MODIFIED -> row.add(file.lastModified())
                Document.COLUMN_FLAGS -> row.add(documentFlags(file, directory))
                Document.COLUMN_ICON -> row.add(
                    if (directory) R.drawable.ic_folder else R.drawable.ic_file
                )
                Document.COLUMN_SUMMARY -> row.add(file.absolutePath)
                else -> row.add(null)
            }
        }
    }

    private fun documentFlags(file: File, directory: Boolean): Int {
        var flags = Document.FLAG_SUPPORTS_WRITE or
            Document.FLAG_SUPPORTS_DELETE or
            Document.FLAG_SUPPORTS_RENAME or
            Document.FLAG_SUPPORTS_MOVE
        if (directory) {
            flags = flags or Document.FLAG_DIR_SUPPORTS_CREATE or
                Document.FLAG_DIR_PREFERS_GRID
        }
        if (!file.canWrite()) {
            flags = flags and (
                Document.FLAG_SUPPORTS_WRITE or
                    Document.FLAG_SUPPORTS_DELETE or
                    Document.FLAG_SUPPORTS_RENAME or
                    Document.FLAG_SUPPORTS_MOVE
                ).inv()
        }
        return flags
    }

    private fun fileForDocumentId(documentId: String): File {
        val path = try {
            String(
                Base64.decode(documentId, BASE64_FLAGS),
                StandardCharsets.UTF_8
            )
        } catch (_: Throwable) {
            throw FileNotFoundException("Documento inválido")
        }
        val file = File(path)
        if (!file.exists()) throw FileNotFoundException(path)
        val canonical = try {
            file.canonicalFile
        } catch (_: Throwable) {
            file.absoluteFile
        }
        val allowed = repo.storageRoots().any { root ->
            val rootPath = try {
                root.dir.canonicalPath
            } catch (_: Throwable) {
                root.dir.absolutePath
            }
            canonical.path == rootPath || canonical.path.startsWith(rootPath + File.separator)
        }
        if (!allowed) throw FileNotFoundException(path)
        return canonical
    }

    private fun isRoot(file: File): Boolean {
        val canonical = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
        return repo.storageRoots().any { root ->
            val rootPath = runCatching { root.dir.canonicalPath }
                .getOrDefault(root.dir.absolutePath)
            canonical == rootPath
        }
    }

    private fun sanitizeName(name: String): String =
        name.replace('/', '_').replace('\u0000', ' ').trim()

    private fun uniqueFile(parent: File, name: String): File {
        var candidate = File(parent, name)
        if (!candidate.exists()) return candidate
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val extension = if (dot > 0) name.substring(dot) else ""
        var index = 1
        while (candidate.exists()) {
            candidate = File(parent, "$base ($index)$extension")
            index++
        }
        return candidate
    }

    private fun notifyChanged(file: File) {
        runCatching {
            context?.contentResolver?.notifyChange(
                DocumentsContract.buildDocumentUri(AUTHORITY, documentId(file)),
                null
            )
        }
    }

    private fun documentId(file: File): String =
        Base64.encodeToString(
            file.absolutePath.toByteArray(StandardCharsets.UTF_8),
            BASE64_FLAGS
        )

    companion object {
        private const val BASE64_FLAGS =
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
        private const val SEARCH_LIMIT = 500

        val AUTHORITY: String
            get() = "com.amarelo.search.documents"

        private val DEFAULT_ROOT_PROJECTION = arrayOf(
            Root.COLUMN_ROOT_ID,
            Root.COLUMN_DOCUMENT_ID,
            Root.COLUMN_TITLE,
            Root.COLUMN_SUMMARY,
            Root.COLUMN_ICON,
            Root.COLUMN_FLAGS,
            Root.COLUMN_AVAILABLE_BYTES
        )

        private val DEFAULT_DOCUMENT_PROJECTION = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE,
            Document.COLUMN_LAST_MODIFIED,
            Document.COLUMN_FLAGS,
            Document.COLUMN_ICON,
            Document.COLUMN_SUMMARY
        )
    }
}
