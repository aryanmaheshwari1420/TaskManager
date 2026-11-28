package com.aryanmaheshwari.taskmanager.data.local

/**
 * Integer priority constants stored in [Task.priority].
 * Numeric ordering allows native SQL sorting (ORDER BY priority DESC).
 */
object TaskPriority {
    const val LOW = 0
    const val MEDIUM = 1
    const val HIGH = 2
    const val URGENT = 3

    /**
     * Strictly parses a known priority label (case-insensitive).
     * Returns null if [label] does not match one of the four supported priorities.
     */
    fun parseStrict(label: String?): Int? {
        return when (label?.trim()?.uppercase()) {
            "LOW" -> LOW
            "MEDIUM" -> MEDIUM
            "HIGH" -> HIGH
            "URGENT" -> URGENT
            else -> null
        }
    }

    /**
     * Parses a priority label, falling back to [LOW] when null, blank, or unrecognized.
     */
    fun fromLabel(label: String?): Int = parseStrict(label) ?: LOW

    /**
     * Converts an integer priority constant to its canonical uppercase label.
     */
    fun toLabel(priority: Int): String = when (priority) {
        URGENT -> "URGENT"
        HIGH -> "HIGH"
        MEDIUM -> "MEDIUM"
        else -> "LOW"
    }
}
