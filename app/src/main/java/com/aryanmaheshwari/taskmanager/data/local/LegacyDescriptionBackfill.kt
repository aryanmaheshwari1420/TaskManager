package com.aryanmaheshwari.taskmanager.data.local

import androidx.sqlite.db.SupportSQLiteDatabase
import java.text.ParsePosition
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/**
 * Conservative legacy description parser and SQLite backfill runner for [TaskDatabase.MIGRATION_2_3].
 *
 * Legacy v1/v2 writers appended metadata strictly at the bottom of `Task.description`
 * anchored by a `Priority: <LOW|MEDIUM|HIGH|URGENT>` line, optionally followed by
 * `Category:`, `Due:`, and `Checklist:\n• ...`.
 *
 * Safety guarantees:
 * - Never strips normal user-written prose.
 * - Aborts stripping completely if unexpected text appears after the trailing `Priority:` anchor.
 * - Never fabricates timestamps (`createdAt` / `updatedAt` remain NULL).
 * - Never guesses AI origin (`source` remains `'MANUAL'`).
 * - Never duplicates existing rows in `checklist_item_table`.
 */
internal object LegacyDescriptionBackfill {

    private val PRIORITY_LINE_REGEX = Regex("""^Priority:\s*(LOW|MEDIUM|HIGH|URGENT)$""", RegexOption.IGNORE_CASE)
    private val CATEGORY_LINE_REGEX = Regex("""^Category:\s*(.*)$""", RegexOption.IGNORE_CASE)
    private val DUE_LINE_REGEX = Regex("""^Due:\s*(.*)$""", RegexOption.IGNORE_CASE)

    data class BackfillResult(
        val hasMetadataBlock: Boolean,
        val cleanDescription: String,
        val priority: Int,
        val categoryName: String?,
        val dueDateMillis: Long?,
        val dueDateLabel: String?,
        val extractedChecklistItems: List<String>
    )

    /**
     * Conservatively parses a legacy v1/v2 `Task.description`.
     */
    fun parseLegacyDescription(rawDescription: String): BackfillResult {
        if (rawDescription.isEmpty()) {
            return untouchedResult("")
        }
        if (rawDescription.trim().equals("null", ignoreCase = true)) {
            return untouchedResult("")
        }

        val normalizedNewlines = rawDescription.replace("\r\n", "\n").replace("\r", "\n")
        val lines = normalizedNewlines.split("\n")

        // Anchor: locate the LAST exact Priority metadata line.
        var anchorIndex = -1
        var parsedPriority = TaskPriority.LOW
        for (i in lines.lastIndex downTo 0) {
            val match = PRIORITY_LINE_REGEX.matchEntire(lines[i].trim())
            if (match != null) {
                anchorIndex = i
                parsedPriority = TaskPriority.fromLabel(match.groupValues[1])
                break
            }
        }

        if (anchorIndex == -1) {
            return untouchedResult(rawDescription)
        }

        // Validate every single remaining non-blank line after the anchor up to EOF.
        var inChecklist = false
        var seenCategory = false
        var seenDue = false
        var categoryName: String? = null
        var dueRaw: String? = null
        val extractedBullets = mutableListOf<String>()

        for (i in (anchorIndex + 1) until lines.size) {
            val trimmed = lines[i].trim()
            if (trimmed.isEmpty()) continue

            if (!inChecklist) {
                val catMatch = CATEGORY_LINE_REGEX.matchEntire(trimmed)
                val dueMatch = DUE_LINE_REGEX.matchEntire(trimmed)
                when {
                    catMatch != null && !seenCategory -> {
                        seenCategory = true
                        val value = TaskCategory.normalizeName(catMatch.groupValues[1])
                        if (value.isNotBlank() && !value.equals("null", ignoreCase = true)) {
                            categoryName = value
                        }
                    }
                    dueMatch != null && !seenDue -> {
                        seenDue = true
                        val value = dueMatch.groupValues[1].trim()
                        if (value.isNotBlank() && !value.equals("null", ignoreCase = true)) {
                            dueRaw = value
                        }
                    }
                    trimmed.equals("Checklist:", ignoreCase = true) -> {
                        inChecklist = true
                    }
                    else -> {
                        // Unexpected user-written content after Priority line: abort conservatively.
                        return untouchedResult(rawDescription)
                    }
                }
            } else {
                if (trimmed.startsWith("•")) {
                    val itemText = trimmed.removePrefix("•").trim()
                    if (itemText.isNotBlank() && !itemText.equals("null", ignoreCase = true)) {
                        extractedBullets.add(itemText)
                    }
                } else {
                    // Unexpected non-bullet user text after Checklist header: abort conservatively.
                    return untouchedResult(rawDescription)
                }
            }
        }

        // Preserve everything above anchorIndex verbatim, stripping only trailing separator blank lines.
        val proseLines = lines.subList(0, anchorIndex).toMutableList()
        while (proseLines.isNotEmpty() && proseLines.last().isBlank()) {
            proseLines.removeAt(proseLines.lastIndex)
        }
        val joinedProse = proseLines.joinToString("\n")
        val cleanDescription = if (joinedProse.trim().equals("null", ignoreCase = true)) {
            ""
        } else {
            joinedProse
        }

        val dueDateMillis = dueRaw?.let { parseDueDateToStartOfDayMillis(it) }
        val dueDateLabel = if (dueDateMillis == null) dueRaw else null

        return BackfillResult(
            hasMetadataBlock = true,
            cleanDescription = cleanDescription,
            priority = parsedPriority,
            categoryName = categoryName,
            dueDateMillis = dueDateMillis,
            dueDateLabel = dueDateLabel,
            extractedChecklistItems = extractedBullets
        )
    }

