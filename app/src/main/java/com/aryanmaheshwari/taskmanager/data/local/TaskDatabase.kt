package com.aryanmaheshwari.taskmanager.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [Task::class, ChecklistItem::class, AiSnapshot::class, TaskCategory::class],
    version = 3,
    exportSchema = true
)
abstract class TaskDatabase : RoomDatabase() {

    abstract fun taskDao(): TaskDao
    abstract fun checklistItemDao(): ChecklistItemDao
    abstract fun aiSnapshotDao(): AiSnapshotDao

    companion object {
        @Volatile
        private var INSTANCE: TaskDatabase? = null

        /**
         * Application-scoped post-commit hook triggered by [com.aryanmaheshwari.taskmanager.data.repository.TaskRepository]
         * after successful Room writes so all repository instances share one widget refresh mechanism.
         */
        @Volatile
        internal var onDataMutated: (() -> Unit)? = null

        internal fun notifyDataMutated() {
            onDataMutated?.invoke()
        }

        private const val SEED_DEFAULT_CATEGORIES_SQL = """
            INSERT OR IGNORE INTO `category_table` (`name`, `colorHex`, `iconName`, `sortOrder`, `isDefault`) VALUES
                ('Work',     '#14B8A6', 'work',     0, 1),
                ('Personal', '#DD8E6C', 'person',   1, 1),
                ('Learning', '#8B5CF6', 'school',   2, 1),
                ('Shopping', '#F59E0B', 'shopping', 3, 1),
                ('Health',   '#10B981', 'health',   4, 1)
        """

        internal fun seedDefaultCategories(db: SupportSQLiteDatabase) {
            db.execSQL(SEED_DEFAULT_CATEGORIES_SQL.trimIndent())
        }

        private val SEED_DEFAULT_CATEGORIES_CALLBACK = object : Callback() {
            override fun onCreate(db: SupportSQLiteDatabase) {
                super.onCreate(db)
                seedDefaultCategories(db)
            }
        }

        // Room Migration from 1 to 2.
        // Idempotently creates checklist_item_table (and its taskId index) as well as ai_snapshot_table
        // so users upgrading from early v1 installs (1.0.0-1.0.2) do not crash on schema validation.
        internal val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `checklist_item_table` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `taskId` INTEGER NOT NULL,
                        `text` TEXT NOT NULL,
                        `isChecked` INTEGER NOT NULL,
                        FOREIGN KEY(`taskId`) REFERENCES `task_table`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                """.trimIndent())
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_checklist_item_table_taskId` ON `checklist_item_table` (`taskId`)"
                )
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `ai_snapshot_table` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, 
                        `prompt` TEXT NOT NULL, 
                        `title` TEXT NOT NULL, 
                        `description` TEXT NOT NULL, 
                        `priority` TEXT NOT NULL, 
                        `categoryName` TEXT, 
                        `dueDate` TEXT NOT NULL, 
                        `checklistJson` TEXT NOT NULL, 
                        `createdAt` INTEGER NOT NULL, 
                        `isVoice` INTEGER NOT NULL, 
                        `audioFilePath` TEXT, 
                        `isPending` INTEGER NOT NULL
                    )
                """.trimIndent())
            }
        }

        // Room Migration from 2 to 3.
        // Uses strictly additive DDL (CREATE TABLE / ALTER TABLE ADD COLUMN / CREATE INDEX) —
        // never drops task_table or checklist_item_table, and leaves ai_snapshot_table untouched.
        internal val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // 1. Create category_table before adding FK column on task_table
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `category_table` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `name` TEXT NOT NULL COLLATE NOCASE,
                        `colorHex` TEXT NOT NULL,
                        `iconName` TEXT NOT NULL,
                        `sortOrder` INTEGER NOT NULL DEFAULT 0,
                        `isDefault` INTEGER NOT NULL DEFAULT 0
                    )
                """.trimIndent())
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_category_table_name` ON `category_table` (`name`)"
                )

                // 2. Seed default categories idempotently
                seedDefaultCategories(db)

                // 3. Add V3 columns to task_table with exact SQLite defaults matching @ColumnInfo
                db.execSQL("ALTER TABLE `task_table` ADD COLUMN `isCompleted` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `task_table` ADD COLUMN `completedAt` INTEGER DEFAULT NULL")
                db.execSQL("ALTER TABLE `task_table` ADD COLUMN `priority` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `task_table` ADD COLUMN `dueDateMillis` INTEGER DEFAULT NULL")
                db.execSQL("ALTER TABLE `task_table` ADD COLUMN `dueDateLabel` TEXT DEFAULT NULL")
                db.execSQL("ALTER TABLE `task_table` ADD COLUMN `reminderTimeMillis` INTEGER DEFAULT NULL")
                db.execSQL(
                    "ALTER TABLE `task_table` ADD COLUMN `categoryId` INTEGER DEFAULT NULL REFERENCES `category_table`(`id`) ON UPDATE NO ACTION ON DELETE SET NULL"
                )
                db.execSQL("ALTER TABLE `task_table` ADD COLUMN `recurrenceRule` TEXT DEFAULT NULL")
                db.execSQL("ALTER TABLE `task_table` ADD COLUMN `source` TEXT NOT NULL DEFAULT 'MANUAL'")
                db.execSQL("ALTER TABLE `task_table` ADD COLUMN `createdAt` INTEGER DEFAULT NULL")
                db.execSQL("ALTER TABLE `task_table` ADD COLUMN `updatedAt` INTEGER DEFAULT NULL")

                // 4. Create indexes on task_table
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_task_table_categoryId` ON `task_table` (`categoryId`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_task_table_isCompleted_dueDateMillis` ON `task_table` (`isCompleted`, `dueDateMillis`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_task_table_isCompleted_priority` ON `task_table` (`isCompleted`, `priority`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_task_table_reminderTimeMillis` ON `task_table` (`reminderTimeMillis`)"
                )

                // 5. Add position column to checklist_item_table
                db.execSQL("ALTER TABLE `checklist_item_table` ADD COLUMN `position` INTEGER NOT NULL DEFAULT 0")

                // 6. Conservatively backfill legacy task metadata and checklist positions
                LegacyDescriptionBackfill.migrateRows(db)
            }
        }

        // Singleton — only one DB instance across the app
        fun getDatabase(context: Context): TaskDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    TaskDatabase::class.java,
                    "task_database"
                )
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                .addCallback(SEED_DEFAULT_CATEGORIES_CALLBACK)
                .build()
                INSTANCE = instance
                instance
            }
        }
    }
}
