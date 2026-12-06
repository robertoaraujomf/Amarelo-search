package com.amarelo.search

import android.webkit.MimeTypeMap
import androidx.annotation.DrawableRes
import java.io.File
import java.text.Collator
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The five folders displayed by the optimized tree. */
enum class FileCategory(val folderName: String) {
    IMAGES("Imagens"),
    VIDEOS("Vídeos"),
    DOCUMENTS("Documentos"),
    AUDIO("Áudios"),
    OTHER("Outros conteúdos");

    companion object {
        fun byFolderName(name: String): FileCategory? = entries.firstOrNull { it.folderName == name }
    }
}

enum class ItemKind {
    REAL_FOLDER,
    REAL_FILE,
    VIRTUAL_FOLDER,
    VIRTUAL_FILE
}

data class StorageRoot(val dir: File, val label: String)

/**
 * A regular file found while scanning the real storage. The optimized tree only keeps
 * references to these objects; it never copies file contents.
 */
data class IndexedFile(
    val path: String,
    val name: String,
    val size: Long,
    val lastModified: Long,
    val category: FileCategory,
    val conversationApp: String?,
    val rootLabel: String,
    val rootPath: String,
    val relativeDir: String,
    val mime: String
) {
    /** Human readable path in the original tree, including the storage volume. */
    val originLabel: String
        get() {
            if (relativeDir.isBlank()) return rootLabel
            val folders = relativeDir.split('/').filter { it.isNotBlank() }
            return if (folders.isEmpty()) rootLabel else rootLabel + " › " + folders.joinToString(" › ")
        }

    val parentPath: String get() = path.substringBeforeLast('/', "")
}

/** One row displayed in the list, either from the real tree or from the optimized tree. */
data class UiItem(
    val key: String,
    val kind: ItemKind,
    val name: String,
    val subtitle: String,
    val category: FileCategory? = null,
    val realPath: String? = null,
    val virtualPath: String? = null,
    val file: IndexedFile? = null,
    val isSystemFolder: Boolean = false,
    val isCategoryRoot: Boolean = false,
    val isVirtuallyMoved: Boolean = false,
    val size: Long = 0L,
    val lastModified: Long = 0L,
    @DrawableRes val iconRes: Int = R.drawable.ic_file
) {
    val isFolder: Boolean
        get() = kind == ItemKind.REAL_FOLDER || kind == ItemKind.VIRTUAL_FOLDER

    val isVirtual: Boolean
        get() = kind == ItemKind.VIRTUAL_FOLDER || kind == ItemKind.VIRTUAL_FILE

    /** Category roots and the conversation folders are navigable but not editable. */
    val canBeSelected: Boolean get() = !isSystemFolder
    val canRename: Boolean get() = !isSystemFolder
    val canDelete: Boolean get() = !isSystemFolder
    val canMove: Boolean get() = !isSystemFolder
}

/**
 * Alphabetical order used by every listing in the app. Case and accents are ignored
 * (pt-BR collation), so "Áudios" sorts together with the other A entries.
 */
object AlphaOrder : Comparator<String> {
    private val collator = Collator.getInstance(Locale("pt", "BR")).apply {
        strength = Collator.PRIMARY
    }

    override fun compare(a: String, b: String): Int =
        synchronized(collator) { collator.compare(a, b) }
}

