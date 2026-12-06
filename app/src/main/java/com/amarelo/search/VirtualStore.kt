package com.amarelo.search

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/** A folder that exists only in the optimized tree. */
data class VirtualFolder(
    val path: String,
    val name: String,
    val parent: String,
    val category: String,
    val system: Boolean = false
)

data class VirtualDeleteResult(
    val foldersDeleted: Int,
    val movesRemoved: Int
)

/**
 * Stores the user's virtual organization: folders that only exist in the optimized tree
 * and placement overrides for real files. No file contents are ever copied here.
 */
class VirtualStore(context: Context) : SQLiteOpenHelper(
    context.applicationContext,
    DB_NAME,
    null,
    DB_VERSION
) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE virtual_folders (
                path TEXT PRIMARY KEY,
                name TEXT NOT NULL,
                parent TEXT NOT NULL,
                category TEXT NOT NULL,
                created_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE virtual_moves (
                real_path TEXT PRIMARY KEY,
                dest TEXT NOT NULL,
                updated_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Schema is append-only for now. Future migrations go here.
    }

    fun folders(): List<VirtualFolder> {
        val result = ArrayList<VirtualFolder>()
        readableDatabase.rawQuery(
            "SELECT path, name, parent, category FROM virtual_folders ORDER BY created_at ASC",
            null
        ).use { cursor ->
            while (cursor.moveToNext()) {
                result.add(
                    VirtualFolder(
                        path = cursor.getString(0),
                        name = cursor.getString(1),
                        parent = cursor.getString(2),
                        category = cursor.getString(3)
                    )
                )
            }
        }
        return result
    }

    fun moves(): Map<String, String> {
        val result = HashMap<String, String>()
        readableDatabase.rawQuery("SELECT real_path, dest FROM virtual_moves", null).use { cursor ->
            while (cursor.moveToNext()) {
                result[cursor.getString(0)] = cursor.getString(1)
            }
        }
        return result
    }

    fun folderExists(path: String): Boolean {
        readableDatabase.rawQuery(
            "SELECT 1 FROM virtual_folders WHERE path = ? LIMIT 1",
            arrayOf(path)
        ).use { return it.moveToFirst() }
    }

    fun createFolder(parent: String, name: String): String {
        require(name.isNotBlank()) { "Informe um nome para a pasta." }
        require(!name.contains('/')) { "O nome não pode conter /." }
        val parentIsCategory = FileCategory.byFolderName(parent) != null
        if (!parentIsCategory && !folderExists(parent)) {
            throw IllegalArgumentException("A pasta de destino não existe.")
        }
        if (FileCategory.byFolderName(parent) == FileCategory.AUDIO && name == "Conversas") {
            throw IllegalArgumentException("“Conversas” é um nome reservado para os áudios de apps.")
        }
        val path = "$parent/$name"
        if (folderExists(path) || FileCategory.byFolderName(path) != null) {
            throw IllegalArgumentException("Já existe uma pasta com esse nome aqui.")
        }
        val values = ContentValues().apply {
            put("path", path)
            put("name", name)
            put("parent", parent)
            put("category", parent.substringBefore('/'))
            put("created_at", System.currentTimeMillis())
        }
        writableDatabase.insertOrThrow("virtual_folders", null, values)
        return path
    }

    /** Deletes virtual folders only. Files placed inside them return to their default folder. */
    fun deleteFolderTree(path: String): VirtualDeleteResult {
        val rows = folders()
        val affected = rows.filter { it.path == path || it.path.startsWith("$path/") }
        if (affected.isEmpty()) return VirtualDeleteResult(0, 0)
        val affectedPaths = affected.map { it.path }.toSet()
        val allMoves = moves()
        val movesToRemove = allMoves.filterValues { dest ->
            dest == path || dest.startsWith("$path/") || dest in affectedPaths
        }.keys
        val db = writableDatabase
        db.beginTransaction()
        try {
            affected.forEach { db.delete("virtual_folders", "path = ?", arrayOf(it.path)) }
            movesToRemove.forEach { db.delete("virtual_moves", "real_path = ?", arrayOf(it)) }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return VirtualDeleteResult(affected.size, movesToRemove.size)
    }

    /**
     * Moves a virtual folder subtree (used to rename or re-parent a virtual folder).
     * Real files keep their absolute paths; only virtual metadata changes.
     */
    fun moveFolderTree(oldPath: String, newPath: String): Int {
        if (oldPath == newPath) return 0
        if (newPath.startsWith("$oldPath/")) {
            throw IllegalArgumentException("Não é possível mover uma pasta para dentro dela mesma.")
        }
        if (!newPath.contains('/')) {
            throw IllegalArgumentException("Destino inválido.")
        }
        val newParent = newPath.substringBeforeLast('/')
        val rows = folders()
        val affected = rows.filter { it.path == oldPath || it.path.startsWith("$oldPath/") }
        if (affected.isEmpty()) return 0
        val affectedPaths = affected.map { it.path }.toSet()
        val parentIsCategory = FileCategory.byFolderName(newParent) != null
        if (!parentIsCategory) {
            val parentRow = rows.firstOrNull { it.path == newParent }
            if (parentRow == null || parentRow.path in affectedPaths) {
                throw IllegalArgumentException("A pasta de destino não existe.")
            }
        }
        if (rows.any { it.path == newPath && it.path !in affectedPaths }) {
            throw IllegalArgumentException("Já existe uma pasta com esse nome no destino.")
        }
        val mapping = affected.associate { it.path to newPath + it.path.removePrefix(oldPath) }
        val existingMoves = moves()
        val db = writableDatabase
        db.beginTransaction()
        try {
            affected.forEach { db.delete("virtual_folders", "path = ?", arrayOf(it.path)) }
            affected.forEach { row ->
                val updatedPath = mapping.getValue(row.path)
                val updatedParent = if (row.path == oldPath) newParent
                else mapping[row.parent] ?: row.parent
                val values = ContentValues().apply {
                    put("path", updatedPath)
                    put("name", row.name)
                    put("parent", updatedParent)
                    put("category", updatedPath.substringBefore('/'))
                    put("created_at", System.currentTimeMillis())
                }
                db.insertOrThrow("virtual_folders", null, values)
            }
            existingMoves.forEach { (realPath, dest) ->
                if (dest == oldPath || dest.startsWith("$oldPath/")) {
                    val updatedDest = newPath + dest.removePrefix(oldPath)
                    val values = ContentValues().apply { put("dest", updatedDest) }
                    db.update("virtual_moves", values, "real_path = ?", arrayOf(realPath))
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return affected.size
    }

    fun setMove(realPath: String, dest: String) {
        val values = ContentValues().apply {
            put("real_path", realPath)
            put("dest", dest)
            put("updated_at", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict(
            "virtual_moves",
            null,
            values,
            SQLiteDatabase.CONFLICT_REPLACE
        )
    }

    fun removeMoves(realPaths: Collection<String>) {
        if (realPaths.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            realPaths.forEach { db.delete("virtual_moves", "real_path = ?", arrayOf(it)) }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun removeMovesUnder(realPath: String) {
        val prefix = realPath.trimEnd('/') + "/"
        val toRemove = moves().keys.filter { it == realPath || it.startsWith(prefix) }
        removeMoves(toRemove)
    }

    /** Keeps placement overrides in sync when a real file/folder is renamed or moved. */
    fun remapRealPaths(oldPath: String, newPath: String) {
        val oldClean = oldPath.trimEnd('/')
        val prefix = "$oldClean/"
        val entries = moves()
        val db = writableDatabase
        db.beginTransaction()
        try {
            entries.forEach { (realPath, dest) ->
                if (realPath == oldClean || realPath.startsWith(prefix)) {
                    val updated = newPath + realPath.removePrefix(oldClean)
                    db.delete("virtual_moves", "real_path = ?", arrayOf(realPath))
                    val values = ContentValues().apply {
                        put("real_path", updated)
                        put("dest", dest)
                        put("updated_at", System.currentTimeMillis())
                    }
                    db.insertWithOnConflict(
                        "virtual_moves",
                        null,
                        values,
                        SQLiteDatabase.CONFLICT_REPLACE
                    )
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    companion object {
        private const val DB_NAME = "amarelo_virtual.db"
        private const val DB_VERSION = 1
    }
}
