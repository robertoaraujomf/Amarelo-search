package com.amarelo.search

import java.util.Locale

/**
 * Decides which real files are app-private state instead of user content.
 *
 * The optimized tree must show only files the user created or downloaded. Messaging
 * apps and other apps keep databases, preferences, caches, logs, backups and encryption
 * keys in predictable names and folders; those are filtered out here. Nothing is deleted
 * or modified: the original tree still shows every file.
 */
object ContentFilter {

    /**
     * Extensions that almost always hold app state, databases or key material. They are
     * hidden anywhere on the storage, because a user rarely downloads one as content.
     */
    private val privateExtensions = setOf(
        // Encrypted databases and key material.
        "crypt", "crypt12", "crypt13", "crypt14", "crypt15", "crypt16",
        "enc", "encrypted", "aes", "des", "gpg", "pgp", "asc",
        "key", "pem", "p12", "pfx", "jks", "keystore", "bks", "der", "csr",
        // Databases and their side files.
        "db", "db-shm", "db-wal", "db-journal", "sqlite", "sqlite3", "realm",
        "journal", "wal", "shm",
        // Preferences and lock/session state.
        "prefs", "lock", "lck", "pid"
    )

    /**
     * Configuration files. They are only hidden inside app-managed areas, so a
     * user-downloaded .xml, .json or .pdf in Downloads/Documents keeps showing.
     */
    private val configExtensions = setOf(
        "xml", "json", "yaml", "yml", "ini", "conf", "cfg", "toml",
        "properties", "prefs", "log"
    )

    /** Folders that hold only app state inside an app-managed area. */
    private val privatePathSegments = listOf(
        "/databases/", "/backups/", "/cache/", "/caches/", "/logs/", "/log/",
        "/shared_prefs/", "/code_cache/", "/no_backup/", "/app_webview/",
        "/.trash/", "/.statuses/", "/.shared/", "/axolotl/",
        "/crash/", "/tombstones/", "/app_/"
    )

    /**
     * Folders/package paths created by apps. Inside them the config and private
     * folder rules above apply. Media inside them (photos, videos, audio, documents)
     * is still shown, because that is content the user received or saved.
     */
    private val appAreaMarkers = listOf(
        "/android/media/",
        "/whatsapp/", "/whatsapp business/",
        "/telegram/", "/signal/", "/messenger/", "/instagram/",
        "/discord/", "/snapchat/", "/viber/", "/wechat/", "/skype/",
        "/tiktok/", "/facebook/"
    )

    /** Names used by app databases/keys even when they have no extension. */
    private val privateNamePrefixes = listOf(
        "msgstore", "wa.db", "signal-backup"
    )

    fun isHiddenFromOptimizedTree(path: String, name: String): Boolean {
        if (FileTypes.isSystemFile(path, name)) return true

        val normalized = path.lowercase(Locale.ROOT).replace('\\', '/')
        val lowerName = name.lowercase(Locale.ROOT)
        val extension = FileTypes.extensionOf(name)

        if (extension in privateExtensions) return true
        if (lowerName == "key" || lowerName == "axolotl") return true
        if (privateNamePrefixes.any { lowerName.startsWith(it) }) return true

        val insideAppArea = appAreaMarkers.any { normalized.contains(it) }
        if (!insideAppArea) return false

        if (privatePathSegments.any { normalized.contains(it) }) return true
        if (extension in configExtensions) return true
        return false
    }
}