object FileTypes {
    private val imageExtensions = setOf(
        "jpg", "jpeg", "jpe", "jfif", "png", "gif", "webp", "bmp", "heic", "heif",
        "avif", "jxl", "tif", "tiff", "svg", "ico", "dng", "raw", "cr2", "nef",
        "arw", "orf", "rw2", "tga", "psd"
    )
    private val videoExtensions = setOf(
        "mp4", "m4v", "mkv", "webm", "avi", "mov", "wmv", "flv", "f4v", "mpeg",
        "mpg", "mpe", "m2v", "m2ts", "mts", "ts", "vob", "ogv", "3g2", "3gpp",
        "rm", "rmvb", "asf", "divx", "xvid", "mxf", "wtv"
    )
    private val documentExtensions = setOf(
        "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "text", "md",
        "markdown", "rtf", "odt", "ods", "odp", "csv", "tsv", "epub", "mobi",
        "azw", "azw3", "djvu", "pages", "numbers", "key", "tex", "html", "htm",
        "xml", "json", "yaml", "yml", "log", "sql", "srt", "vtt", "ics"
    )
    private val audioExtensions = setOf(
        "mp3", "m4a", "m4b", "aac", "wav", "ogg", "oga", "opus", "flac",
        "amr", "awb", "wma", "mid", "midi", "mka", "3ga", "3gp", "caf", "aiff", "aif"
    )
    private val archiveExtensions = setOf(
        "zip", "rar", "7z", "tar", "gz", "gzip", "bz2", "xz", "tgz", "tbz",
        "iso", "cab", "lz", "lzma", "zst", "jar"
    )

    fun extensionOf(name: String): String = name.substringAfterLast('.', "").lowercase(Locale.ROOT)

