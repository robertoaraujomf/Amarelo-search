package com.amarelo.search

import java.util.Locale

/**
 * The optimized tree. It is built from the scanner index plus the placement overrides
 * stored in [VirtualStore]. Only metadata is materialized in memory, so the same real
 * file appears in exactly one place without being copied or duplicated on disk.
 */
class VirtualTree private constructor(
    private val folders: Map<String, VirtualFolder>,
    private val filesByDest: Map<String, List<IndexedFile>>,
    private val counts: Map<String, Int>,
    private val sizes: Map<String, Long>,
    private val movedPaths: Set<String>
) {
    fun folder(path: String): VirtualFolder? = folders[path]

    fun count(path: String): Int = counts[path] ?: 0

    fun size(path: String): Long = sizes[path] ?: 0L

    fun directFiles(path: String): List<IndexedFile> = filesByDest[path].orEmpty()

    fun isConversationFolder(path: String): Boolean =
        path == CONVERSATION_ROOT || path.startsWith("$CONVERSATION_ROOT/")

    fun itemsAt(path: String): List<UiItem> {
        if (path.isEmpty()) {
            val result = ArrayList<UiItem>()
            FileCategory.entries.forEach { category ->
                folders[category.folderName]?.let { result.add(folderItem(it, category)) }
            }
            folders.values
                .filter { it.parent.isEmpty() && FileCategory.byFolderName(it.path) == null }
                .forEach { result.add(folderItem(it, null)) }
            return result.sortedWith(compareBy(AlphaOrder) { it.name })
        }

        val childFolders = folders.values
            .filter { it.parent == path }
            .map { folderItem(it, FileCategory.byFolderName(it.path)) }
        val childFiles = filesByDest[path].orEmpty().map { fileItem(it, path) }
        return (childFolders + childFiles).sortedWith(compareBy(AlphaOrder) { it.name })
    }

    fun destinationFolders(excludedSubtrees: Collection<String> = emptyList()): List<VirtualFolder> {
        val excluded = excludedSubtrees.filter { it.isNotBlank() }
        return folders.values
            .filter { folder ->
                (FileCategory.byFolderName(folder.path) != null || !folder.system) &&
                    !isConversationFolder(folder.path) &&
                    excluded.none { root ->
                        folder.path == root || folder.path.startsWith("$root/")
                    }
            }
            .sortedWith(compareBy(AlphaOrder) { it.path })
    }

    fun nearestExistingParent(path: String): String {
        var candidate = path.trimEnd('/')
        while (candidate.isNotEmpty() && !folders.containsKey(candidate)) {
            candidate = candidate.substringBeforeLast('/', "")
        }
        return candidate
    }

    private fun folderItem(folder: VirtualFolder, category: FileCategory?): UiItem {
        val isCategory = category != null && folder.parent.isEmpty()
        val isConversation = isConversationFolder(folder.path)
        val itemCount = count(folder.path)
        val totalSize = size(folder.path)
        val subtitle = when {
            isCategory -> "${itemCount} ${FileTypes.plural(itemCount, "arquivo", "arquivos")} • " +
                FileTypes.formatSize(totalSize)
            isConversation -> "Conversas • ${itemCount} ${FileTypes.plural(itemCount, "áudio", "áudios")}"
            itemCount == 0 -> "Pasta virtual • vazia"
            else -> "Pasta virtual • $itemCount ${FileTypes.plural(itemCount, "item", "itens")} • " +
                FileTypes.formatSize(totalSize)
        }
        val icon = when {
            isCategory -> UiIcons.forCategory(category!!)
            isConversation -> R.drawable.ic_audio
            else -> R.drawable.ic_folder
        }
        return UiItem(
            key = "V:${folder.path}",
            kind = ItemKind.VIRTUAL_FOLDER,
            name = folder.name,
            subtitle = subtitle,
            category = category ?: FileCategory.byFolderName(folder.category),
            virtualPath = folder.path,
            isSystemFolder = folder.system,
            isCategoryRoot = isCategory,
            iconRes = icon
        )
    }

    private fun fileItem(file: IndexedFile, destination: String): UiItem {
        val moved = file.path in movedPaths
        val subtitle = buildString {
            append(file.originLabel)
            append(" • ")
            append(FileTypes.formatSize(file.size))
            if (moved) append(" • movido virtualmente")
        }
        return UiItem(
            key = "F:${file.path}",
            kind = ItemKind.VIRTUAL_FILE,
            name = file.name,
            subtitle = subtitle,
            category = file.category,
            realPath = file.path,
            virtualPath = destination,
            file = file,
            isVirtuallyMoved = moved,
            size = file.size,
            lastModified = file.lastModified,
            iconRes = UiIcons.forFile(file.category, file.name)
        )
    }

    companion object {
        const val CONVERSATION_ROOT = "Áudios/Conversas"

        fun defaultDestination(file: IndexedFile): String {
            return if (file.category == FileCategory.AUDIO && file.conversationApp != null) {
                "$CONVERSATION_ROOT/${file.conversationApp}"
            } else {
                file.category.folderName
            }
        }

        fun build(index: FileIndex, store: VirtualStore): VirtualTree {
            val folders = LinkedHashMap<String, VirtualFolder>()
            FileCategory.entries.forEach { category ->
                folders[category.folderName] = VirtualFolder(
                    path = category.folderName,
                    name = category.folderName,
                    parent = "",
                    category = category.folderName,
                    system = true
                )
            }

            // Add user folders, resolving parents that may appear later in the table.
            val pending = store.folders().toMutableList()
            var progressed = true
            while (progressed) {
                progressed = false
                val iterator = pending.iterator()
                while (iterator.hasNext()) {
                    val folder = iterator.next()
                    if (folder.name.isBlank() || folder.name.contains('/')) {
                        iterator.remove()
                        continue
                    }
                    if (FileCategory.byFolderName(folder.path) != null) {
                        iterator.remove()
                        continue
                    }
                    val consistentPath = "${folder.parent}/${folder.name}"
                    if (folders.containsKey(folder.parent) &&
                        folder.path == consistentPath &&
                        !folders.containsKey(folder.path)
                    ) {
                        folders[folder.path] = folder.copy(category = folder.path.substringBefore('/'))
                        iterator.remove()
                        progressed = true
                    }
                }
            }
            // Repair orphan folders by attaching them to their original category.
            pending.forEach { folder ->
                val category = FileCategory.byFolderName(folder.category) ?: FileCategory.OTHER
                if (category == FileCategory.AUDIO && folder.name == "Conversas") return@forEach
                val path = "${category.folderName}/${folder.name}"
                if (folder.name.isNotBlank() && !folders.containsKey(path)) {
                    folders[path] = folder.copy(
                        path = path,
                        parent = category.folderName,
                        category = category.folderName
                    )
                }
            }

            fun ensureConversationFolder(app: String) {
                folders.getOrPut(CONVERSATION_ROOT) {
                    VirtualFolder(CONVERSATION_ROOT, "Conversas", "Áudios", "Áudios", system = true)
                }
                val appPath = "$CONVERSATION_ROOT/$app"
                folders.getOrPut(appPath) {
                    VirtualFolder(appPath, app, CONVERSATION_ROOT, "Áudios", system = true)
                }
            }

            val moves = store.moves()
            val filesByDest = HashMap<String, MutableList<IndexedFile>>()
            val counts = HashMap<String, Int>()
            val sizes = HashMap<String, Long>()
            FileCategory.entries.forEach { category ->
                counts[category.folderName] = 0
                sizes[category.folderName] = 0L
            }
            val movedPaths = HashSet<String>()

            fun addToAncestors(path: String, fileSize: Long) {
                var current = path
                val guard = HashSet<String>()
                while (current.isNotEmpty() && guard.add(current)) {
                    counts[current] = (counts[current] ?: 0) + 1
                    sizes[current] = (sizes[current] ?: 0L) + fileSize
                    current = folders[current]?.parent ?: ""
                }
            }

            index.files.forEach { file ->
                // The optimized tree shows only user content. System files and app-private
                // state (databases, preferences, caches, backups, keys) stay in the real tree.
                // "Outros conteúdos" is stricter: it only shows files the user actually
                // downloaded, created or received, never app/system state.
                if (file.category == FileCategory.OTHER) {
                    if (!ContentFilter.isUserOtherContent(file.path, file.name)) {
                        return@forEach
                    }
                } else if (ContentFilter.isHiddenFromOptimizedTree(file.path, file.name)) {
                    return@forEach
                }
                val defaultDest = defaultDestination(file)
                val override = moves[file.path]
                val destination = if (override != null && folders.containsKey(override)) {
                    override
                } else {
                    defaultDest
                }
                if (file.conversationApp != null && destination == defaultDest) {
                    ensureConversationFolder(file.conversationApp)
                }
                if (destination != defaultDest) {
                    movedPaths.add(file.path)
                }
                filesByDest.getOrPut(destination) { ArrayList() }.add(file)
                addToAncestors(destination, file.size)
            }

            val sortedDestinations = filesByDest.mapValues { (_, files) ->
                files.sortedBy { it.name.lowercase(Locale.ROOT) }
            }
            return VirtualTree(folders, sortedDestinations, counts, sizes, movedPaths)
        }
    }
}
