package com.aryanmaheshwari.taskmanager.data.local

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import java.io.Serializable

/**
 * Room entity mapped to "task_table" (V3 schema).
 *
 * Timestamp contract:
 * - Legacy migrated tasks retain `createdAt = null`, `updatedAt = null`, `completedAt = null`.
 * - New tasks created after Batch 4 integration record actual `createdAt` / `updatedAt`.
 * - Edits preserve `createdAt` and update `updatedAt`.
 * - Completion sets `completedAt` (and clears it when unchecked).
 */
@Entity(
    tableName = "task_table",
    foreignKeys = [
        ForeignKey(
            entity = TaskCategory::class,
            parentColumns = ["id"],
            childColumns = ["categoryId"],
            onUpdate = ForeignKey.NO_ACTION,
            onDelete = ForeignKey.SET_NULL
        )
    ],
    indices = [
        Index(value = ["categoryId"]),
        Index(value = ["isCompleted", "dueDateMillis"]),
        Index(value = ["isCompleted", "priority"]),
        Index(value = ["reminderTimeMillis"])
    ]
)
data class Task(
    @PrimaryKey(autoGenerate = true)
    val id: Int = 0,
    val title: String,       // Required
    val description: String, // Optional

    @ColumnInfo(defaultValue = "0")
    val isCompleted: Boolean = false,

    @ColumnInfo(defaultValue = "NULL")
    val completedAt: Long? = null,

    @ColumnInfo(defaultValue = "0")
    val priority: Int = TaskPriority.LOW,

    @ColumnInfo(defaultValue = "NULL")
    val dueDateMillis: Long? = null,

    @ColumnInfo(defaultValue = "NULL")
    val dueDateLabel: String? = null,

    @ColumnInfo(defaultValue = "NULL")
    val reminderTimeMillis: Long? = null,

    @ColumnInfo(defaultValue = "NULL")
    val categoryId: Long? = null,

    @ColumnInfo(defaultValue = "NULL")
    val recurrenceRule: String? = null,

    @ColumnInfo(defaultValue = "'MANUAL'")
    val source: String = TaskSource.MANUAL,

    @ColumnInfo(defaultValue = "NULL")
    val createdAt: Long? = null,

    @ColumnInfo(defaultValue = "NULL")
    val updatedAt: Long? = null
) : Serializable             // Preserved for Intent compatibility until Batch 4