    /**
     * Strictly parses unambiguous calendar dates saved by legacy DatePickerDialog ("MMM dd, yyyy")
     * or ISO dates ("yyyy-MM-dd") into local start-of-day epoch milliseconds.
     * Returns null for relative strings (e.g. "In 3 days", "Tomorrow at 5 PM") so they are
     * preserved safely in `dueDateLabel`.
     */
    fun parseDueDateToStartOfDayMillis(
        rawDue: String,
        defaultLocale: Locale = Locale.getDefault()
    ): Long? {
        val candidate = rawDue.trim()
        if (candidate.isEmpty()) return null

        val patterns = listOf(
            "MMM dd, yyyy" to defaultLocale,
            "MMM dd, yyyy" to Locale.US,
            "MMM d, yyyy" to defaultLocale,
            "MMM d, yyyy" to Locale.US,
            "yyyy-MM-dd" to Locale.US
        )

        for ((pattern, locale) in patterns) {
            val sdf = SimpleDateFormat(pattern, locale).apply {
                isLenient = false
            }
            val pos = ParsePosition(0)
            val parsed = sdf.parse(candidate, pos)
            if (parsed != null && pos.index == candidate.length) {
                val cal = Calendar.getInstance().apply {
                    time = parsed
                    set(Calendar.HOUR_OF_DAY, 0)
                    set(Calendar.MINUTE, 0)
                    set(Calendar.SECOND, 0)
                    set(Calendar.MILLISECOND, 0)
                }
                return cal.timeInMillis
            }
        }
        return null
    }

    /**
     * Executes the V2 -> V3 data backfill inside [TaskDatabase.MIGRATION_2_3]:
     * 1. Assigns sequential `position` values to existing `checklist_item_table` rows per task.
     * 2. Conservatively extracts legacy metadata from `task_table.description`.
     */
    fun migrateRows(db: SupportSQLiteDatabase) {
        backfillChecklistPositions(db)
        backfillTasks(db)
    }

    private fun backfillChecklistPositions(db: SupportSQLiteDatabase) {
        val existingItems = mutableListOf<Pair<Int, Int>>() // (checklistId, taskId)
        db.query("SELECT `id`, `taskId` FROM `checklist_item_table` ORDER BY `taskId` ASC, `id` ASC").use { cursor ->
            val idIdx = cursor.getColumnIndexOrThrow("id")
            val taskIdIdx = cursor.getColumnIndexOrThrow("taskId")
            while (cursor.moveToNext()) {
                existingItems.add(cursor.getInt(idIdx) to cursor.getInt(taskIdIdx))
            }
        }

        var lastTaskId = Int.MIN_VALUE
        var position = 0
        for ((checklistId, taskId) in existingItems) {
            if (taskId != lastTaskId) {
                lastTaskId = taskId
                position = 0
            }
            db.execSQL(
                "UPDATE `checklist_item_table` SET `position` = ? WHERE `id` = ?",
                arrayOf<Any>(position, checklistId)
            )
            position++
        }
    }