    fun mimeOf(name: String): String {
        val ext = extensionOf(name)
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)?.let { return it }
        return when (ext) {
            "apk" -> "application/vnd.android.package-archive"
            "md", "markdown" -> "text/markdown"
            "heic" -> "image/heic"
            "heif" -> "image/heif"
            "avif" -> "image/avif"
            "opus" -> "audio/opus"
            "flac" -> "audio/flac"
            "m4a", "m4b" -> "audio/mp4"
            "amr" -> "audio/amr"
            "awb" -> "audio/amr-wb"
            "mka" -> "audio/x-matroska"
            "7z" -> "application/x-7z-compressed"
            "rar" -> "application/vnd.rar"
            "tgz", "gz", "gzip" -> "application/gzip"
            "xz" -> "application/x-xz"
            "zst" -> "application/zstd"
            "epub" -> "application/epub+zip"
            "djvu" -> "image/vnd.djvu"
            else -> "application/octet-stream"
        }
    }

    fun categoryOf(name: String, mime: String = mimeOf(name)): FileCategory {
        val ext = extensionOf(name)
        if (ext in imageExtensions) return FileCategory.IMAGES
        if (ext in videoExtensions) return FileCategory.VIDEOS
        if (ext in documentExtensions) return FileCategory.DOCUMENTS
        if (ext in audioExtensions) return FileCategory.AUDIO
        return when {
            mime.startsWith("image/") -> FileCategory.IMAGES
            mime.startsWith("video/") -> FileCategory.VIDEOS
            mime.startsWith("audio/") -> FileCategory.AUDIO
            mime == "application/pdf" -> FileCategory.DOCUMENTS
            mime.startsWith("text/") -> FileCategory.DOCUMENTS
            else -> FileCategory.OTHER
        }
    }

    fun isImage(name: String): Boolean =
        extensionOf(name) in imageExtensions || mimeOf(name).startsWith("image/")

    fun isVideo(name: String): Boolean =
        extensionOf(name) in videoExtensions || mimeOf(name).startsWith("video/")

    private val systemFileNames = setOf(
        "thumbs.db", "ehthumbs.db", "desktop.ini", ".ds_store", ".directory",
        ".nomedia", "autorun.inf", "boot.ini", "pagefile.sys", "hiberfil.sys",
        "swapfile.sys", "ntuser.dat", "system.ini", "win.ini"
    )

    private val systemFileExtensions = setOf(
        "tmp", "temp", "part", "crdownload", "download", "lock", "lck", "pid",
        "sys", "dll", "so", "dylib", "db", "db-shm", "db-wal", "sqlite",
        "sqlite3", "journal", "thumbdata", "thumbnails"
    )

    private val systemPathMarkers = listOf(
        "/.thumbnails/", "/lost.dir/", "/lost+found/", "/system volume information/",
        "/\$recycle.bin/", "/miui/.cache/", "/miui/backup/", "/.cache/"
    )

    /**
     * Files created and managed by the operating system or by other apps. They are hidden
     * from "Outros conteúdos" so the optimized tree shows only user content. Media inside
     * Android/media (for example WhatsApp audios) is preserved.
     */
    fun isSystemFile(path: String, name: String): Boolean {
        if (name.lowercase(Locale.ROOT) in systemFileNames) return true
        if (extensionOf(name) in systemFileExtensions) return true
        val normalized = path.lowercase(Locale.ROOT).replace('\\', '/')
        if (normalized.contains("/android/") && !normalized.contains("/android/media/")) {
            return true
        }
        return systemPathMarkers.any { normalized.contains(it) }
    }

    fun isArchive(name: String): Boolean = extensionOf(name) in archiveExtensions

    fun isApk(name: String): Boolean = extensionOf(name) == "apk"

    /**
     * Detects audio that came from a messaging app. Only used for audios so that the
     * optimized tree can place them in Áudios/Conversas/<app>.
     */
    fun conversationApp(path: String): String? {
        val p = path.lowercase(Locale.ROOT).replace('\\', '/')
        return when {
            p.contains("com.whatsapp.w4b") || p.contains("whatsapp business") -> "WhatsApp Business"
            p.contains("com.whatsapp") || p.contains("whatsapp") -> "WhatsApp"
            p.contains("org.telegram") || p.contains("telegram") -> "Telegram"
            p.contains("com.facebook.orca") || p.contains("/messenger/") -> "Messenger"
            p.contains("com.signal") || p.contains("/signal/") -> "Signal"
            p.contains("com.instagram") || p.contains("/instagram/") -> "Instagram"
            p.contains("com.discord") || p.contains("/discord/") -> "Discord"
            p.contains("com.snapchat") || p.contains("/snapchat/") -> "Snapchat"
            p.contains("com.skype") || p.contains("/skype/") -> "Skype"
            p.contains("com.viber") || p.contains("/viber/") -> "Viber"
            p.contains("com.tencent.mm") || p.contains("/wechat/") -> "WeChat"
            p.contains("jp.naver.line") || p.contains("/line/") -> "LINE"
            isVoiceNoteFolder(p) -> "Outros apps"
            else -> null
        }
    }

    private fun isVoiceNoteFolder(p: String): Boolean =
        p.contains("voice notes") || p.contains("voice-notes") || p.contains("voice_notes") ||
            p.contains("audio notes") || p.contains("audio-notes") || p.contains("/ptt/") ||
            p.contains("ptt-")

    fun formatSize(bytes: Long): String {
        if (bytes < 1024) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024) return String.format(Locale("pt", "BR"), "%.1f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024) return String.format(Locale("pt", "BR"), "%.1f MB", mb)
        val gb = mb / 1024.0
        return String.format(Locale("pt", "BR"), "%.2f GB", gb)
    }

    fun formatDate(timestamp: Long): String =
        SimpleDateFormat("dd/MM/yyyy HH:mm", Locale("pt", "BR")).format(Date(timestamp))

    fun plural(count: Int, singular: String, plural: String): String =
        if (count == 1) singular else plural
}

object UiIcons {
    @DrawableRes
    fun forCategory(category: FileCategory): Int = when (category) {
        FileCategory.IMAGES -> R.drawable.ic_image
        FileCategory.VIDEOS -> R.drawable.ic_video
        FileCategory.DOCUMENTS -> R.drawable.ic_document
        FileCategory.AUDIO -> R.drawable.ic_audio
        FileCategory.OTHER -> R.drawable.ic_archive
    }

    @DrawableRes
    fun forFile(category: FileCategory, name: String): Int = when (category) {
        FileCategory.IMAGES -> R.drawable.ic_image
        FileCategory.VIDEOS -> R.drawable.ic_video
        FileCategory.DOCUMENTS -> R.drawable.ic_document
        FileCategory.AUDIO -> R.drawable.ic_audio
        FileCategory.OTHER -> when {
            FileTypes.isArchive(name) -> R.drawable.ic_archive
            FileTypes.isApk(name) -> R.drawable.ic_box
            else -> R.drawable.ic_file
        }
    }
}
