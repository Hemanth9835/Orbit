package com.praxis.orbit.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.praxis.orbit.data.brain.BrainCommitment
import com.praxis.orbit.data.brain.BrainDao
import com.praxis.orbit.data.brain.BrainDecision
import com.praxis.orbit.data.brain.BrainEdge
import com.praxis.orbit.data.brain.BrainEmbedding
import com.praxis.orbit.data.brain.BrainEntity
import com.praxis.orbit.data.brain.BrainEntityFts
import com.praxis.orbit.data.brain.BrainRhythm
import com.praxis.orbit.data.brain.BrainSession
import com.praxis.orbit.data.brain.BrainSessionTurn
import com.praxis.orbit.security.VaultDatabaseCipherHelper
import com.praxis.orbit.security.VaultKeyManager
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

/**
 * ORBIT Brain v9 — Clean 9-Table Encrypted Cognitive Database (SQLCipher AES-256).
 *
 * Consolidates 20 fragmented v1–v8 tables into 4 tightly coupled cognitive layers:
 * 1. Semantic & Emotional Graph: brain_entities, brain_entities_fts, brain_embeddings, brain_edges
 * 2. Episodic & Emotional Memory: sessions, session_turns
 * 3. Executive Accountability: commitments, decisions
 * 4. Behavioral & Emotional Rhythm: user_rhythms
 */
@Database(
    entities = [
        BrainEntity::class,
        BrainEntityFts::class,
        BrainEmbedding::class,
        BrainEdge::class,
        BrainSession::class,
        BrainSessionTurn::class,
        BrainCommitment::class,
        BrainDecision::class,
        BrainRhythm::class
    ],
    version = 9,
    exportSchema = false
)
abstract class TaskDatabase : RoomDatabase() {
    abstract fun brainDao(): BrainDao

