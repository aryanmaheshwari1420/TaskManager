package com.aryanmaheshwari.taskmanager.data.local

/**
 * Canonical origin identifiers stored in [Task.source].
 * Migrated legacy tasks default to [MANUAL]; origin is never guessed retroactively.
 */
object TaskSource {
    const val MANUAL = "MANUAL"
    const val AI_TEXT = "AI_TEXT"
    const val AI_VOICE = "AI_VOICE"
    const val SHARE = "SHARE"
}
