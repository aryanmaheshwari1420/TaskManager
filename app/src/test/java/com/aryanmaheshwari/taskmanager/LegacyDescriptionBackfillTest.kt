package com.aryanmaheshwari.taskmanager

import android.database.Cursor
import androidx.sqlite.db.SupportSQLiteDatabase
import com.aryanmaheshwari.taskmanager.data.local.LegacyDescriptionBackfill
import com.aryanmaheshwari.taskmanager.data.local.TaskCategory
import com.aryanmaheshwari.taskmanager.data.local.TaskDatabase
import com.aryanmaheshwari.taskmanager.data.local.TaskPriority
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy
import java.util.Calendar
import java.util.Locale

class LegacyDescriptionBackfillTest {

    @Test
    fun plainUserDescription_withoutPriorityAnchor_isUntouched() {
        val raw = "Buy milk, eggs, and whole wheat bread."
        val result = LegacyDescriptionBackfill.parseLegacyDescription(raw)

        assertFalse(result.hasMetadataBlock)
        assertEquals(raw, result.cleanDescription)
        assertEquals(TaskPriority.LOW, result.priority)
        assertNull(result.categoryName)
        assertNull(result.dueDateMillis)
        assertNull(result.dueDateLabel)
        assertTrue(result.extractedChecklistItems.isEmpty())
    }

    @Test
    fun userProseContainingColonsAndKeywords_withoutValidAnchor_isNeverStripped() {
        val raw = """
            Priority: call mom before noon
            Category: personal thoughts about work
            Due: check with landlord about deposit
            • Remember keys
        """.trimIndent()

        val result = LegacyDescriptionBackfill.parseLegacyDescription(raw)

        assertFalse(result.hasMetadataBlock)
        assertEquals(raw, result.cleanDescription)
        assertEquals(TaskPriority.LOW, result.priority)
        assertNull(result.categoryName)
        assertNull(result.dueDateLabel)
        assertTrue(result.extractedChecklistItems.isEmpty())
    }

    @Test
    fun userTextAfterValidPriorityLine_abortsConservativelyAndPreservesEverything() {
        val raw = """
            Meeting prep
            Priority: HIGH
            Also remember to send slides to Priya after lunch.
        """.trimIndent()

        val result = LegacyDescriptionBackfill.parseLegacyDescription(raw)

        assertFalse("Unexpected trailing user prose must abort stripping", result.hasMetadataBlock)
        assertEquals(raw, result.cleanDescription)
    }

    @Test
    fun userTextAfterChecklistBullets_abortsConservativelyAndPreservesEverything() {
        val raw = """
            Project notes

            Priority: MEDIUM
            Checklist:
            • Draft outline
            Extra note written by user at the bottom
        """.trimIndent()

        val result = LegacyDescriptionBackfill.parseLegacyDescription(raw)

        assertFalse("Unexpected text after Checklist bullets must abort stripping", result.hasMetadataBlock)
        assertEquals(raw, result.cleanDescription)
    }

    @Test
    fun standardManualV2Task_extractsMetadataAndParsesDatePickerDate() {
        val raw = """
            Prepare quarterly slides for review.

            Priority: HIGH
            Category: Work
            Due: May 14, 2026
        """.trimIndent()

        val result = LegacyDescriptionBackfill.parseLegacyDescription(raw)

        assertTrue(result.hasMetadataBlock)
        assertEquals("Prepare quarterly slides for review.", result.cleanDescription)
        assertEquals(TaskPriority.HIGH, result.priority)
        assertEquals("Work", result.categoryName)
        assertNotNull("Expected MMM dd, yyyy to parse to epoch millis", result.dueDateMillis)
        assertNull(result.dueDateLabel)
        assertTrue(result.extractedChecklistItems.isEmpty())

        val cal = Calendar.getInstance().apply { timeInMillis = result.dueDateMillis!! }
        assertEquals(2026, cal.get(Calendar.YEAR))
        assertEquals(Calendar.MAY, cal.get(Calendar.MONTH))
        assertEquals(14, cal.get(Calendar.DAY_OF_MONTH))
        assertEquals(0, cal.get(Calendar.HOUR_OF_DAY))
        assertEquals(0, cal.get(Calendar.MINUTE))
    }

    @Test
    fun aiGeneratedV2Task_withRelativeDueDateAndChecklist_extractsAllFieldsCleanly() {
        val raw = """
            Organize a 3-day Goa trip with friends.

            Priority: MEDIUM
            Category:   Travel   Plans
            Due: In 3 days

            Checklist:
            • Book flights
            • Reserve beach hotel
            • Pack sunscreen
        """.trimIndent()

        val result = LegacyDescriptionBackfill.parseLegacyDescription(raw)

        assertTrue(result.hasMetadataBlock)
        assertEquals("Organize a 3-day Goa trip with friends.", result.cleanDescription)
        assertEquals(TaskPriority.MEDIUM, result.priority)
        assertEquals("Travel Plans", result.categoryName)
        assertNull(result.dueDateMillis)
        assertEquals("In 3 days", result.dueDateLabel)
        assertEquals(
            listOf("Book flights", "Reserve beach hotel", "Pack sunscreen"),
            result.extractedChecklistItems
        )
    }

