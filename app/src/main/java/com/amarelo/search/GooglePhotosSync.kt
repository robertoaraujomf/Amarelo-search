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
 *  - para cada mídia, verifica se aquele arquivo exato (caminho, tamanho e modificação)
 *    já foi entregue ao Google Fotos pela conta conectada, usando um registro local;
 *  - quando não há confirmação, mostra "Não verificado" em vez de afirmar "Não
 *    sincronizado". Assim o app nunca diz que algo não está no Google Fotos sem ter
 *    pesquisado o que é possível pesquisar no próprio aparelho.
 */
class GooglePhotosSync(private val context: Context) {

    enum class State { SYNCED, UNVERIFIED, NOT_APPLICABLE }

    data class Snapshot(
        val googlePhotosInstalled: Boolean,
        val connectedAccount: String?,
        val markedSynced: Set<String>
    ) {
        /**
         * Confirma o estado de um item específico. Só retorna SYNCED quando há uma conta
         * conectada e o registro local contém a impressão digital exata deste arquivo;
         * qualquer outra situação (sem conta, nunca entregue ou arquivo alterado) fica
         * como UNVERIFIED, nunca como "não sincronizado".
         */
        fun stateFor(file: IndexedFile): State {
            if (!isMedia(file)) return State.NOT_APPLICABLE
            if (connectedAccount == null) return State.UNVERIFIED
            if (markedSynced.contains(fingerprint(file))) return State.SYNCED
            return State.UNVERIFIED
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
        val marked = if (account == null) {
            emptySet()
        } else {
            prefs.getStringSet(syncedKey(account), emptySet())?.toSet().orEmpty()
        }
        return Snapshot(
            googlePhotosInstalled = installed,
            connectedAccount = account,
            markedSynced = marked
        )
    }

    /** Marca os arquivos entregues ao Google Fotos na conta conectada. */
    fun markSynced(files: List<IndexedFile>): Set<String> {
        val account = connectedAccount() ?: return emptySet()
        val key = syncedKey(account)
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
