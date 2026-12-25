package com.praxis.orbit.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase as AndroidPlainSqliteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.praxis.orbit.security.VaultDatabaseCipherHelper
import com.praxis.orbit.security.VaultKeyManager
import kotlinx.coroutines.runBlocking
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VaultMigrationInstrumentedTest {

    private val testDbName = "orbit_phase_a_migration_test.db"

    @After
    fun cleanup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(testDbName)
    }

    @Test
    fun migratesPlaintextV3DatabaseToEncryptedV4SqlCipherWithoutDataLoss() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(testDbName)
        val dbFile = context.getDatabasePath(testDbName)
        dbFile.parentFile?.mkdirs()

        // 1. Seed a real plaintext v3 SQLite DB (identical to existing M15 app DB on phone)
        val plainDb = AndroidPlainSqliteDatabase.openOrCreateDatabase(dbFile, null)
        plainDb.execSQL("PRAGMA user_version = 3;")
        plainDb.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `tasks` (
                `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                `title` TEXT NOT NULL,
                `dateIso` TEXT,
                `startTime` TEXT,
                `durationMinutes` INTEGER,
                `actionType` TEXT NOT NULL,
                `status` TEXT NOT NULL,
                `createdAtEpochMs` INTEGER NOT NULL
            )
            """.trimIndent()
        )
        plainDb.execSQL(
            "CREATE TABLE IF NOT EXISTS `conversation_sessions` (`sessionId` TEXT NOT NULL, `title` TEXT NOT NULL, `createdAtEpochMs` INTEGER NOT NULL, `updatedAtEpochMs` INTEGER NOT NULL, `activeIntent` TEXT, `pendingClarification` TEXT, PRIMARY KEY(`sessionId`))"
        )
        plainDb.execSQL(
            "CREATE TABLE IF NOT EXISTS `conversation_messages` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `sessionId` TEXT NOT NULL, `role` TEXT NOT NULL, `content` TEXT NOT NULL, `intent` TEXT, `timestampEpochMs` INTEGER NOT NULL, FOREIGN KEY(`sessionId`) REFERENCES `conversation_sessions`(`sessionId`) ON DELETE CASCADE)"
        )
        plainDb.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_conversation_messages_sessionId_timestampEpochMs` ON `conversation_messages` (`sessionId`, `timestampEpochMs`)"
        )
        plainDb.execSQL(
            "CREATE TABLE IF NOT EXISTS `memory_entries` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `category` TEXT NOT NULL, `subject` TEXT NOT NULL, `content` TEXT NOT NULL, `source` TEXT NOT NULL, `createdAtEpochMs` INTEGER NOT NULL)"
        )
        plainDb.execSQL(
            "CREATE VIRTUAL TABLE IF NOT EXISTS `memory_entries_fts` USING FTS4(`subject`, `content`, `category`, content=`memory_entries`)"
        )

        plainDb.execSQL(
            "INSERT INTO `tasks` (`title`, `dateIso`, `startTime`, `durationMinutes`, `actionType`, `status`, `createdAtEpochMs`) VALUES ('Dentist', '2026-12-12', '13:00', 30, 'CALENDAR_EVENT', 'EXECUTED', 1000)"
        )
        plainDb.execSQL(
            "INSERT INTO `conversation_sessions` (`sessionId`, `title`, `createdAtEpochMs`, `updatedAtEpochMs`) VALUES ('default-session', 'Orbit', 1000, 1000)"
        )
        plainDb.execSQL(
            "INSERT INTO `conversation_messages` (`sessionId`, `role`, `content`, `timestampEpochMs`) VALUES ('default-session', 'user', 'My bank PIN is preserved', 1000)"
        )
        plainDb.execSQL(
            "INSERT INTO `memory_entries` (`category`, `subject`, `content`, `source`, `createdAtEpochMs`) VALUES ('fact', 'Friend', 'Amit prefers black coffee', 'manual', 1000)"
        )
        plainDb.execSQL("INSERT INTO `memory_entries_fts`(`memory_entries_fts`) VALUES('rebuild')")
        plainDb.close()

        assertTrue(VaultDatabaseCipherHelper.isPlaintextSqliteFile(dbFile))

        // 2. Run zero-data-loss SQLCipher export
        val passphrase = VaultKeyManager.getOrCreateDatabasePassphrase(context)
        VaultDatabaseCipherHelper.ensureEncryptedDatabase(context, testDbName, passphrase)
        assertFalse("Database file must no longer be plaintext SQLite", VaultDatabaseCipherHelper.isPlaintextSqliteFile(dbFile))

        // 3. Open with Room + SupportOpenHelperFactory + MIGRATION_3_4 and verify v3 data survived + v4 graph works
        val encryptedDb = Room.databaseBuilder(context, TaskDatabase::class.java, testDbName)
            .openHelperFactory(SupportOpenHelperFactory(passphrase.toByteArray(Charsets.UTF_8)))
            .addMigrations(TaskDatabase.MIGRATION_1_2, TaskDatabase.MIGRATION_2_3, TaskDatabase.MIGRATION_3_4)
            .build()

        try {
            val tasks = encryptedDb.taskDao().getAllTasks()
            assertEquals(1, tasks.size)
            assertEquals("Dentist", tasks[0].title)
            assertEquals("NONE", tasks[0].conflictStatus)

            val msgs = encryptedDb.conversationDao().getRecentMessagesDesc("default-session", 5)
            assertEquals(1, msgs.size)
            assertEquals("My bank PIN is preserved", msgs[0].content)

            val fts = encryptedDb.memoryDao().searchFts("coffee*", 5)
            assertEquals(1, fts.size)
            assertEquals("Amit prefers black coffee", fts[0].content)

            // Verify new v4 Knowledge Graph tables work cleanly
            val personId = encryptedDb.knowledgeGraphDao().upsertPerson(
                PersonEntity(
                    fullName = "Amit Sharma",
                    normalizedName = "amit sharma",
                    birthdayMmDd = "10-14",
                    updatedAtEpochMs = 2000L
                )
            )
            encryptedDb.knowledgeGraphDao().insertInteraction(
                PersonInteractionEntity(
                    personId = personId,
                    interactionType = "gift_given",
                    summary = "Titan Watch",
                    occasion = "Diwali",
                    occurredAtEpochMs = 1500L,
                    createdAtEpochMs = 2000L
                )
            )
            assertEquals(1, encryptedDb.knowledgeGraphDao().getPeopleWithBirthdaysIn(listOf("10-14")).size)
            assertEquals(1, encryptedDb.knowledgeGraphDao().getInteractionsForPerson(personId).size)
        } finally {
            encryptedDb.close()
        }
    }
}
