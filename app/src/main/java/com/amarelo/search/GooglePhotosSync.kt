package com.amarelo.search

import android.content.Context

/**
 * Best-effort Google Photos backup status.
 *
 * Android does not expose a public API that tells whether an individual file was uploaded
 * to Google Photos: the backup state lives inside the Google Photos app private data and
 * there is no backup flag in MediaStore. What this class can do is:
 *  - check whether Google Photos is installed;
 *  - remember the files that the user sent to Google Photos through "Sincronizar agora".
 *
 * The result is shown on every media card and drives the single global sync action.
 * Files are never reported as synced just because they are indexed by MediaStore, so the
 * app does not hide pending uploads behind a false positive.
 */
class GooglePhotosSync(private val context: Context) {

    enum class State { SYNCED, UNSYNCED, NOT_APPLICABLE }

    data class Snapshot(
        val googlePhotosInstalled: Boolean,
        val markedSynced: Set<String>
    ) {
        fun stateFor(file: IndexedFile): State {
            if (!isMedia(file)) return State.NOT_APPLICABLE
            if (!googlePhotosInstalled) return State.UNSYNCED
            if (markedSynced.contains(fingerprint(file))) return State.SYNCED
            return State.UNSYNCED
        }
    }

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isMedia(file: IndexedFile): Boolean =
        file.category == FileCategory.IMAGES ||
            file.category == FileCategory.VIDEOS ||
            FileTypes.isImage(file.name) ||
            FileTypes.isVideo(file.name)

    fun isGooglePhotosInstalled(): Boolean {
        return try {
            context.packageManager.getPackageInfo(GOOGLE_PHOTOS_PACKAGE, 0)
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun buildSnapshot(): Snapshot {
        val installed = isGooglePhotosInstalled()
        val marked = prefs.getStringSet(KEY_SYNCED, emptySet())?.toSet() ?: emptySet()
        return Snapshot(
            googlePhotosInstalled = installed,
            markedSynced = marked
        )
    }

    /** Marks files as handed off to Google Photos and returns the updated marker set. */
    fun markSynced(files: List<IndexedFile>): Set<String> {
        val updated = (prefs.getStringSet(KEY_SYNCED, emptySet()) ?: emptySet())
            .toMutableSet()
        files.forEach { file -> updated.add(fingerprint(file)) }
        prefs.edit().putStringSet(KEY_SYNCED, updated).apply()
        return updated
    }

    companion object {
        const val GOOGLE_PHOTOS_PACKAGE = "com.google.android.apps.photos"
        private const val PREFS = "amarelo_google_photos_sync"
        private const val KEY_SYNCED = "synced_files"

        fun isMedia(file: IndexedFile): Boolean =
            file.category == FileCategory.IMAGES ||
                file.category == FileCategory.VIDEOS ||
                FileTypes.isImage(file.name) ||
                FileTypes.isVideo(file.name)

        fun fingerprint(file: IndexedFile): String =
            "${file.path}|${file.size}|${file.lastModified}"
    }
}