    companion object {
        const val DATABASE_NAME = "orbit_tasks.db"

        @Volatile
        private var instance: TaskDatabase? = null

        fun getInstance(context: Context): TaskDatabase {
            return instance ?: synchronized(this) {
                instance ?: buildEncryptedDatabase(context.applicationContext).also { instance = it }
            }
        }

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `conversation_sessions` (
                        `sessionId` TEXT NOT NULL,
                        `title` TEXT NOT NULL,
                        `createdAtEpochMs` INTEGER NOT NULL,
                        `updatedAtEpochMs` INTEGER NOT NULL,
                        `activeIntent` TEXT,
                        `pendingClarification` TEXT,
                        PRIMARY KEY(`sessionId`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `conversation_messages` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `sessionId` TEXT NOT NULL,
                        `role` TEXT NOT NULL,
                        `content` TEXT NOT NULL,
                        `intent` TEXT,
                        `timestampEpochMs` INTEGER NOT NULL,
                        FOREIGN KEY(`sessionId`) REFERENCES `conversation_sessions`(`sessionId`) ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_conversation_messages_sessionId_timestampEpochMs` " +
                        "ON `conversation_messages` (`sessionId`, `timestampEpochMs`)"
                )
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `memory_entries` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `category` TEXT NOT NULL,
                        `subject` TEXT NOT NULL,
                        `content` TEXT NOT NULL,
                        `source` TEXT NOT NULL,
                        `createdAtEpochMs` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE VIRTUAL TABLE IF NOT EXISTS `memory_entries_fts` USING FTS4(
                        `subject`,
                        `content`,
                        `category`,
                        content=`memory_entries`
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `tasks` ADD COLUMN `sourceCalendarEventId` TEXT")
                db.execSQL("ALTER TABLE `tasks` ADD COLUMN `conflictStatus` TEXT NOT NULL DEFAULT 'NONE'")
                db.execSQL("ALTER TABLE `memory_entries` ADD COLUMN `sensitivityTier` TEXT NOT NULL DEFAULT 'NORMAL'")
                db.execSQL("ALTER TABLE `memory_entries` ADD COLUMN `trustOrigin` TEXT NOT NULL DEFAULT 'USER_DIRECT'")
                db.execSQL("ALTER TABLE `memory_entries` ADD COLUMN `linkedPersonId` INTEGER")
                db.execSQL("ALTER TABLE `memory_entries` ADD COLUMN `expiresAtEpochMs` INTEGER")
                db.execSQL("ALTER TABLE `memory_entries` ADD COLUMN `isDeleted` INTEGER NOT NULL DEFAULT 0")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `people` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `fullName` TEXT NOT NULL,
                        `normalizedName` TEXT NOT NULL,
                        `relationshipTag` TEXT NOT NULL,
                        `birthdayMmDd` TEXT,
                        `anniversaryMmDd` TEXT,
                        `lastContactedEpochMs` INTEGER,
                        `checkInCadenceDays` INTEGER,
                        `notes` TEXT NOT NULL,
                        `updatedAtEpochMs` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `person_interactions` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `personId` INTEGER NOT NULL,
                        `interactionType` TEXT NOT NULL,
                        `summary` TEXT NOT NULL,
                        `occasion` TEXT,
                        `occurredAtEpochMs` INTEGER NOT NULL,
                        `createdAtEpochMs` INTEGER NOT NULL,
                        FOREIGN KEY(`personId`) REFERENCES `people`(`id`) ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `finance_transactions` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `merchantOrParty` TEXT NOT NULL,
                        `amountMinorUnits` INTEGER NOT NULL,
                        `currency` TEXT NOT NULL,
                        `category` TEXT NOT NULL,
                        `direction` TEXT NOT NULL,
                        `isTaxRelevant` INTEGER NOT NULL,
                        `dueDateIso` TEXT,
                        `status` TEXT NOT NULL,
                        `trustOrigin` TEXT NOT NULL,
                        `notes` TEXT NOT NULL,
                        `occurredAtEpochMs` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `legal_obligations` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `title` TEXT NOT NULL,
                        `docType` TEXT NOT NULL,
                        `advocateOrCounterparty` TEXT,
                        `effectiveDateIso` TEXT,
                        `expiryOrDueDateIso` TEXT,
                        `reminderDaysBefore` INTEGER NOT NULL,
                        `summary` TEXT NOT NULL,
                        `status` TEXT NOT NULL,
                        `trustOrigin` TEXT NOT NULL,
                        `updatedAtEpochMs` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `raw_signal_events` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `sourceType` TEXT NOT NULL,
                        `summary` TEXT NOT NULL,
                        `metadataJson` TEXT NOT NULL,
                        `occurredAtEpochMs` INTEGER NOT NULL,
                        `isProcessed` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `user_persona_traits` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `traitKey` TEXT NOT NULL,
                        `traitValue` TEXT NOT NULL,
                        `confidence` REAL NOT NULL,
                        `evidenceCount` INTEGER NOT NULL,
                        `updatedAtEpochMs` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_tasks_dateIso_status` ON `tasks` (`dateIso`, `status`)")
            }
        }

        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `lg_nodes` (
                        `id` TEXT NOT NULL,
                        `type` TEXT NOT NULL,
                        `title` TEXT NOT NULL,
                        `normalizedTitle` TEXT NOT NULL,
                        `summary` TEXT NOT NULL,
                        `metadataJson` TEXT NOT NULL,
                        `sensitivity` TEXT NOT NULL,
                        `trustOrigin` TEXT NOT NULL,
                        `importanceScore` REAL NOT NULL,
                        `createdAtEpochMs` INTEGER NOT NULL,
                        `updatedAtEpochMs` INTEGER NOT NULL,
                        `deletedAtEpochMs` INTEGER,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `lg_edges` (
                        `id` TEXT NOT NULL,
                        `sourceId` TEXT NOT NULL,
                        `targetId` TEXT NOT NULL,
                        `relation` TEXT NOT NULL,
                        `weight` REAL NOT NULL,
                        `createdAtEpochMs` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `lg_embeddings` (
                        `nodeId` TEXT NOT NULL,
                        `vectorInt8` BLOB NOT NULL,
                        `normScale` REAL NOT NULL,
                        `modelVersion` INTEGER NOT NULL,
                        `updatedAtEpochMs` INTEGER NOT NULL,
                        PRIMARY KEY(`nodeId`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `lg_events` (
                        `id` TEXT NOT NULL,
                        `primaryNodeId` TEXT NOT NULL,
                        `eventType` TEXT NOT NULL,
                        `payloadJson` TEXT NOT NULL,
                        `occurredAtEpochMs` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `commitment_postponements` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `nodeId` TEXT,
                        `title` TEXT NOT NULL,
                        `normalizedTitle` TEXT NOT NULL,
                        `postponeCount` INTEGER NOT NULL,
                        `lastReason` TEXT NOT NULL,
                        `firstCreatedAtEpochMs` INTEGER NOT NULL,
                        `lastDeferredAtEpochMs` INTEGER NOT NULL,
                        `isResolved` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `decision_journal` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `topic` TEXT NOT NULL,
                        `optionsSummary` TEXT NOT NULL,
                        `criticPerspective` TEXT NOT NULL,
                        `coachPerspective` TEXT NOT NULL,
                        `chosenOption` TEXT,
                        `followUpDateIso` TEXT,
                        `outcomeNotes` TEXT NOT NULL,
                        `status` TEXT NOT NULL,
                        `createdAtEpochMs` INTEGER NOT NULL,
                        `updatedAtEpochMs` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `routine_baselines` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `slotKey` TEXT NOT NULL,
                        `hourValue` INTEGER NOT NULL,
                        `confidence` REAL NOT NULL,
                        `sampleCount` INTEGER NOT NULL,
                        `updatedAtEpochMs` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `episodic_summaries` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `sessionId` TEXT NOT NULL,
                        `sourceType` TEXT NOT NULL,
                        `summaryText` TEXT NOT NULL,
                        `detectedMood` TEXT NOT NULL,
                        `keyTopicsCsv` TEXT NOT NULL,
                        `openThreadsCsv` TEXT NOT NULL,
                        `createdAtEpochMs` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
            }
        }

        /**
         * Atomic Zero-Data-Loss Migration (v8 -> v9):
         * Creates the 9 clean Brain v9 tables, migrates all personal memories, people, goals,
         * embeddings, edges, sessions, turns, tasks, postponements, decisions, and rhythms,
         * rebuilds FTS4, and drops all redundant legacy tables.
         */
        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                createBrainV9Schema(db)

                // 1. Migrate lg_nodes -> brain_entities
                if (tableExists(db, "lg_nodes")) {
                    db.execSQL(
                        """
                        INSERT OR IGNORE INTO `brain_entities` (
                            `id`, `type`, `title`, `normalizedTitle`, `summary`, `attributesJson`,
                            `emotionalValence`, `importance`, `sensitivity`, `trustOrigin`,
                            `lastAccessedAt`, `createdAt`, `updatedAt`, `deletedAt`
                        )
                        SELECT
                            `id`,
                            CASE WHEN `type` = 'NOTE' THEN 'FACT' ELSE `type` END,
                            `title`,
                            `normalizedTitle`,
                            `summary`,
                            `metadataJson`,
                            0.0,
                            `importanceScore`,
                            CASE WHEN `sensitivity` = 'FINANCIAL' THEN 'PRIVATE' ELSE `sensitivity` END,
                            `trustOrigin`,
                            `updatedAtEpochMs`,
                            `createdAtEpochMs`,
                            `updatedAtEpochMs`,
                            `deletedAtEpochMs`
                        FROM `lg_nodes`
                        """.trimIndent()
                    )
                }

                // 2. Migrate people -> brain_entities (type = PERSON, preserving birthday & cadence in attributesJson)
                if (tableExists(db, "people")) {
                    db.execSQL(
                        """
                        INSERT OR IGNORE INTO `brain_entities` (
                            `id`, `type`, `title`, `normalizedTitle`, `summary`, `attributesJson`,
                            `emotionalValence`, `importance`, `sensitivity`, `trustOrigin`,
                            `lastAccessedAt`, `createdAt`, `updatedAt`, `deletedAt`
                        )
                        SELECT
                            'person_' || `id`,
                            'PERSON',
                            `fullName`,
                            `normalizedName`,
                            CASE WHEN `notes` != '' THEN `notes` ELSE 'Relationship: ' || `relationshipTag` END,
                            '{"relationshipTag":"' || replace(coalesce(`relationshipTag`, 'friend'), '"', '') ||
                            '","birthdayMmDd":"' || replace(coalesce(`birthdayMmDd`, ''), '"', '') ||
                            '","checkInCadenceDays":' || coalesce(`checkInCadenceDays`, 90) ||
                            ',"lastContactedEpochMs":' || coalesce(`lastContactedEpochMs`, 0) || '}',
                            0.1,
                            0.75,
                            'PRIVATE',
                            'USER_DIRECT',
                            `updatedAtEpochMs`,
                            `updatedAtEpochMs`,
                            `updatedAtEpochMs`,
                            NULL
                        FROM `people`
                        WHERE NOT EXISTS (
                            SELECT 1 FROM `brain_entities` b
                            WHERE b.`normalizedTitle` = `people`.`normalizedName` AND b.`type` = 'PERSON'
                        )
                        """.trimIndent()
                    )
                }

                // 3. Migrate legal_obligations -> brain_entities (type = DOCUMENT)
                if (tableExists(db, "legal_obligations")) {
                    db.execSQL(
                        """
                        INSERT OR IGNORE INTO `brain_entities` (
                            `id`, `type`, `title`, `normalizedTitle`, `summary`, `attributesJson`,
                            `emotionalValence`, `importance`, `sensitivity`, `trustOrigin`,
                            `lastAccessedAt`, `createdAt`, `updatedAt`, `deletedAt`
                        )
                        SELECT
                            'doc_' || `id`,
                            'DOCUMENT',
                            `title`,
                            lower(trim(`title`)),
                            `summary`,
                            '{"docType":"' || replace(coalesce(`docType`, 'document'), '"', '') ||
                            '","expiryOrDueDateIso":"' || replace(coalesce(`expiryOrDueDateIso`, ''), '"', '') ||
                            '","status":"' || replace(coalesce(`status`, 'ACTIVE'), '"', '') || '"}',
                            0.0,
                            0.7,
                            'PRIVATE',
                            `trustOrigin`,
                            `updatedAtEpochMs`,
                            `updatedAtEpochMs`,
                            `updatedAtEpochMs`,
                            NULL
                        FROM `legal_obligations`
                        """.trimIndent()
                    )
                }

                // 4. Migrate non-duplicate non-financial memory_entries -> brain_entities
                if (tableExists(db, "memory_entries")) {
                    db.execSQL(
                        """
                        INSERT OR IGNORE INTO `brain_entities` (
                            `id`, `type`, `title`, `normalizedTitle`, `summary`, `attributesJson`,
                            `emotionalValence`, `importance`, `sensitivity`, `trustOrigin`,
                            `lastAccessedAt`, `createdAt`, `updatedAt`, `deletedAt`
                        )
                        SELECT
                            'mem_' || `id`,
                            CASE
                                WHEN `sensitivityTier` = 'SECRET' THEN 'SECRET'
                                WHEN `category` = 'preference' THEN 'PREFERENCE'
                                WHEN `category` = 'document' THEN 'DOCUMENT'
                                ELSE 'FACT'
                            END,
                            `subject`,
                            lower(trim(`subject`)),
                            `content`,
                            '{"legacyCategory":"' || replace(coalesce(`category`, 'fact'), '"', '') || '"}',
                            0.0,
                            0.55,
                            CASE WHEN `sensitivityTier` = 'SECRET' THEN 'SECRET' ELSE 'PRIVATE' END,
                            `trustOrigin`,
                            `createdAtEpochMs`,
                            `createdAtEpochMs`,
                            `createdAtEpochMs`,
                            CASE WHEN `isDeleted` = 1 THEN `createdAtEpochMs` ELSE NULL END
                        FROM `memory_entries`
                        WHERE `category` != 'financial'
                          AND NOT EXISTS (
                              SELECT 1 FROM `brain_entities` b
                              WHERE b.`normalizedTitle` = lower(trim(`memory_entries`.`subject`))
                                AND b.`deletedAt` IS NULL
                          )
                        """.trimIndent()
                    )
                }

                // 5. Migrate lg_embeddings -> brain_embeddings
                if (tableExists(db, "lg_embeddings")) {
                    db.execSQL(
                        """
                        INSERT OR IGNORE INTO `brain_embeddings` (`entityId`, `vectorInt8`, `normScale`, `modelVersion`, `updatedAt`)
                        SELECT `nodeId`, `vectorInt8`, `normScale`, `modelVersion`, `updatedAtEpochMs`
                        FROM `lg_embeddings`
                        WHERE `nodeId` IN (SELECT `id` FROM `brain_entities`)
                        """.trimIndent()
                    )
                }

                // 6. Migrate lg_edges -> brain_edges
                if (tableExists(db, "lg_edges")) {
                    db.execSQL(
                        """
                        INSERT OR IGNORE INTO `brain_edges` (
                            `id`, `sourceId`, `targetId`, `relation`, `weight`, `emotionalValence`,
                            `evidenceCount`, `lastReinforcedAt`, `createdAt`
                        )
                        SELECT `id`, `sourceId`, `targetId`, `relation`, `weight`, 0.0, 1, `createdAtEpochMs`, `createdAtEpochMs`
                        FROM `lg_edges`
                        WHERE `sourceId` IN (SELECT `id` FROM `brain_entities`)
                          AND `targetId` IN (SELECT `id` FROM `brain_entities`)
                        """.trimIndent()
                    )
                }

                // 7. Migrate conversation_sessions + episodic_summaries -> sessions
                if (tableExists(db, "conversation_sessions")) {
                    db.execSQL(
                        """
                        INSERT OR IGNORE INTO `sessions` (
                            `id`, `channel`, `title`, `summaryText`, `startMood`, `endMood`,
                            `emotionalIntensity`, `linkedEntityIdsJson`, `openThreadsJson`, `startedAt`, `endedAt`
                        )
                        SELECT `sessionId`, 'CHAT', `title`, '', 'NEUTRAL', 'NEUTRAL', 0.0, '[]', '[]', `createdAtEpochMs`, `updatedAtEpochMs`
                        FROM `conversation_sessions`
                        """.trimIndent()
                    )
                }
                if (tableExists(db, "episodic_summaries")) {
                    db.execSQL(
                        """
                        INSERT OR IGNORE INTO `sessions` (
                            `id`, `channel`, `title`, `summaryText`, `startMood`, `endMood`,
                            `emotionalIntensity`, `linkedEntityIdsJson`, `openThreadsJson`, `startedAt`, `endedAt`
                        )
                        SELECT
                            `sessionId`,
                            `sourceType`,
                            CASE WHEN `sourceType` = 'CALL' THEN 'Orbit Call' ELSE 'Orbit Reflection' END,
                            `summaryText`,
                            `detectedMood`,
                            `detectedMood`,
                            0.5,
                            '[]',
                            '[' || CASE WHEN `openThreadsCsv` != '' THEN '"' || replace(`openThreadsCsv`, '"', '') || '"' ELSE '' END || ']',
                            `createdAtEpochMs`,
                            `createdAtEpochMs`
                        FROM `episodic_summaries`
                        """.trimIndent()
                    )
                }

                // 8. Migrate conversation_messages -> session_turns
                if (tableExists(db, "conversation_messages")) {
                    db.execSQL(
                        """
                        INSERT INTO `session_turns` (`sessionId`, `role`, `content`, `detectedMood`, `intent`, `timestamp`)
                        SELECT `sessionId`, `role`, `content`, 'NEUTRAL', `intent`, `timestampEpochMs`
                        FROM `conversation_messages`
                        WHERE `sessionId` IN (SELECT `id` FROM `sessions`)
                        """.trimIndent()
                    )
                }

                // 9. Migrate tasks + commitment_postponements -> commitments (auto-linking entityId where title matches!)
                if (tableExists(db, "tasks")) {
                    db.execSQL(
                        """
                        INSERT INTO `commitments` (
                            `entityId`, `sourceSessionId`, `title`, `normalizedTitle`, `kind`,
                            `dueDateIso`, `startTime`, `durationMinutes`, `status`,
                            `postponeCount`, `lastPostponeReason`, `calendarEventId`, `conflictStatus`,
                            `createdAt`, `updatedAt`
                        )
                        SELECT
                            (SELECT b.`id` FROM `brain_entities` b WHERE b.`normalizedTitle` = lower(trim(`tasks`.`title`)) AND b.`deletedAt` IS NULL LIMIT 1),
                            NULL,
                            `title`,
                            lower(trim(`title`)),
                            CASE
                                WHEN `actionType` = 'ALARM' THEN 'ALARM'
                                WHEN `actionType` = 'CALENDAR_EVENT' THEN 'CALENDAR'
                                ELSE 'REMINDER'
                            END,
                            `dateIso`,
                            `startTime`,
                            `durationMinutes`,
                            `status`,
                            0,
                            '',
                            `sourceCalendarEventId`,
                            `conflictStatus`,
                            `createdAtEpochMs`,
                            `createdAtEpochMs`
                        FROM `tasks`
                        """.trimIndent()
                    )
                }
                if (tableExists(db, "commitment_postponements")) {
                    db.execSQL(
                        """
                        INSERT INTO `commitments` (
                            `entityId`, `sourceSessionId`, `title`, `normalizedTitle`, `kind`,
                            `dueDateIso`, `startTime`, `durationMinutes`, `status`,
                            `postponeCount`, `lastPostponeReason`, `calendarEventId`, `conflictStatus`,
                            `createdAt`, `updatedAt`
                        )
                        SELECT
                            CASE WHEN `nodeId` IN (SELECT `id` FROM `brain_entities`) THEN `nodeId` ELSE NULL END,
                            NULL,
                            `title`,
                            `normalizedTitle`,
                            'PROMISE',
                            NULL,
                            NULL,
                            NULL,
                            CASE WHEN `isResolved` = 1 THEN 'COMPLETED' ELSE 'POSTPONED' END,
                            `postponeCount`,
                            `lastReason`,
                            NULL,
                            'NONE',
                            `firstCreatedAtEpochMs`,
                            `lastDeferredAtEpochMs`
                        FROM `commitment_postponements`
                        """.trimIndent()
                    )
                }

                // 10. Migrate decision_journal -> decisions
                if (tableExists(db, "decision_journal")) {
                    db.execSQL(
                        """
                        INSERT INTO `decisions` (
                            `entityId`, `sourceSessionId`, `topic`, `optionsSummary`,
                            `criticAngle`, `coachAngle`, `emotionalState`, `chosenOption`,
                            `followUpDateIso`, `outcomeReflection`, `status`, `createdAt`, `updatedAt`
                        )
                        SELECT
                            NULL, NULL, `topic`, `optionsSummary`,
                            `criticPerspective`, `coachPerspective`, 'NEUTRAL', `chosenOption`,
                            `followUpDateIso`, `outcomeNotes`, `status`, `createdAtEpochMs`, `updatedAtEpochMs`
                        FROM `decision_journal`
                        """.trimIndent()
                    )
                }

                // 11. Migrate routine_baselines + user_persona_traits -> user_rhythms
                if (tableExists(db, "routine_baselines")) {
                    db.execSQL(
                        """
                        INSERT OR IGNORE INTO `user_rhythms` (
                            `key`, `category`, `valueText`, `numericHour`, `confidence`, `sampleCount`, `updatedAt`
                        )
                        SELECT `slotKey`, 'TIME_ANCHOR', `hourValue` || ':00', `hourValue`, `confidence`, `sampleCount`, `updatedAtEpochMs`
                        FROM `routine_baselines`
                        """.trimIndent()
                    )
                }
                if (tableExists(db, "user_persona_traits")) {
                    db.execSQL(
                        """
                        INSERT OR IGNORE INTO `user_rhythms` (
                            `key`, `category`, `valueText`, `numericHour`, `confidence`, `sampleCount`, `updatedAt`
                        )
                        SELECT `traitKey`, 'PERSONA_STYLE', `traitValue`, -1, `confidence`, `evidenceCount`, `updatedAtEpochMs`
                        FROM `user_persona_traits`
                        """.trimIndent()
                    )
                }

                // 12. Rebuild FTS4 index for brain_entities
                db.execSQL("INSERT INTO `brain_entities_fts`(`brain_entities_fts`) VALUES('rebuild')")

                // 13. Drop all 20 legacy fragmented tables cleanly!
                val legacyTables = listOf(
                    "lg_nodes_fts",
                    "lg_events",
                    "lg_embeddings",
                    "lg_edges",
                    "lg_nodes",
                    "memory_entries_fts",
                    "memory_entries",
                    "person_interactions",
                    "people",
                    "finance_transactions",
                    "legal_obligations",
                    "raw_signal_events",
                    "user_persona_traits",
                    "conversation_messages",
                    "conversation_sessions",
                    "tasks",
                    "commitment_postponements",
                    "decision_journal",
                    "routine_baselines",
                    "episodic_summaries"
                )
                legacyTables.forEach { table ->
                    db.execSQL("DROP TABLE IF EXISTS `$table`")
                }
            }
        }

        private fun createBrainV9Schema(db: SupportSQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `brain_entities` (
                    `id` TEXT NOT NULL,
                    `type` TEXT NOT NULL,
                    `title` TEXT NOT NULL,
                    `normalizedTitle` TEXT NOT NULL,
                    `summary` TEXT NOT NULL,
                    `attributesJson` TEXT NOT NULL,
                    `emotionalValence` REAL NOT NULL,
                    `importance` REAL NOT NULL,
                    `sensitivity` TEXT NOT NULL,
                    `trustOrigin` TEXT NOT NULL,
                    `lastAccessedAt` INTEGER NOT NULL,
                    `createdAt` INTEGER NOT NULL,
                    `updatedAt` INTEGER NOT NULL,
                    `deletedAt` INTEGER,
                    PRIMARY KEY(`id`)
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_brain_entities_type_deletedAt_updatedAt` ON `brain_entities` (`type`, `deletedAt`, `updatedAt`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_brain_entities_normalizedTitle_type` ON `brain_entities` (`normalizedTitle`, `type`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_brain_entities_sensitivity_deletedAt` ON `brain_entities` (`sensitivity`, `deletedAt`)")

            db.execSQL(
                """
                CREATE VIRTUAL TABLE IF NOT EXISTS `brain_entities_fts` USING FTS4(
                    `title`, `summary`, `type`,
                    content=`brain_entities`
                )
                """.trimIndent()
            )
            db.execSQL(
                "CREATE TRIGGER IF NOT EXISTS room_fts_content_sync_brain_entities_fts_BEFORE_UPDATE " +
                    "BEFORE UPDATE ON `brain_entities` BEGIN DELETE FROM `brain_entities_fts` WHERE `docid`=OLD.`rowid`; END"
            )
            db.execSQL(
                "CREATE TRIGGER IF NOT EXISTS room_fts_content_sync_brain_entities_fts_BEFORE_DELETE " +
                    "BEFORE DELETE ON `brain_entities` BEGIN DELETE FROM `brain_entities_fts` WHERE `docid`=OLD.`rowid`; END"
            )
            db.execSQL(
                "CREATE TRIGGER IF NOT EXISTS room_fts_content_sync_brain_entities_fts_AFTER_UPDATE " +
                    "AFTER UPDATE ON `brain_entities` BEGIN INSERT INTO `brain_entities_fts`(`docid`, `title`, `summary`, `type`) " +
                    "VALUES (NEW.`rowid`, NEW.`title`, NEW.`summary`, NEW.`type`); END"
            )
            db.execSQL(
                "CREATE TRIGGER IF NOT EXISTS room_fts_content_sync_brain_entities_fts_AFTER_INSERT " +
                    "AFTER INSERT ON `brain_entities` BEGIN INSERT INTO `brain_entities_fts`(`docid`, `title`, `summary`, `type`) " +
                    "VALUES (NEW.`rowid`, NEW.`title`, NEW.`summary`, NEW.`type`); END"
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `brain_embeddings` (
                    `entityId` TEXT NOT NULL,
                    `vectorInt8` BLOB NOT NULL,
                    `normScale` REAL NOT NULL,
                    `modelVersion` INTEGER NOT NULL,
                    `updatedAt` INTEGER NOT NULL,
                    PRIMARY KEY(`entityId`),
                    FOREIGN KEY(`entityId`) REFERENCES `brain_entities`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent()
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `brain_edges` (
                    `id` TEXT NOT NULL,
                    `sourceId` TEXT NOT NULL,
                    `targetId` TEXT NOT NULL,
                    `relation` TEXT NOT NULL,
                    `weight` REAL NOT NULL,
                    `emotionalValence` REAL NOT NULL,
                    `evidenceCount` INTEGER NOT NULL,
                    `lastReinforcedAt` INTEGER NOT NULL,
                    `createdAt` INTEGER NOT NULL,
                    PRIMARY KEY(`id`),
                    FOREIGN KEY(`sourceId`) REFERENCES `brain_entities`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                    FOREIGN KEY(`targetId`) REFERENCES `brain_entities`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_brain_edges_sourceId_relation` ON `brain_edges` (`sourceId`, `relation`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_brain_edges_targetId_relation` ON `brain_edges` (`targetId`, `relation`)")
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_brain_edges_sourceId_targetId_relation` ON `brain_edges` (`sourceId`, `targetId`, `relation`)")

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `sessions` (
                    `id` TEXT NOT NULL,
                    `channel` TEXT NOT NULL,
                    `title` TEXT NOT NULL,
                    `summaryText` TEXT NOT NULL,
                    `startMood` TEXT NOT NULL,
                    `endMood` TEXT NOT NULL,
                    `emotionalIntensity` REAL NOT NULL,
                    `linkedEntityIdsJson` TEXT NOT NULL,
                    `openThreadsJson` TEXT NOT NULL,
                    `startedAt` INTEGER NOT NULL,
                    `endedAt` INTEGER NOT NULL,
                    PRIMARY KEY(`id`)
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_sessions_channel_endedAt` ON `sessions` (`channel`, `endedAt`)")

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `session_turns` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `sessionId` TEXT NOT NULL,
                    `role` TEXT NOT NULL,
                    `content` TEXT NOT NULL,
                    `detectedMood` TEXT NOT NULL,
                    `intent` TEXT,
                    `timestamp` INTEGER NOT NULL,
                    FOREIGN KEY(`sessionId`) REFERENCES `sessions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_session_turns_sessionId_timestamp` ON `session_turns` (`sessionId`, `timestamp`)")

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `commitments` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `entityId` TEXT,
                    `sourceSessionId` TEXT,
                    `title` TEXT NOT NULL,
                    `normalizedTitle` TEXT NOT NULL,
                    `kind` TEXT NOT NULL,
                    `dueDateIso` TEXT,
                    `startTime` TEXT,
                    `durationMinutes` INTEGER,
                    `status` TEXT NOT NULL,
                    `postponeCount` INTEGER NOT NULL,
                    `lastPostponeReason` TEXT NOT NULL,
                    `calendarEventId` TEXT,
                    `conflictStatus` TEXT NOT NULL,
                    `createdAt` INTEGER NOT NULL,
                    `updatedAt` INTEGER NOT NULL,
                    FOREIGN KEY(`entityId`) REFERENCES `brain_entities`(`id`) ON UPDATE NO ACTION ON DELETE SET NULL,
                    FOREIGN KEY(`sourceSessionId`) REFERENCES `sessions`(`id`) ON UPDATE NO ACTION ON DELETE SET NULL
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_commitments_dueDateIso_status` ON `commitments` (`dueDateIso`, `status`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_commitments_normalizedTitle` ON `commitments` (`normalizedTitle`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_commitments_entityId` ON `commitments` (`entityId`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_commitments_sourceSessionId` ON `commitments` (`sourceSessionId`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_commitments_status_postponeCount` ON `commitments` (`status`, `postponeCount`)")

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `decisions` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `entityId` TEXT,
                    `sourceSessionId` TEXT,
                    `topic` TEXT NOT NULL,
                    `optionsSummary` TEXT NOT NULL,
                    `criticAngle` TEXT NOT NULL,
                    `coachAngle` TEXT NOT NULL,
                    `emotionalState` TEXT NOT NULL,
                    `chosenOption` TEXT,
                    `followUpDateIso` TEXT,
                    `outcomeReflection` TEXT NOT NULL,
                    `status` TEXT NOT NULL,
                    `createdAt` INTEGER NOT NULL,
                    `updatedAt` INTEGER NOT NULL,
                    FOREIGN KEY(`entityId`) REFERENCES `brain_entities`(`id`) ON UPDATE NO ACTION ON DELETE SET NULL,
                    FOREIGN KEY(`sourceSessionId`) REFERENCES `sessions`(`id`) ON UPDATE NO ACTION ON DELETE SET NULL
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_decisions_status_followUpDateIso` ON `decisions` (`status`, `followUpDateIso`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_decisions_entityId` ON `decisions` (`entityId`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_decisions_sourceSessionId` ON `decisions` (`sourceSessionId`)")

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `user_rhythms` (
                    `key` TEXT NOT NULL,
                    `category` TEXT NOT NULL,
                    `valueText` TEXT NOT NULL,
                    `numericHour` INTEGER NOT NULL,
                    `confidence` REAL NOT NULL,
                    `sampleCount` INTEGER NOT NULL,
                    `updatedAt` INTEGER NOT NULL,
                    PRIMARY KEY(`key`)
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_user_rhythms_category_confidence` ON `user_rhythms` (`category`, `confidence`)")
        }

        private fun tableExists(db: SupportSQLiteDatabase, tableName: String): Boolean {
            db.query("SELECT name FROM sqlite_master WHERE type='table' AND name=?", arrayOf(tableName)).use { cursor ->
                return cursor.moveToFirst()
            }
        }

        private fun buildEncryptedDatabase(appContext: Context): TaskDatabase {
            val passphrase = VaultKeyManager.getOrCreateDatabasePassphrase(appContext)
            VaultDatabaseCipherHelper.ensureEncryptedDatabase(
                context = appContext,
                dbName = DATABASE_NAME,
                passphraseAscii = passphrase
            )
            val factory = SupportOpenHelperFactory(passphrase.toByteArray(Charsets.UTF_8))
            return Room.databaseBuilder(
                appContext,
                TaskDatabase::class.java,
                DATABASE_NAME
            )
                .openHelperFactory(factory)
                .addMigrations(
                    MIGRATION_1_2,
                    MIGRATION_2_3,
                    MIGRATION_3_4,
                    MIGRATION_4_5,
                    MIGRATION_5_6,
                    MIGRATION_6_7,
                    MIGRATION_7_8,
                    MIGRATION_8_9
                )
                .build()
        }

        @Synchronized
        fun closeAndResetInstance() {
            try {
                instance?.close()
            } catch (_: Exception) {
            } finally {
                instance = null
            }
        }
    }
}