    private fun backfillTasks(db: SupportSQLiteDatabase) {
        val legacyTasks = mutableListOf<Pair<Int, String>>()
        db.query("SELECT `id`, `description` FROM `task_table` ORDER BY `id` ASC").use { cursor ->
            val idIdx = cursor.getColumnIndexOrThrow("id")
            val descIdx = cursor.getColumnIndexOrThrow("description")
            while (cursor.moveToNext()) {
                legacyTasks.add(cursor.getInt(idIdx) to (cursor.getString(descIdx) ?: ""))
            }
        }

        for ((taskId, rawDescription) in legacyTasks) {
            val parsed = parseLegacyDescription(rawDescription)
            if (!parsed.hasMetadataBlock) {
                if (parsed.cleanDescription != rawDescription) {
                    db.execSQL(
                        "UPDATE `task_table` SET `description` = ? WHERE `id` = ?",
                        arrayOf<Any>(parsed.cleanDescription, taskId)
                    )
                }
                continue
            }

            val categoryId = parsed.categoryName?.let { resolveOrCreateCategoryId(db, it) }

            // Import extracted trailing checklist bullets ONLY when no rows exist in checklist_item_table.
            if (parsed.extractedChecklistItems.isNotEmpty()) {
                val existingChecklistCount = queryInt(
                    db,
                    "SELECT COUNT(*) FROM `checklist_item_table` WHERE `taskId` = ?",
                    arrayOf(taskId.toString())
                )
                if (existingChecklistCount == 0) {
                    parsed.extractedChecklistItems.forEachIndexed { index, text ->
                        db.execSQL(
                            "INSERT INTO `checklist_item_table` (`taskId`, `text`, `isChecked`, `position`) VALUES (?, ?, 0, ?)",
                            arrayOf<Any>(taskId, text, index)
                        )
                    }
                }
            }

            db.execSQL(
                """
                UPDATE `task_table`
                SET `description` = ?,
                    `priority` = ?,
                    `categoryId` = ?,
                    `dueDateMillis` = ?,
                    `dueDateLabel` = ?
                WHERE `id` = ?
                """.trimIndent(),
                arrayOf<Any?>(
                    parsed.cleanDescription,
                    parsed.priority,
                    categoryId,
                    parsed.dueDateMillis,
                    parsed.dueDateLabel,
                    taskId
                )
            )
        }
    }

    private fun resolveOrCreateCategoryId(db: SupportSQLiteDatabase, rawName: String): Long? {
        val normalized = TaskCategory.normalizeName(rawName)
        if (normalized.isBlank()) return null

        findCategoryId(db, normalized)?.let { return it }

        val nextSortOrder = queryInt(
            db,
            "SELECT COALESCE(MAX(`sortOrder`), -1) + 1 FROM `category_table`",
            emptyArray()
        )
        db.execSQL(
            "INSERT OR IGNORE INTO `category_table` (`name`, `colorHex`, `iconName`, `sortOrder`, `isDefault`) VALUES (?, ?, ?, ?, 0)",
            arrayOf<Any>(normalized, "#14B8A6", "label", nextSortOrder)
        )
        return findCategoryId(db, normalized)
    }

    private fun findCategoryId(db: SupportSQLiteDatabase, normalizedName: String): Long? {
        // Leverages COLLATE NOCASE UNIQUE index on category_table(name).
        db.query(
            "SELECT `id` FROM `category_table` WHERE `name` = ? LIMIT 1",
            arrayOf(normalizedName)
        ).use { cursor ->
            return if (cursor.moveToFirst()) cursor.getLong(0) else null
        }
    }

    private fun queryInt(db: SupportSQLiteDatabase, sql: String, args: Array<Any>): Int {
        db.query(sql, args).use { cursor ->
            return if (cursor.moveToFirst()) cursor.getInt(0) else 0
        }
    }

    private fun untouchedResult(description: String) = BackfillResult(
        hasMetadataBlock = false,
        cleanDescription = description,
        priority = TaskPriority.LOW,
        categoryName = null,
        dueDateMillis = null,
        dueDateLabel = null,
        extractedChecklistItems = emptyList()
    )
}
