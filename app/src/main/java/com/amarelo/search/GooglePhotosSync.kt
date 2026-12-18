package com.amarelo.search

import android.content.Context
import java.util.Locale

/**
 * Acompanhamento da sincronização da galeria com o Google Fotos.
 *
 * O Android não expõe uma API pública que leia o estado interno de backup do app Google
 * Fotos (o estado vive nos dados privados dele e não existe coluna de backup no
 * MediaStore). Também não há como listar a biblioteca inteira da conta por API pública.
 * O que este app faz, sem acesso à internet:
 *  - conecta-se a uma conta Google do aparelho (escolhida no seletor do sistema);
 *  - verifica se o app Google Fotos está instalado;
 *  - mantém, por conta Google, o registro dos arquivos da galeria já entregues ao Google
 *    Fotos pelo botão "Sincronizar agora" (armazenado localmente no aparelho).
 *
 * Assim cada foto/vídeo mostra "Sincronizado" ou "Não sincronizado" sem inventar um
 * estado de backup que o sistema não fornece.
 */
class GooglePhotosSync(private val context: Context) {

    enum class State { SYNCED, UNSYNCED, NOT_APPLICABLE }

    data class Snapshot(
        val googlePhotosInstalled: Boolean,
        val connectedAccount: String?,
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

    fun connectedAccount(): String? =
        prefs.getString(KEY_ACCOUNT, null)?.takeIf { it.isNotBlank() }

    /**
     * Conecta (ou troca) a conta Google usada para acompanhar a sincronização. O primeiro
     * vínculo migra os registros da versão anterior para a conta escolhida.
     */
    fun setConnectedAccount(accountName: String) {
        val edit = prefs.edit()
        val accountKey = syncedKey(accountName)
        if (!prefs.contains(accountKey) && !prefs.getBoolean(KEY_LEGACY_MIGRATED, false)) {
            val legacy = prefs.getStringSet(KEY_SYNCED, emptySet())
                ?.toSet()
                .orEmpty()
            if (legacy.isNotEmpty()) edit.putStringSet(accountKey, legacy)
            edit.putBoolean(KEY_LEGACY_MIGRATED, true)
        }
        edit.putString(KEY_ACCOUNT, accountName).apply()
    }

    fun buildSnapshot(): Snapshot {
        val installed = isGooglePhotosInstalled()
        val account = connectedAccount()
        val key = if (account == null) KEY_SYNCED else syncedKey(account)
        val marked = prefs.getStringSet(key, emptySet())?.toSet().orEmpty()
        return Snapshot(
            googlePhotosInstalled = installed,
            connectedAccount = account,
            markedSynced = marked
        )
    }

    /** Marca os arquivos entregues ao Google Fotos na conta conectada. */
    fun markSynced(files: List<IndexedFile>): Set<String> {
        val account = connectedAccount()
        val key = if (account == null) KEY_SYNCED else syncedKey(account)
        val updated = (prefs.getStringSet(key, emptySet()) ?: emptySet())
            .toMutableSet()
        files.forEach { file -> updated.add(fingerprint(file)) }
        val stored = updated.toSet()
        prefs.edit().putStringSet(key, stored).apply()
        return stored
    }

    companion object {
        const val GOOGLE_PHOTOS_PACKAGE = "com.google.android.apps.photos"
        const val GOOGLE_ACCOUNT_TYPE = "com.google"
        private const val PREFS = "amarelo_google_photos_sync"
        private const val KEY_SYNCED = "synced_files"
        private const val KEY_ACCOUNT = "connected_google_account"
        private const val KEY_LEGACY_MIGRATED = "legacy_migrated"

        private fun syncedKey(accountName: String): String =
            "synced_files_" + accountName.lowercase(Locale.ROOT)

        fun isMedia(file: IndexedFile): Boolean =
            file.category == FileCategory.IMAGES ||
                file.category == FileCategory.VIDEOS ||
                FileTypes.isImage(file.name) ||
                FileTypes.isVideo(file.name)

        fun fingerprint(file: IndexedFile): String =
            "${file.path}|${file.size}|${file.lastModified}"
    }
}
