package com.praxis.orbit.security

import android.content.Context
import net.zetetic.database.sqlcipher.SQLiteDatabase
import java.io.File

/**
 * Zero-data-loss plaintext SQLite -> SQLCipher encryption upgrader.
 * Ensures existing M0-M15 v1/v2/v3 databases on device are safely exported into
 * encrypted storage before Room opens them with SupportOpenHelperFactory.
 */
object VaultDatabaseCipherHelper {

    private val SQLITE_PLAINTEXT_HEADER = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)

    @Volatile
    private var nativeLoaded = false

    fun loadNativeLibrary() {
        if (!nativeLoaded) {
            synchronized(this) {
                if (!nativeLoaded) {
                    System.loadLibrary("sqlcipher")
                    nativeLoaded = true
                }
            }
        }
    }

    fun isPlaintextSqliteFile(dbFile: File): Boolean {
        if (!dbFile.exists() || dbFile.length() < SQLITE_PLAINTEXT_HEADER.size) return false
        val header = ByteArray(SQLITE_PLAINTEXT_HEADER.size)
        dbFile.inputStream().use { input ->
            val read = input.read(header)
            if (read < SQLITE_PLAINTEXT_HEADER.size) return false
        }
        return header.contentEquals(SQLITE_PLAINTEXT_HEADER)
    }

    @Synchronized
    fun ensureEncryptedDatabase(context: Context, dbName: String, passphraseAscii: String) {
        loadNativeLibrary()
        val dbFile = context.getDatabasePath(dbName)
        if (!isPlaintextSqliteFile(dbFile)) {
            return
        }

        val encryptedTemp = File(dbFile.parentFile, "$dbName.enc.tmp")
        if (encryptedTemp.exists()) {
            encryptedTemp.delete()
        }

        var plainDb: SQLiteDatabase? = null
        try {
            plainDb = SQLiteDatabase.openDatabase(
                dbFile.absolutePath,
                ByteArray(0),
                null,
                SQLiteDatabase.OPEN_READWRITE,
                null,
                null
            )
            // Merge any pending plaintext WAL frames before exporting
            plainDb.rawExecSQL("PRAGMA wal_checkpoint(TRUNCATE);")

            val escapedPath = encryptedTemp.absolutePath.replace("'", "''")
            val escapedKey = passphraseAscii.replace("'", "''")
            var userVersion = 0
            plainDb.rawQuery("PRAGMA user_version;", null).use { cursor ->
                if (cursor.moveToFirst()) {
                    userVersion = cursor.getInt(0)
                }
            }
            plainDb.rawExecSQL("ATTACH DATABASE '$escapedPath' AS encrypted KEY '$escapedKey';")
            plainDb.rawExecSQL("SELECT sqlcipher_export('encrypted');")
            plainDb.rawExecSQL("PRAGMA encrypted.user_version = $userVersion;")
            plainDb.rawExecSQL("DETACH DATABASE encrypted;")
            plainDb.close()
            plainDb = null
        } finally {
            plainDb?.close()
        }

        // Remove stale plaintext WAL/SHM files before swapping encrypted file in place
        File(dbFile.parentFile, "$dbName-wal").delete()
        File(dbFile.parentFile, "$dbName-shm").delete()
        File(dbFile.parentFile, "$dbName-journal").delete()

        if (!encryptedTemp.exists() || encryptedTemp.length() == 0L) {
            throw IllegalStateException("Failed to create encrypted Orbit vault database.")
        }

        if (dbFile.exists() && !dbFile.delete()) {
            throw IllegalStateException("Failed to replace plaintext Orbit database.")
        }
        if (!encryptedTemp.renameTo(dbFile)) {
            throw IllegalStateException("Failed to move encrypted database into place.")
        }
    }
}
