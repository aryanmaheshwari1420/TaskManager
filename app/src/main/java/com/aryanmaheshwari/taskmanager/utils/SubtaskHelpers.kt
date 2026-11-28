package com.aryanmaheshwari.taskmanager.utils

import com.aryanmaheshwari.taskmanager.data.local.ChecklistItem

/**
 * Safe Intent extra serialization/deserialization for passing AI-generated subtasks
 * from AI Preview ("Refine") into AddEditTaskActivity.
 */
object SubtaskIntentHelper {
    const val EXTRA_PREFILL_CHECKLIST_TEXTS = "prefill_checklist_texts"
    const val EXTRA_PREFILL_CHECKLIST_CHECKED = "prefill_checklist_checked"

    /**
     * Converts Intent extras into draft [ChecklistItem]s with negative temporary IDs
     * and sequential 0-based positions.
     *
     * Safely handles null, empty, or mismatched [checkedStates] lengths without
     * misaligning checked states when blank text entries are skipped.
     */
    fun fromRefineExtras(
        texts: List<String>?,
        checkedStates: BooleanArray?
    ): List<ChecklistItem> {
        if (texts.isNullOrEmpty()) return emptyList()
        val result = mutableListOf<ChecklistItem>()
        var nextPos = 0
        texts.forEachIndexed { index, rawText ->
            val trimmed = rawText.trim()
            if (trimmed.isNotBlank() && !trimmed.equals("null", ignoreCase = true)) {
                val isChecked = checkedStates?.getOrNull(index) ?: false
                result.add(
                    ChecklistItem(
                        id = -(nextPos + 1),
                        taskId = 0,
                        text = trimmed,
                        isChecked = isChecked,
                        position = nextPos
                    )
                )
                nextPos++
            }
        }
        return result
    }
}

/**
 * Conservative fallback extractor for legacy AI tasks whose checklist steps were
 * stored as a trailing `Checklist:\n• ...` block inside `Task.description`.
 */
object SubtaskLegacyHelper {

    data class LegacyChecklistExtraction(
        val hasLegacyChecklist: Boolean,
        val cleanDescription: String,
        val checklistItems: List<String>
    )

    /**
     * Conservatively extracts a trailing `Checklist:\n• ...` block.
     *
     * Safety rules:
     * - Requires an exact `Checklist:` header line followed exclusively by `• ` bullet lines
     *   (and optional blank lines) through the end of the string.
     * - If any non-bullet user text appears after `Checklist:`, aborts and returns [description] verbatim.
     * - Normal user prose containing bullets without a `Checklist:` header is never modified.
     */
    fun extractLegacyChecklist(description: String): LegacyChecklistExtraction {
        if (description.isBlank()) {
            return LegacyChecklistExtraction(false, description, emptyList())
        }

        val normalized = description.replace("\r\n", "\n").replace("\r", "\n")
        val lines = normalized.split("\n")

        var headerIndex = -1
        for (i in lines.lastIndex downTo 0) {
            if (lines[i].trim().equals("Checklist:", ignoreCase = true)) {
                headerIndex = i
                break
            }
        }

        if (headerIndex == -1) {
            return LegacyChecklistExtraction(false, description, emptyList())
        }

        val bullets = mutableListOf<String>()
        for (i in (headerIndex + 1) until lines.size) {
            val trimmed = lines[i].trim()
            if (trimmed.isEmpty()) continue
            if (trimmed.startsWith("•")) {
                val text = trimmed.removePrefix("•").trim()
                if (text.isNotBlank() && !text.equals("null", ignoreCase = true)) {
                    bullets.add(text)
                }
            } else {
                // Unexpected non-bullet user text after Checklist: -> abort conservatively
                return LegacyChecklistExtraction(false, description, emptyList())
            }
        }

        if (bullets.isEmpty()) {
            return LegacyChecklistExtraction(false, description, emptyList())
        }

        val proseLines = lines.subList(0, headerIndex).toMutableList()
        while (proseLines.isNotEmpty() && proseLines.last().isBlank()) {
            proseLines.removeAt(proseLines.lastIndex)
        }

        return LegacyChecklistExtraction(
            hasLegacyChecklist = true,
            cleanDescription = proseLines.joinToString("\n"),
            checklistItems = bullets
        )
    }
}
