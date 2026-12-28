package com.amarelo.search

/**
 * One row of the unified gallery: either a day header or a media card.
 *
 * The gallery flattens every photo, video, GIF and sticker found by the scanner into a
 * single chronological view. Documents, audio and other files stay only in the optimized
 * tree. It never copies files; each card points to the real path, and the origin is
 * inferred from the app folder where the file was received or downloaded.
 */
sealed class GalleryRow {
    abstract val key: String

    data class Header(
        override val key: String,
        val day: Long,
        val title: String,
        val subtitle: String,
        val entryKeys: List<String> = emptyList()
    ) : GalleryRow()

    data class Entry(
        override val key: String,
        val item: UiItem,
        val origin: String,
        val originKey: String,
        val receivedAt: Long,
        val searchText: String
    ) : GalleryRow()
}

object Gallery {

    // The gallery is rebuilt on every search keystroke. Keep the parsed entries for the
    // current index/filter so typing only has to filter an already prepared list.
    private var cachedFiles: List<IndexedFile>? = null
    private var cachedCategory: FileCategory? = null
    private var cachedOrigin: String? = null
    private var cachedGifsAndStickers = false
    private var cachedNonPhotoPaths: Set<String>? = null
    private var cachedEntries: List<GalleryRow.Entry> = emptyList()

    /**
     * Builds the unified media gallery, newest receipt date first, grouped by day.
     * Only photos, videos, GIFs and stickers are included; documents, audio and other
     * files never appear here. Media from WhatsApp, Telegram, Downloads, Bluetooth and
     * other origins share the same view so the user does not need to walk through
     * Android's folder tree.
     */
    fun build(
        files: List<IndexedFile>,
        query: String,
        categoryFilter: FileCategory?,
        originFilter: String? = null,
        gifsAndStickersOnly: Boolean = false,
        nonPhotoOnlyPaths: Set<String>? = null
    ): List<GalleryRow> {
        val normalizedQuery = query.trim().lowercase(java.util.Locale.getDefault())
        val entries = baseEntries(
            files,
            categoryFilter,
            originFilter,
            gifsAndStickersOnly,
            nonPhotoOnlyPaths
        )
            .asSequence()
            .filter { entry ->
                normalizedQuery.isEmpty() ||
                    entry.searchText.contains(normalizedQuery)
            }
            .sortedWith(
                compareByDescending<GalleryRow.Entry> { it.receivedAt }
                    .thenBy(AlphaOrder) { it.item.name }
            )
            .toList()

        if (entries.isEmpty()) return emptyList()

        val rows = ArrayList<GalleryRow>(entries.size + 12)
        var currentDay = Long.MIN_VALUE
        var dayEntries = ArrayList<GalleryRow.Entry>()

        fun flushDay() {
            if (dayEntries.isEmpty()) return
            val day = currentDay
            val origins = dayEntries
                .map { it.originKey }
                .distinct()
                .take(2)
            val subtitle = buildString {
                append(dayEntries.size).append(' ')
                append(FileTypes.plural(dayEntries.size, "mídia", "mídias"))
                append(" • ")
                append(FileTypes.formatSize(dayEntries.sumOf { it.item.size }))
                if (origins.isNotEmpty()) {
                    append(" • ")
                    append(origins.joinToString(", "))
                }
            }
            rows.add(
                GalleryRow.Header(
                    key = "H:$day",
                    day = day,
                    title = FileTypes.dayHeader(day),
                    subtitle = subtitle,
                    entryKeys = dayEntries.map { it.item.key }
                )
            )
            rows.addAll(dayEntries)
            dayEntries = ArrayList()
        }

        entries.forEach { entry ->
            val day = FileTypes.startOfDay(entry.receivedAt)
            if (day != currentDay) {
                flushDay()
                currentDay = day
            }
            dayEntries.add(entry)
        }
        flushDay()
        return rows
    }

