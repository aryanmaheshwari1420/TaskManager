package com.aryanmaheshwari.taskmanager

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import androidx.room.Room
import androidx.room.migration.Migration
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aryanmaheshwari.taskmanager.data.local.TaskDatabase
import com.aryanmaheshwari.taskmanager.data.local.TaskPriority
import com.aryanmaheshwari.taskmanager.data.local.TaskSource
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Calendar
import java.util.UUID

/**
 * Real Android SQLite migration and data-integrity tests for [TaskDatabase] V1 -> V2 -> V3.
 *
 * Historical V1 schemas reconstructed directly from git history (1.json was never exported):
 * - V1a (commit 214fe37, versionCode 1-3): `task_table` only.
 * - V1b (commit 5bb505b, versionCode 5-7): `task_table` + `checklist_item_table` + `index_checklist_item_table_taskId`.
 * - V2  (exported `2.json`, versionCode 8-11): `task_table` + `checklist_item_table` + `ai_snapshot_table`.
 */
@RunWith(AndroidJUnit4::class)
class TaskDatabaseMigrationTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val createdDbNames = mutableListOf<String>()

    @get:Rule
    val helper: MigrationTestHelper = MigrationTestHelper(
        instrumentation,
        TaskDatabase::class.java,
        emptyList(),
        FrameworkSQLiteOpenHelperFactory()
    )

    @After
    fun tearDown() {
        createdDbNames.forEach { context.deleteDatabase(it) }
        createdDbNames.clear()
    }

    private fun uniqueDbName(prefix: String): String {
        val name = "${prefix}_${UUID.randomUUID().toString().take(8)}.db"
        createdDbNames.add(name)
        return name
    }

    // -------------------------------------------------------------------------
    // Historical V1 Database Builders (Reconstructed from verified git commits)
    // -------------------------------------------------------------------------

    /**
     * Creates a real SQLite database matching commit 214fe37 (versionCode 1-3, DB v1):
     * `@Database(entities = [Task::class], version = 1)`
     */
    private fun createHistoricalV1aDatabase(dbName: String, seed: (SupportSQLiteDatabase) -> Unit) {
        val config = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(dbName)
            .callback(object : SupportSQLiteOpenHelper.Callback(1) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS `task_table` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `title` TEXT NOT NULL, `description` TEXT NOT NULL)"
                    )
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT)"
                    )
                    seed(db)
                }

                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            })
            .build()

        FrameworkSQLiteOpenHelperFactory().create(config).use { openHelper ->
            openHelper.writableDatabase
        }
    }

    /**
     * Creates a real SQLite database matching commit 5bb505b (versionCode 5-7, DB v1):
     * `@Database(entities = [Task::class, ChecklistItem::class], version = 1)`
     */
    private fun createHistoricalV1bDatabase(dbName: String, seed: (SupportSQLiteDatabase) -> Unit) {
        val config = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(dbName)
            .callback(object : SupportSQLiteOpenHelper.Callback(1) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS `task_table` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `title` TEXT NOT NULL, `description` TEXT NOT NULL)"
                    )
                    db.execSQL(
                        """
                        CREATE TABLE IF NOT EXISTS `checklist_item_table` (
                            `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                            `taskId` INTEGER NOT NULL,
                            `text` TEXT NOT NULL,
                            `isChecked` INTEGER NOT NULL,
                            FOREIGN KEY(`taskId`) REFERENCES `task_table`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                        )
                        """.trimIndent()
                    )
                    db.execSQL(
                        "CREATE INDEX IF NOT EXISTS `index_checklist_item_table_taskId` ON `checklist_item_table` (`taskId`)"
                    )
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT)"
                    )
                    seed(db)
                }

                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            })
            .build()

        FrameworkSQLiteOpenHelperFactory().create(config).use { openHelper ->
            openHelper.writableDatabase
        }
    }

    // -------------------------------------------------------------------------
    // 1. Migration Path: V1a (Task-only) -> V2 -> V3
    // -------------------------------------------------------------------------

    @Test
    fun migrateV1aToV3_taskOnlyHistoricalSchema_validatesAgainstV3AndPreservesData() {
        val dbName = uniqueDbName("v1a_to_v3")
        createHistoricalV1aDatabase(dbName) { db ->
            db.execSQL("INSERT INTO `task_table` (`id`, `title`, `description`) VALUES (1, 'Legacy plain task', 'Simple note from v1.0.0')")
            db.execSQL("INSERT INTO `task_table` (`id`, `title`, `description`) VALUES (2, 'Second v1a task', 'Finish report\n\nPriority: HIGH\nCategory: Work')")
        }

        val db = helper.runMigrationsAndValidate(
            dbName,
            3,
            true,
            TaskDatabase.MIGRATION_1_2,
            TaskDatabase.MIGRATION_2_3
        )

        db.use {
            assertEquals(5, querySingleInt(it, "SELECT COUNT(*) FROM `category_table`"))
            assertEquals(0, querySingleInt(it, "SELECT COUNT(*) FROM `checklist_item_table`"))
            assertEquals(0, querySingleInt(it, "SELECT COUNT(*) FROM `ai_snapshot_table`"))

            val workId = querySingleLong(it, "SELECT `id` FROM `category_table` WHERE `name` = 'Work'")

            it.query(
                "SELECT `id`, `title`, `description`, `isCompleted`, `completedAt`, `priority`, `categoryId`, `source`, `createdAt`, `updatedAt` FROM `task_table` ORDER BY `id` ASC"
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                // Row 1: plain V1a task untouched
                assertEquals(1, cursor.getInt(0))
                assertEquals("Legacy plain task", cursor.getString(1))
                assertEquals("Simple note from v1.0.0", cursor.getString(2))
                assertEquals(0, cursor.getInt(3))
                assertTrue(cursor.isNull(4))
                assertEquals(TaskPriority.LOW, cursor.getInt(5))
                assertTrue(cursor.isNull(6))
                assertEquals(TaskSource.MANUAL, cursor.getString(7))
                assertTrue("Migrated createdAt must be NULL", cursor.isNull(8))
                assertTrue("Migrated updatedAt must be NULL", cursor.isNull(9))

                // Row 2: metadata extracted, timestamps NULL, source MANUAL
                assertTrue(cursor.moveToNext())
                assertEquals(2, cursor.getInt(0))
                assertEquals("Second v1a task", cursor.getString(1))
                assertEquals("Finish report", cursor.getString(2))
                assertEquals(0, cursor.getInt(3))
                assertTrue(cursor.isNull(4))
                assertEquals(TaskPriority.HIGH, cursor.getInt(5))
                assertEquals(workId, cursor.getLong(6))
                assertEquals(TaskSource.MANUAL, cursor.getString(7))
                assertTrue(cursor.isNull(8))
                assertTrue(cursor.isNull(9))
                assertFalse(cursor.moveToNext())
            }

            assertForeignKeyCheckClean(it)
        }
    }

    // -------------------------------------------------------------------------
    // 2. Migration Path: V1b (Task + ChecklistItem) -> V2 -> V3
    // -------------------------------------------------------------------------

    @Test
    fun migrateV1bToV3_taskAndChecklistSchema_preservesChecklistAndAssignsSequentialPositions() {
        val dbName = uniqueDbName("v1b_to_v3")
        createHistoricalV1bDatabase(dbName) { db ->
            db.execSQL("INSERT INTO `task_table` (`id`, `title`, `description`) VALUES (1, 'Task One', 'Body 1')")
            db.execSQL("INSERT INTO `task_table` (`id`, `title`, `description`) VALUES (2, 'Task Two', 'Body 2')")

            // Non-contiguous IDs to prove position ordering strictly follows id ASC per taskId
            db.execSQL("INSERT INTO `checklist_item_table` (`id`, `taskId`, `text`, `isChecked`) VALUES (10, 1, 'First step', 1)")
            db.execSQL("INSERT INTO `checklist_item_table` (`id`, `taskId`, `text`, `isChecked`) VALUES (25, 1, 'Second step', 0)")
            db.execSQL("INSERT INTO `checklist_item_table` (`id`, `taskId`, `text`, `isChecked`) VALUES (30, 1, 'Third step', 1)")
            db.execSQL("INSERT INTO `checklist_item_table` (`id`, `taskId`, `text`, `isChecked`) VALUES (40, 2, 'Task 2 Step A', 0)")
            db.execSQL("INSERT INTO `checklist_item_table` (`id`, `taskId`, `text`, `isChecked`) VALUES (55, 2, 'Task 2 Step B', 1)")
        }

        val db = helper.runMigrationsAndValidate(
            dbName,
            3,
            true,
            TaskDatabase.MIGRATION_1_2,
            TaskDatabase.MIGRATION_2_3
        )

        db.use {
            // Ensure tasks retain MANUAL source even though checklist rows exist (Decision #6)
            it.query("SELECT `source`, `createdAt`, `updatedAt` FROM `task_table` ORDER BY `id` ASC").use { c ->
                while (c.moveToNext()) {
                    assertEquals(TaskSource.MANUAL, c.getString(0))
                    assertTrue(c.isNull(1))
                    assertTrue(c.isNull(2))
                }
            }

            // Verify all 5 checklist rows survived with exact sequential positions per task
            val rows = mutableListOf<List<Any>>()
            it.query("SELECT `id`, `taskId`, `text`, `isChecked`, `position` FROM `checklist_item_table` ORDER BY `taskId` ASC, `id` ASC").use { c ->
                while (c.moveToNext()) {
                    rows.add(listOf(c.getInt(0), c.getInt(1), c.getString(2), c.getInt(3), c.getInt(4)))
                }
            }

            assertEquals(
                listOf(
                    listOf(10, 1, "First step", 1, 0),
                    listOf(25, 1, "Second step", 0, 1),
                    listOf(30, 1, "Third step", 1, 2),
                    listOf(40, 2, "Task 2 Step A", 0, 0),
                    listOf(55, 2, "Task 2 Step B", 1, 1)
                ),
                rows
            )

            assertForeignKeyCheckClean(it)
        }
    }

    // -------------------------------------------------------------------------
    // 3. Migration Path: Direct V2 -> V3 + Schema, Defaults, Indexes, Collation, AiSnapshot
    // -------------------------------------------------------------------------

    @Test
    fun migrateV2ToV3_directMigration_validatesSchemaDefaultsIndexesCollationAndAiSnapshotIntegrity() {
        val dbName = uniqueDbName("v2_to_v3_direct")
        helper.createDatabase(dbName, 2).use { dbV2 ->
            dbV2.execSQL("INSERT INTO `task_table` (`id`, `title`, `description`) VALUES (1, 'V2 Task', 'Plain v2 notes')")
            dbV2.execSQL(
                """
                INSERT INTO `ai_snapshot_table`
                (`id`, `prompt`, `title`, `description`, `priority`, `categoryName`, `dueDate`, `checklistJson`, `createdAt`, `isVoice`, `audioFilePath`, `isPending`)
                VALUES
                (7, 'Plan Goa trip', 'Goa Trip', '3 day itinerary', 'MEDIUM', 'Travel', 'In 3 days', 'Book flights||Pack bags', 1760000000000, 0, NULL, 0),
                (8, '[Spoken request]', 'Voice AI Request', 'Offline draft', 'LOW', NULL, '', '', 1760000005000, 1, '/data/pending_voice/a.m4a', 1)
                """.trimIndent()
            )
        }

        val db = helper.runMigrationsAndValidate(
            dbName,
            3,
            true,
            TaskDatabase.MIGRATION_2_3
        )

        db.use {
            // Verify SQLite PRAGMA table_info defaults on task_table
            val taskDefaults = readColumnDefaults(it, "task_table")
            assertEquals("0", taskDefaults["isCompleted"])
            assertEquals("NULL", taskDefaults["completedAt"])
            assertEquals("0", taskDefaults["priority"])
            assertEquals("NULL", taskDefaults["dueDateMillis"])
            assertEquals("NULL", taskDefaults["dueDateLabel"])
            assertEquals("NULL", taskDefaults["reminderTimeMillis"])
            assertEquals("NULL", taskDefaults["categoryId"])
            assertEquals("NULL", taskDefaults["recurrenceRule"])
            assertEquals("'MANUAL'", taskDefaults["source"])
            assertEquals("NULL", taskDefaults["createdAt"])
            assertEquals("NULL", taskDefaults["updatedAt"])

            val checklistDefaults = readColumnDefaults(it, "checklist_item_table")
            assertEquals("0", checklistDefaults["position"])

            val categoryDefaults = readColumnDefaults(it, "category_table")
            assertEquals("0", categoryDefaults["sortOrder"])
            assertEquals("0", categoryDefaults["isDefault"])

            // Verify COLLATE NOCASE present in live SQLite DDL for category_table
            val categoryCreateSql = querySingleString(
                it,
                "SELECT `sql` FROM `sqlite_master` WHERE `type` = 'table' AND `name` = 'category_table'"
            )
            assertTrue(
                "Expected COLLATE NOCASE in category_table DDL, got: $categoryCreateSql",
                categoryCreateSql.contains("COLLATE NOCASE", ignoreCase = true)
            )

            // Verify indexes on task_table and category_table
            val taskIndexes = readIndexMap(it, "task_table")
            assertTrue(taskIndexes.containsKey("index_task_table_categoryId"))
            assertTrue(taskIndexes.containsKey("index_task_table_isCompleted_dueDateMillis"))
            assertTrue(taskIndexes.containsKey("index_task_table_isCompleted_priority"))
            assertTrue(taskIndexes.containsKey("index_task_table_reminderTimeMillis"))

            val categoryIndexes = readIndexMap(it, "category_table")
            assertEquals(true, categoryIndexes["index_category_table_name"])

            // Verify FK on task_table -> category_table (ON DELETE SET NULL, ON UPDATE NO ACTION)
            it.query("PRAGMA foreign_key_list(`task_table`)").use { fkCursor ->
                assertTrue("Expected FK on task_table", fkCursor.moveToFirst())
                assertEquals("category_table", fkCursor.getString(fkCursor.getColumnIndexOrThrow("table")))
                assertEquals("categoryId", fkCursor.getString(fkCursor.getColumnIndexOrThrow("from")))
                assertEquals("id", fkCursor.getString(fkCursor.getColumnIndexOrThrow("to")))
                assertEquals("NO ACTION", fkCursor.getString(fkCursor.getColumnIndexOrThrow("on_update")))
                assertEquals("SET NULL", fkCursor.getString(fkCursor.getColumnIndexOrThrow("on_delete")))
            }

            // Verify ai_snapshot_table rows survived 100% untouched
            it.query(
                "SELECT `id`, `prompt`, `title`, `description`, `priority`, `categoryName`, `dueDate`, `checklistJson`, `createdAt`, `isVoice`, `audioFilePath`, `isPending` FROM `ai_snapshot_table` ORDER BY `id` ASC"
            ).use { c ->
                assertTrue(c.moveToFirst())
                assertEquals(7, c.getInt(0))
                assertEquals("Plan Goa trip", c.getString(1))
                assertEquals("Goa Trip", c.getString(2))
                assertEquals("3 day itinerary", c.getString(3))
                assertEquals("MEDIUM", c.getString(4))
                assertEquals("Travel", c.getString(5))
                assertEquals("In 3 days", c.getString(6))
                assertEquals("Book flights||Pack bags", c.getString(7))
                assertEquals(1760000000000L, c.getLong(8))
                assertEquals(0, c.getInt(9))
                assertTrue(c.isNull(10))
                assertEquals(0, c.getInt(11))

                assertTrue(c.moveToNext())
                assertEquals(8, c.getInt(0))
                assertEquals("[Spoken request]", c.getString(1))
                assertEquals("Voice AI Request", c.getString(2))
                assertEquals("Offline draft", c.getString(3))
                assertEquals("LOW", c.getString(4))
                assertTrue(c.isNull(5))
                assertEquals("", c.getString(6))
                assertEquals("", c.getString(7))
                assertEquals(1760000005000L, c.getLong(8))
                assertEquals(1, c.getInt(9))
                assertEquals("/data/pending_voice/a.m4a", c.getString(10))
                assertEquals(1, c.getInt(11))
                assertFalse(c.moveToNext())
            }

            assertForeignKeyCheckClean(it)
        }
    }

    // -------------------------------------------------------------------------
    // 4. Real SQLite Backfill Validation
    // -------------------------------------------------------------------------

    @Test
    fun backfillOnRealSqlite_handlesMetadataProseDeduplicationCustomCategoriesAndDates() {
        val dbName = uniqueDbName("v2_to_v3_backfill")
        helper.createDatabase(dbName, 2).use { dbV2 ->
            // 1. Standard manual task with exact DatePicker date & seeded category
            dbV2.execSQL(
                "INSERT INTO `task_table` (`id`, `title`, `description`) VALUES (1, 'Quarterly Deck', ?)",
                arrayOf("Prepare Q4 numbers.\n\nPriority: HIGH\nCategory: Work\nDue: May 14, 2026")
            )

            // 2. AI task with EXISTING checklist rows + custom category + unparseable relative due date
            dbV2.execSQL(
                "INSERT INTO `task_table` (`id`, `title`, `description`) VALUES (2, 'Goa Trip', ?)",
                arrayOf("Plan 3-day trip.\n\nPriority: MEDIUM\nCategory: Travel\nDue: In 3 days\n\nChecklist:\n• Book flights\n• Reserve hotel")
            )
            dbV2.execSQL("INSERT INTO `checklist_item_table` (`id`, `taskId`, `text`, `isChecked`) VALUES (100, 2, 'Book flights', 1)")
            dbV2.execSQL("INSERT INTO `checklist_item_table` (`id`, `taskId`, `text`, `isChecked`) VALUES (101, 2, 'Reserve hotel', 0)")

            // 3. Refined task with ZERO rows in checklist_item_table + lowercase/spaced seeded category
            dbV2.execSQL(
                "INSERT INTO `task_table` (`id`, `title`, `description`) VALUES (3, 'Interview Prep', ?)",
                arrayOf("Android rounds\n\nPriority: URGENT\nCategory:   work  \nDue: Tomorrow 5 PM\n\nChecklist:\n• Review Coroutines\n• Practice Room migrations")
            )

            // 4. Ambiguous user prose without valid trailing Priority anchor
            dbV2.execSQL(
                "INSERT INTO `task_table` (`id`, `title`, `description`) VALUES (4, 'Lease Notes', ?)",
                arrayOf("Priority: call landlord\nCategory: housing\nDue: discuss deposit")
            )

            // 5. User prose appearing AFTER a valid Priority line (must abort conservatively)
            dbV2.execSQL(
                "INSERT INTO `task_table` (`id`, `title`, `description`) VALUES (5, 'Mixed Note', ?)",
                arrayOf("Sync notes\nPriority: HIGH\nRemember to ask Neha about design review.")
            )

            // 6. Legacy literal "null" vs prose containing "null"
            dbV2.execSQL("INSERT INTO `task_table` (`id`, `title`, `description`) VALUES (6, 'Literal Null', 'null')")
            dbV2.execSQL("INSERT INTO `task_table` (`id`, `title`, `description`) VALUES (7, 'Crash Fix', 'Fix null pointer exception')")
        }

        val db = helper.runMigrationsAndValidate(dbName, 3, true, TaskDatabase.MIGRATION_2_3)

        db.use {
            val workId = querySingleLong(it, "SELECT `id` FROM `category_table` WHERE `name` = 'Work'")
            val travelId = querySingleLong(it, "SELECT `id` FROM `category_table` WHERE `name` = 'Travel'")

            // Exactly 6 categories: 5 seeded defaults + 1 custom 'Travel' ('  work  ' matched existing 'Work')
            assertEquals(6, querySingleInt(it, "SELECT COUNT(*) FROM `category_table`"))
            assertEquals(0, querySingleInt(it, "SELECT `isDefault` FROM `category_table` WHERE `id` = $travelId"))

            // Row 1: parsed MMM dd, yyyy -> dueDateMillis, clean description, Work category
            it.query("SELECT `description`, `priority`, `categoryId`, `dueDateMillis`, `dueDateLabel`, `source`, `createdAt`, `updatedAt` FROM `task_table` WHERE `id` = 1").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("Prepare Q4 numbers.", c.getString(0))
                assertEquals(TaskPriority.HIGH, c.getInt(1))
                assertEquals(workId, c.getLong(2))
                assertFalse(c.isNull(3))
                val cal = Calendar.getInstance().apply { timeInMillis = c.getLong(3) }
                assertEquals(2026, cal.get(Calendar.YEAR))
                assertEquals(Calendar.MAY, cal.get(Calendar.MONTH))
                assertEquals(14, cal.get(Calendar.DAY_OF_MONTH))
                assertTrue(c.isNull(4))
                assertEquals(TaskSource.MANUAL, c.getString(5))
                assertTrue(c.isNull(6))
                assertTrue(c.isNull(7))
            }

            // Row 2: relative dueDateLabel preserved, Travel linked, ZERO duplicate checklist items!
            it.query("SELECT `description`, `priority`, `categoryId`, `dueDateMillis`, `dueDateLabel` FROM `task_table` WHERE `id` = 2").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("Plan 3-day trip.", c.getString(0))
                assertEquals(TaskPriority.MEDIUM, c.getInt(1))
                assertEquals(travelId, c.getLong(2))
                assertTrue(c.isNull(3))
                assertEquals("In 3 days", c.getString(4))
            }
            assertEquals(
                "Existing checklist rows must NOT be duplicated",
                2,
                querySingleInt(it, "SELECT COUNT(*) FROM `checklist_item_table` WHERE `taskId` = 2")
            )
            // Verify original isChecked=1 survived on row 100
            assertEquals(1, querySingleInt(it, "SELECT `isChecked` FROM `checklist_item_table` WHERE `id` = 100"))

            // Row 3: '  work  ' resolved to seeded Work; bullets imported into checklist_item_table
            it.query("SELECT `description`, `priority`, `categoryId`, `dueDateMillis`, `dueDateLabel` FROM `task_table` WHERE `id` = 3").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("Android rounds", c.getString(0))
                assertEquals(TaskPriority.URGENT, c.getInt(1))
                assertEquals(workId, c.getLong(2))
                assertTrue(c.isNull(3))
                assertEquals("Tomorrow 5 PM", c.getString(4))
            }
            val importedBullets = mutableListOf<Pair<String, Int>>()
            it.query("SELECT `text`, `position` FROM `checklist_item_table` WHERE `taskId` = 3 ORDER BY `position` ASC").use { c ->
                while (c.moveToNext()) {
                    importedBullets.add(c.getString(0) to c.getInt(1))
                }
            }
            assertEquals(listOf("Review Coroutines" to 0, "Practice Room migrations" to 1), importedBullets)

            // Row 4: Ambiguous prose completely untouched
            it.query("SELECT `description`, `priority`, `categoryId`, `dueDateLabel` FROM `task_table` WHERE `id` = 4").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("Priority: call landlord\nCategory: housing\nDue: discuss deposit", c.getString(0))
                assertEquals(TaskPriority.LOW, c.getInt(1))
                assertTrue(c.isNull(2))
                assertTrue(c.isNull(3))
            }

            // Row 5: Trailing user text after Priority -> conservative bailout preserves verbatim
            it.query("SELECT `description`, `priority` FROM `task_table` WHERE `id` = 5").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("Sync notes\nPriority: HIGH\nRemember to ask Neha about design review.", c.getString(0))
                assertEquals(TaskPriority.LOW, c.getInt(1))
            }

            // Rows 6 & 7: Standalone "null" -> "", prose with "null" preserved
            assertEquals("", querySingleString(it, "SELECT `description` FROM `task_table` WHERE `id` = 6"))
            assertEquals("Fix null pointer exception", querySingleString(it, "SELECT `description` FROM `task_table` WHERE `id` = 7"))

            assertForeignKeyCheckClean(it)
        }
    }

    // -------------------------------------------------------------------------
    // 5. Foreign-Key Referential Integrity on Live SQLite
    // -------------------------------------------------------------------------

    @Test
    fun foreignKeyConstraints_categoryDeleteSetsNull_taskDeleteCascades_invalidCategoryRejected() {
        val dbName = uniqueDbName("v3_fk_behavior")
        helper.createDatabase(dbName, 2).close()
        val migratedDb = helper.runMigrationsAndValidate(dbName, 3, true, TaskDatabase.MIGRATION_2_3)
        migratedDb.close()

        // Open with real Room.databaseBuilder so Room's production PRAGMA foreign_keys = ON is active
        val roomDb = Room.databaseBuilder(context, TaskDatabase::class.java, dbName)
            .addMigrations(TaskDatabase.MIGRATION_1_2, TaskDatabase.MIGRATION_2_3)
            .build()

        try {
            // Query PRAGMA foreign_keys inside a Room-managed write transaction so SQLiteConnectionPool
            // routes the read-only PRAGMA to the primary write connection where Room's onOpen executed
            // `PRAGMA foreign_keys = ON` (in WAL mode, non-transactional reads may use a secondary reader).
            val foreignKeysEnabled = roomDb.runInTransaction<Int> {
                querySingleInt(roomDb.openHelper.writableDatabase, "PRAGMA foreign_keys")
            }
            assertEquals("Room must enforce PRAGMA foreign_keys = ON on its write connection", 1, foreignKeysEnabled)

            val db = roomDb.openHelper.writableDatabase

            // Create custom category, assign task to it, attach 2 checklist items
            db.execSQL("INSERT INTO `category_table` (`name`, `colorHex`, `iconName`, `sortOrder`, `isDefault`) VALUES ('Fitness', '#10B981', 'fitness', 5, 0)")
            val fitnessId = querySingleLong(db, "SELECT `id` FROM `category_table` WHERE `name` = 'Fitness'")

            db.execSQL("INSERT INTO `task_table` (`id`, `title`, `description`, `categoryId`) VALUES (10, 'Run 5K', 'Morning run', $fitnessId)")
            db.execSQL("INSERT INTO `checklist_item_table` (`taskId`, `text`, `isChecked`, `position`) VALUES (10, 'Warm up', 0, 0)")
            db.execSQL("INSERT INTO `checklist_item_table` (`taskId`, `text`, `isChecked`, `position`) VALUES (10, 'Stretch', 0, 1)")

            // A. Deleting category MUST set task.categoryId = NULL and MUST NOT delete the task
            db.execSQL("DELETE FROM `category_table` WHERE `id` = $fitnessId")
            assertEquals("Task must survive category deletion", 1, querySingleInt(db, "SELECT COUNT(*) FROM `task_table` WHERE `id` = 10"))
            db.query("SELECT `categoryId` FROM `task_table` WHERE `id` = 10").use { c ->
                assertTrue(c.moveToFirst())
                assertTrue("categoryId must be set to NULL on category deletion", c.isNull(0))
            }

            // B. Deleting task MUST cascade to checklist_item_table
            db.execSQL("DELETE FROM `task_table` WHERE `id` = 10")
            assertEquals(
                "Checklist items must cascade-delete when parent task is deleted",
                0,
                querySingleInt(db, "SELECT COUNT(*) FROM `checklist_item_table` WHERE `taskId` = 10")
            )

            // C. Invalid categoryId FK reference MUST be rejected
            try {
                db.execSQL("INSERT INTO `task_table` (`title`, `description`, `categoryId`) VALUES ('Orphan', '', 999999)")
                fail("Expected SQLiteConstraintException for invalid categoryId foreign key")
            } catch (_: SQLiteConstraintException) {
                // Expected
            }

            assertForeignKeyCheckClean(db)
        } finally {
            roomDb.close()
        }
    }

    // -------------------------------------------------------------------------
    // 6. Case-Insensitive Category Uniqueness
    // -------------------------------------------------------------------------

    @Test
    fun categoryUniqueness_rejectsCaseInsensitiveDuplicate_andResolvesExistingCaseInsensitively() {
        val dbName = uniqueDbName("v3_category_unique")
        helper.createDatabase(dbName, 2).close()
        val db = helper.runMigrationsAndValidate(dbName, 3, true, TaskDatabase.MIGRATION_2_3)

        db.use {
            val workId = querySingleLong(it, "SELECT `id` FROM `category_table` WHERE `name` = 'Work'")

            // Lookup using lowercase 'work' and uppercase 'WORK' must resolve the exact seeded 'Work' row
            assertEquals(workId, querySingleLong(it, "SELECT `id` FROM `category_table` WHERE `name` = 'work'"))
            assertEquals(workId, querySingleLong(it, "SELECT `id` FROM `category_table` WHERE `name` = 'WORK'"))
            assertEquals("Work", querySingleString(it, "SELECT `name` FROM `category_table` WHERE `name` = 'work'"))

            // Direct INSERT of 'work' must fail with SQLiteConstraintException (UNIQUE COLLATE NOCASE)
            try {
                it.execSQL(
                    "INSERT INTO `category_table` (`name`, `colorHex`, `iconName`, `sortOrder`, `isDefault`) VALUES ('work', '#000000', 'work', 99, 0)"
                )
                fail("Expected SQLiteConstraintException when inserting duplicate case-insensitive category 'work'")
            } catch (_: SQLiteConstraintException) {
                // Expected
            }

            // Custom category insert then uppercase duplicate must also be rejected
            it.execSQL(
                "INSERT INTO `category_table` (`name`, `colorHex`, `iconName`, `sortOrder`, `isDefault`) VALUES ('Finance', '#14B8A6', 'label', 5, 0)"
            )
            try {
                it.execSQL(
                    "INSERT INTO `category_table` (`name`, `colorHex`, `iconName`, `sortOrder`, `isDefault`) VALUES ('FINANCE', '#14B8A6', 'label', 6, 0)"
                )
                fail("Expected SQLiteConstraintException when inserting duplicate 'FINANCE'")
            } catch (_: SQLiteConstraintException) {
                // Expected
            }

            assertEquals(6, querySingleInt(it, "SELECT COUNT(*) FROM `category_table`"))
        }
    }

    // -------------------------------------------------------------------------
    // 7. Fresh V3 Database Creation Seeds 5 Default Categories Exactly Once
    // -------------------------------------------------------------------------

    @Test
    fun freshV3DatabaseCreation_seedsFiveDefaultCategoriesExactlyOnce() {
        val dbName = uniqueDbName("v3_fresh_create")
        val callback = object : androidx.room.RoomDatabase.Callback() {
            override fun onCreate(db: SupportSQLiteDatabase) {
                super.onCreate(db)
                TaskDatabase.seedDefaultCategories(db)
            }
        }

        // First open triggers onCreate -> seeds 5 default categories
        val db1 = Room.databaseBuilder(context, TaskDatabase::class.java, dbName)
            .addCallback(callback)
            .build()
        try {
            val writable = db1.openHelper.writableDatabase
            val names = mutableListOf<String>()
            writable.query("SELECT `name` FROM `category_table` WHERE `isDefault` = 1 ORDER BY `sortOrder` ASC").use { c ->
                while (c.moveToNext()) names.add(c.getString(0))
            }
            assertEquals(listOf("Work", "Personal", "Learning", "Shopping", "Health"), names)

            // Re-running seedDefaultCategories directly must remain idempotent (still exactly 5)
            TaskDatabase.seedDefaultCategories(writable)
            assertEquals(5, querySingleInt(writable, "SELECT COUNT(*) FROM `category_table`"))
        } finally {
            db1.close()
        }

        // Second open on existing database must NOT re-seed or duplicate
        val db2 = Room.databaseBuilder(context, TaskDatabase::class.java, dbName)
            .addCallback(callback)
            .build()
        try {
            val readable = db2.openHelper.readableDatabase
            assertEquals(5, querySingleInt(readable, "SELECT COUNT(*) FROM `category_table`"))
        } finally {
            db2.close()
        }
    }

    // -------------------------------------------------------------------------
    // 8. Migration Failure Atomicity (Rollback Leaves Zero Partial Migration)
    // -------------------------------------------------------------------------

    @Test
    fun migrationFailureMidway_rollsBackTransaction_leavingDatabaseIntactAtV2() {
        val dbName = uniqueDbName("v2_to_v3_rollback")
        val originalDesc = "Prepare slides\n\nPriority: HIGH\nCategory: Work"

        helper.createDatabase(dbName, 2).use { dbV2 ->
            dbV2.execSQL(
                "INSERT INTO `task_table` (`id`, `title`, `description`) VALUES (1, 'Atomic Task', ?)",
                arrayOf(originalDesc)
            )
        }

        val failingMigration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                TaskDatabase.MIGRATION_2_3.migrate(db)
                throw IllegalStateException("Simulated crash after partial migration")
            }
        }

        try {
            helper.runMigrationsAndValidate(dbName, 3, true, failingMigration)
            fail("Expected simulated migration failure")
        } catch (expected: IllegalStateException) {
            assertTrue(expected.message?.contains("Simulated crash") == true)
        }

        // Reopen raw SQLite DB directly and prove complete rollback to clean V2 state
        val inspectConfig = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(dbName)
            .callback(object : SupportSQLiteOpenHelper.Callback(2) {
                override fun onCreate(db: SupportSQLiteDatabase) = Unit
                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            })
            .build()

        FrameworkSQLiteOpenHelperFactory().create(inspectConfig).use { openHelper ->
            val rawDb = openHelper.readableDatabase
            assertEquals("Version must remain at 2 after failed migration", 2, querySingleInt(rawDb, "PRAGMA user_version"))
            assertEquals(
                "category_table must not exist after rollback",
                0,
                querySingleInt(rawDb, "SELECT COUNT(*) FROM `sqlite_master` WHERE `type` = 'table' AND `name` = 'category_table'")
            )
            val cols = readColumnDefaults(rawDb, "task_table").keys
            assertEquals(setOf("id", "title", "description"), cols)
            assertEquals(originalDesc, querySingleString(rawDb, "SELECT `description` FROM `task_table` WHERE `id` = 1"))
        }
    }

    // -------------------------------------------------------------------------
    // SQLite Inspection Helpers
    // -------------------------------------------------------------------------

    private fun readColumnDefaults(db: SupportSQLiteDatabase, tableName: String): Map<String, String?> {
        val result = linkedMapOf<String, String?>()
        db.query("PRAGMA table_info(`$tableName`)").use { c ->
            val nameIdx = c.getColumnIndexOrThrow("name")
            val dfltIdx = c.getColumnIndexOrThrow("dflt_value")
            while (c.moveToNext()) {
                result[c.getString(nameIdx)] = if (c.isNull(dfltIdx)) null else c.getString(dfltIdx)
            }
        }
        return result
    }

    private fun readIndexMap(db: SupportSQLiteDatabase, tableName: String): Map<String, Boolean> {
        val result = linkedMapOf<String, Boolean>()
        db.query("PRAGMA index_list(`$tableName`)").use { c ->
            val nameIdx = c.getColumnIndexOrThrow("name")
            val uniqueIdx = c.getColumnIndexOrThrow("unique")
            while (c.moveToNext()) {
                result[c.getString(nameIdx)] = c.getInt(uniqueIdx) == 1
            }
        }
        return result
    }

    private fun assertForeignKeyCheckClean(db: SupportSQLiteDatabase) {
        db.query("PRAGMA foreign_key_check").use { c ->
            assertFalse("Expected zero foreign key violations", c.moveToFirst())
        }
    }

    private fun querySingleInt(db: SupportSQLiteDatabase, sql: String): Int {
        db.query(sql).use { c ->
            assertTrue("Expected row for: $sql", c.moveToFirst())
            return c.getInt(0)
        }
    }

    private fun querySingleLong(db: SupportSQLiteDatabase, sql: String): Long {
        db.query(sql).use { c ->
            assertTrue("Expected row for: $sql", c.moveToFirst())
            return c.getLong(0)
        }
    }

    private fun querySingleString(db: SupportSQLiteDatabase, sql: String): String {
        db.query(sql).use { c ->
            assertTrue("Expected row for: $sql", c.moveToFirst())
            val value = c.getString(0)
            assertNotNull("Expected non-null string for: $sql", value)
            return value
        }
    }
}
