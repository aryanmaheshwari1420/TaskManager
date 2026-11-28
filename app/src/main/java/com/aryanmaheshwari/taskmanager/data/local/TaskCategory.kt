package com.aryanmaheshwari.taskmanager.data.local

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import java.io.Serializable

/**
 * Persistent task category stored in "category_table".
 * Uses SQLite NOCASE collation + UNIQUE index on [name] so "Work" and "work"
 * cannot exist as duplicates while preserving original display casing.
 */
@Entity(
    tableName = "category_table",
    indices = [
        Index(value = ["name"], unique = true)
    ]
)
data class TaskCategory(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,

    @ColumnInfo(collate = ColumnInfo.NOCASE)
    val name: String,

    val colorHex: String,

    val iconName: String,

    @ColumnInfo(defaultValue = "0")
    val sortOrder: Int = 0,

    @ColumnInfo(defaultValue = "0")
    val isDefault: Boolean = false
) : Serializable {

    companion object {
        private val MULTI_SPACE_REGEX = Regex("\\s+")

        /**
         * Normalizes category names consistently across migration backfill
         * and custom category creation by trimming edges and collapsing internal whitespace.
         */
        fun normalizeName(raw: String): String =
            raw.trim().replace(MULTI_SPACE_REGEX, " ")
    }
}