    /** Distinct origins available for the origin filter, alphabetically ordered. */
    fun origins(files: List<IndexedFile>): List<String> =
        files.asSequence()
            .filter { file -> isVisibleInGallery(file) }
            .map { file -> originLabel(file).substringBefore(" › ") }
            .distinct()
            .sortedWith(AlphaOrder)
            .toList()

    private fun baseEntries(
        files: List<IndexedFile>,
        categoryFilter: FileCategory?,
        originFilter: String?,
        gifsAndStickersOnly: Boolean,
        nonPhotoOnlyPaths: Set<String>?
    ): List<GalleryRow.Entry> {
        if (files === cachedFiles &&
            categoryFilter == cachedCategory &&
            originFilter == cachedOrigin &&
            gifsAndStickersOnly == cachedGifsAndStickers &&
            nonPhotoOnlyPaths == cachedNonPhotoPaths
        ) {
            return cachedEntries
        }
        val entries = files.asSequence()
            .filter { file -> isVisibleInGallery(file) }
            .filter { file -> categoryFilter == null || file.category == categoryFilter }
            .filter { file ->
                !gifsAndStickersOnly || FileTypes.isGifOrSticker(file.path, file.name)
            }
            .filter { file ->
                nonPhotoOnlyPaths == null || nonPhotoOnlyPaths.contains(file.path)
            }
            .map { file -> toEntry(file) }
            .filter { entry -> originFilter == null || entry.originKey == originFilter }
            .toList()
        cachedFiles = files
        cachedCategory = categoryFilter
        cachedOrigin = originFilter
        cachedGifsAndStickers = gifsAndStickersOnly
        cachedNonPhotoPaths = nonPhotoOnlyPaths
        cachedEntries = entries
        return entries
    }

    /**
     * Gallery visibility is restricted to media: images (including GIFs and WebP
     * stickers), videos and GIFs saved as short videos. Documents, audio and other
     * content remain available only in the optimized tree.
     */
    fun isVisibleInGallery(file: IndexedFile): Boolean {
        val media = file.category == FileCategory.IMAGES ||
            file.category == FileCategory.VIDEOS ||
            FileTypes.isImage(file.name) ||
            FileTypes.isVideo(file.name)
        if (!media) return false
        return if (file.category == FileCategory.OTHER) {
            ContentFilter.isUserOtherContent(file.path, file.name)
        } else {
            !ContentFilter.isHiddenFromOptimizedTree(file.path, file.name)
        }
    }

    private fun toEntry(file: IndexedFile): GalleryRow.Entry {
        val received = FileTypes.receiptDate(file)
        val origin = originLabel(file)
        val originKey = origin.substringBefore(" › ")
        val subtitle = buildString {
            append(origin)
            append(" • ")
            append(FileTypes.formatSize(file.size))
            if (received > 0L) {
                append(" • ")
                append(FileTypes.formatDate(received))
            }
        }
        val item = UiItem(
            key = "F:${file.path}",
            kind = ItemKind.VIRTUAL_FILE,
            name = file.name,
            subtitle = subtitle,
            category = file.category,
            realPath = file.path,
            virtualPath = VirtualTree.defaultDestination(file),
            file = file,
            size = file.size,
            lastModified = received,
            iconRes = UiIcons.forFile(file.category, file.name)
        )
        return GalleryRow.Entry(
            key = "G:${file.path}",
            item = item,
            origin = origin,
            originKey = originKey,
            receivedAt = received,
            searchText = "${file.name}\n$origin\n$subtitle"
                .lowercase(java.util.Locale.getDefault())
        )
    }

    private fun originLabel(file: IndexedFile): String {
        val app = FileTypes.originOf(file.path)
        val folder = file.relativeDir
            .split('/')
            .lastOrNull { it.isNotBlank() }
            .orEmpty()
        return when {
            app != null && folder.isNotBlank() &&
                !folder.equals(app, ignoreCase = true) -> "$app › $folder"
            app != null -> app
            folder.isNotBlank() -> folder
            else -> file.rootLabel
        }
    }
}