    @Test
    fun priorityCaseInsensitive_mapsAllFourIntConstantsCorrectly() {
        assertEquals(TaskPriority.LOW, LegacyDescriptionBackfill.parseLegacyDescription("Priority: low").priority)
        assertEquals(TaskPriority.MEDIUM, LegacyDescriptionBackfill.parseLegacyDescription("Priority: Medium").priority)
        assertEquals(TaskPriority.HIGH, LegacyDescriptionBackfill.parseLegacyDescription("Priority: HIGH").priority)
        assertEquals(TaskPriority.URGENT, LegacyDescriptionBackfill.parseLegacyDescription("Priority: urgent").priority)
    }

    @Test
    fun standaloneLiteralNullDescription_normalizedToEmpty_butNullInsideProsePreserved() {
        val onlyNull = LegacyDescriptionBackfill.parseLegacyDescription("null")
        assertEquals("", onlyNull.cleanDescription)

        val proseWithNull = LegacyDescriptionBackfill.parseLegacyDescription("Fix null pointer crash in adapter")
        assertEquals("Fix null pointer crash in adapter", proseWithNull.cleanDescription)
    }

    @Test
    fun metadataOnlyDescription_withoutUserProse_yieldsEmptyCleanDescription() {
        val raw = """
            Priority: URGENT
            Category: Personal
            Due: 2026-11-27
        """.trimIndent()

        val result = LegacyDescriptionBackfill.parseLegacyDescription(raw)

        assertTrue(result.hasMetadataBlock)
        assertEquals("", result.cleanDescription)
        assertEquals(TaskPriority.URGENT, result.priority)
        assertEquals("Personal", result.categoryName)
        assertNotNull(result.dueDateMillis)
        assertNull(result.dueDateLabel)
    }

    @Test
    fun categoryNameNormalization_trimsAndCollapsesSpaces() {
        assertEquals("Work", TaskCategory.normalizeName("  Work  "))
        assertEquals("Side Project", TaskCategory.normalizeName("  Side   Project\t "))
    }

    @Test
    fun isoAndUsDates_parseStrictly_andInvalidDatesReturnNull() {
        assertNotNull(LegacyDescriptionBackfill.parseDueDateToStartOfDayMillis("2026-12-01", Locale.US))
        assertNotNull(LegacyDescriptionBackfill.parseDueDateToStartOfDayMillis("Nov 5, 2026", Locale.US))
        assertNull(LegacyDescriptionBackfill.parseDueDateToStartOfDayMillis("Tomorrow at 5:00 PM", Locale.US))
        assertNull(LegacyDescriptionBackfill.parseDueDateToStartOfDayMillis("Feb 31, 2026", Locale.US))
    }

    @Test
    fun migration2To3_executesStrictlyAdditiveSqlAndNeverDropsOrDeletesOrTouchesAiSnapshot() {
        val executedSql = mutableListOf<String>()
        val emptyCursor = Proxy.newProxyInstance(
            Cursor::class.java.classLoader,
            arrayOf(Cursor::class.java)
        ) { _, method, _ ->
            when (method.name) {
                "moveToNext", "moveToFirst" -> false
                "getColumnIndexOrThrow" -> 0
                "getInt" -> 0
                "close" -> null
                else -> null
            }
        } as Cursor

        val fakeDb = Proxy.newProxyInstance(
            SupportSQLiteDatabase::class.java.classLoader,
            arrayOf(SupportSQLiteDatabase::class.java)
        ) { _, method, args ->
            when (method.name) {
                "execSQL" -> {
                    if (args != null && args.isNotEmpty()) {
                        executedSql.add(args[0] as String)
                    }
                    null
                }
                "query" -> emptyCursor
                else -> null
            }
        } as SupportSQLiteDatabase

        TaskDatabase.MIGRATION_2_3.migrate(fakeDb)

        // Safety checks: zero DROP TABLE, zero DELETE, zero ai_snapshot_table mutations
        assertTrue(
            "MIGRATION_2_3 must never DROP any table",
            executedSql.none { it.contains("DROP TABLE", ignoreCase = true) }
        )
        assertTrue(
            "MIGRATION_2_3 must never DELETE rows",
            executedSql.none { it.contains("DELETE FROM", ignoreCase = true) }
        )
        assertTrue(
            "MIGRATION_2_3 must leave ai_snapshot_table completely untouched",
            executedSql.none { it.contains("ai_snapshot_table", ignoreCase = true) }
        )

        // Structural presence checks
        assertTrue(executedSql.any { it.contains("CREATE TABLE IF NOT EXISTS `category_table`") && it.contains("COLLATE NOCASE") })
        assertTrue(executedSql.any { it.contains("CREATE UNIQUE INDEX IF NOT EXISTS `index_category_table_name`") })
        assertTrue(executedSql.any { it.contains("INSERT OR IGNORE INTO `category_table`") })
        assertTrue(executedSql.any { it.contains("ADD COLUMN `categoryId` INTEGER DEFAULT NULL REFERENCES `category_table`(`id`) ON UPDATE NO ACTION ON DELETE SET NULL") })
        assertTrue(executedSql.any { it.contains("ADD COLUMN `source` TEXT NOT NULL DEFAULT 'MANUAL'") })
        assertTrue(executedSql.any { it.contains("ADD COLUMN `createdAt` INTEGER DEFAULT NULL") })
        assertTrue(executedSql.any { it.contains("ADD COLUMN `updatedAt` INTEGER DEFAULT NULL") })
        assertTrue(executedSql.any { it.contains("ALTER TABLE `checklist_item_table` ADD COLUMN `position` INTEGER NOT NULL DEFAULT 0") })
    }
}
