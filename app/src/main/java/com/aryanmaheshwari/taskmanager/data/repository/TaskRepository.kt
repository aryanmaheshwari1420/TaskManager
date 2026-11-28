package com.aryanmaheshwari.taskmanager.data.repository

import androidx.lifecycle.LiveData
import androidx.room.withTransaction
import com.aryanmaheshwari.taskmanager.data.local.ChecklistItem
import com.aryanmaheshwari.taskmanager.data.local.ChecklistItemDao
import com.aryanmaheshwari.taskmanager.data.local.Task
import com.aryanmaheshwari.taskmanager.data.local.TaskDao
import com.aryanmaheshwari.taskmanager.data.local.TaskDatabase
import com.aryanmaheshwari.taskmanager.data.local.TaskSubtaskProgress
import java.util.UUID

/**
 * Immutable snapshot captured atomically before deleting a task so Undo can
 * restore the original [Task] and all associated [ChecklistItem]s without data loss.
 */
data class DeletedTaskSnapshot(
    val token: String = UUID.randomUUID().toString(),
    val task: Task,
    val subtasks: List<ChecklistItem>
)

// Single source of truth — ViewModel talks to this, not the DAOs directly
class TaskRepository(
    private val taskDao: TaskDao,
    private val checklistItemDao: ChecklistItemDao,
    private val runInTransaction: suspend (suspend () -> Any?) -> Any? = { it() }
) {

    constructor(database: TaskDatabase) : this(
        taskDao = database.taskDao(),
        checklistItemDao = database.checklistItemDao(),
        runInTransaction = { block -> database.withTransaction { block() } }
    )

    @Suppress("UNCHECKED_CAST")
    private suspend fun <T> executeInTransaction(block: suspend () -> T): T =
        runInTransaction { block() } as T

    val allTasks: LiveData<List<Task>> = taskDao.getAllTasks()

    val allSubtaskProgress: LiveData<List<TaskSubtaskProgress>> =
        checklistItemDao.getSubtaskProgressForAllTasks()

    suspend fun insert(task: Task) = taskDao.insertTask(task)

    suspend fun update(task: Task) = taskDao.updateTask(task)

    suspend fun delete(task: Task) = taskDao.deleteTask(task)

    fun searchTasks(query: String): LiveData<List<Task>> = taskDao.searchTasks(query)

    suspend fun isDuplicateTitle(title: String): Boolean = taskDao.countByTitle(title) > 0

    /**
     * Atomically inserts a [Task] and its [ChecklistItem]s in a single Room transaction.
     * Preserves each item's `isChecked` state and assigns sequential 0-based `position`.
     * If checklist insertion fails, the entire transaction rolls back (no partial task saved).
     */
    suspend fun insertTaskWithChecklistItems(task: Task, items: List<ChecklistItem>): Long {
        return executeInTransaction {
            val newTaskId = taskDao.insertTaskReturningId(task)
            val sanitized = items
                .mapNotNull { item ->
                    val trimmed = item.text.trim()
                    if (trimmed.isBlank()) null else item to trimmed
                }
                .mapIndexed { index, (item, trimmed) ->
                    ChecklistItem(
                        id = 0,
                        taskId = newTaskId.toInt(),
                        text = trimmed,
                        isChecked = item.isChecked,
                        position = index
                    )
                }
            if (sanitized.isNotEmpty()) {
                checklistItemDao.insertChecklistItems(sanitized)
            }
            newTaskId
        }
    }

    /**
     * Backward-compatible overload accepting plain checklist strings.
     */
    suspend fun insertTaskWithChecklist(task: Task, checklistTexts: List<String>): Long {
        val items = checklistTexts.mapIndexed { index, text ->
            ChecklistItem(taskId = 0, text = text, isChecked = false, position = index)
        }
        return insertTaskWithChecklistItems(task, items)
    }

    fun getChecklistItems(taskId: Int): LiveData<List<ChecklistItem>> =
        checklistItemDao.getChecklistItemsForTask(taskId)

    /**
     * Adds a single subtask to an existing task with the next sequential position.
     */
    suspend fun addChecklistItem(taskId: Int, text: String): Long? {
        val trimmed = text.trim()
        if (trimmed.isBlank()) return null
        return executeInTransaction {
            val nextPosition = checklistItemDao.getNextPositionForTask(taskId)
            checklistItemDao.insertChecklistItem(
                ChecklistItem(
                    id = 0,
                    taskId = taskId,
                    text = trimmed,
                    isChecked = false,
                    position = nextPosition
                )
            )
        }
    }

    suspend fun toggleChecklistItem(itemId: Int, isChecked: Boolean) {
        checklistItemDao.toggleChecklistItem(itemId, isChecked)
    }

    /**
     * Deletes a subtask and re-normalizes remaining positions sequentially (0..n-1)
     * in a single transaction.
     */
    suspend fun deleteChecklistItemAndReindex(item: ChecklistItem) {
        executeInTransaction {
            checklistItemDao.deleteChecklistItem(item)
            val remaining = checklistItemDao.getChecklistItemsForTaskSync(item.taskId)
            val reindexed = remaining.mapIndexedNotNull { index, current ->
                if (current.position != index) current.copy(position = index) else null
            }
            if (reindexed.isNotEmpty()) {
                checklistItemDao.updateChecklistItems(reindexed)
            }
        }
    }

    /**
     * Persists a new sequential order for subtasks of [taskId] inside a single transaction.
     */
    suspend fun reorderChecklistItems(taskId: Int, orderedItems: List<ChecklistItem>) {
        executeInTransaction {
            val updated = orderedItems
                .filter { it.taskId == taskId }
                .mapIndexed { index, item -> item.copy(position = index) }
            if (updated.isNotEmpty()) {
                checklistItemDao.updateChecklistItems(updated)
            }
        }
    }

    /**
     * Imports legacy checklist bullets into `checklist_item_table` ONLY if the task
     * currently has zero rows in Room, preventing duplicate subtasks atomically.
     */
    suspend fun importLegacyChecklistIfEmpty(taskId: Int, checklistTexts: List<String>): Boolean {
        val cleaned = checklistTexts.map { it.trim() }.filter { it.isNotBlank() }
        if (cleaned.isEmpty()) return false
        return executeInTransaction {
            if (checklistItemDao.getCountForTask(taskId) > 0) {
                false
            } else {
                val items = cleaned.mapIndexed { index, text ->
                    ChecklistItem(
                        id = 0,
                        taskId = taskId,
                        text = text,
                        isChecked = false,
                        position = index
                    )
                }
                checklistItemDao.insertChecklistItems(items)
                true
            }
        }
    }

    // --- Task Completion & Atomic Delete / Undo ---

    /**
     * Marks a task completed with [completedAt] without modifying any subtask checked states.
     * Idempotent: completing an already completed task keeps it completed with a valid timestamp.
     */
    suspend fun completeTask(
        taskId: Int,
        completedAt: Long = System.currentTimeMillis()
    ): Boolean {
        return executeInTransaction {
            val existing = taskDao.getTaskByIdSync(taskId) ?: return@executeInTransaction false
            if (existing.isCompleted && existing.completedAt != null) {
                return@executeInTransaction true
            }
            val effectiveCompletedAt = existing.completedAt ?: completedAt
            taskDao.updateTaskCompletion(
                taskId = taskId,
                isCompleted = true,
                completedAt = effectiveCompletedAt,
                updatedAt = completedAt
            ) > 0
        }
    }

    /**
     * Restores a completed task back to Active (`isCompleted = false`, `completedAt = null`)
     * without modifying any subtask checked states.
     * Idempotent: restoring an already active task succeeds cleanly.
     */
    suspend fun restoreTask(
        taskId: Int,
        updatedAt: Long = System.currentTimeMillis()
    ): Boolean {
        return executeInTransaction {
            val existing = taskDao.getTaskByIdSync(taskId) ?: return@executeInTransaction false
            if (!existing.isCompleted && existing.completedAt == null) {
                return@executeInTransaction true
            }
            taskDao.updateTaskCompletion(
                taskId = taskId,
                isCompleted = false,
                completedAt = null,
                updatedAt = updatedAt
            ) > 0
        }
    }

    /**
     * Atomically captures the latest [Task] and all ordered [ChecklistItem]s before deleting
     * the task (which cascades checklist deletion cleanly via SQLite FK).
     */
    suspend fun deleteTaskWithSnapshot(task: Task): DeletedTaskSnapshot {
        return executeInTransaction {
            val latestTask = taskDao.getTaskByIdSync(task.id) ?: task
            val subtasks = checklistItemDao.getChecklistItemsForTaskSync(latestTask.id)
                .map { it.copy() }
            taskDao.deleteTask(latestTask)
            DeletedTaskSnapshot(
                token = UUID.randomUUID().toString(),
                task = latestTask,
                subtasks = subtasks
            )
        }
    }

    /**
     * Atomically restores a previously deleted [Task] and all its [ChecklistItem]s
     * preserving original IDs, task relationship, text, `isChecked`, and `position`.
     * Rolls back the entire transaction if subtask restoration fails.
     */
    suspend fun restoreDeletedTask(snapshot: DeletedTaskSnapshot): Long {
        return executeInTransaction {
            val restoredTaskId = taskDao.insertTaskReturningId(snapshot.task)
            if (snapshot.subtasks.isNotEmpty()) {
                val restoredSubtasks = snapshot.subtasks.map { item ->
                    item.copy(taskId = restoredTaskId.toInt())
                }
                checklistItemDao.insertChecklistItems(restoredSubtasks)
            }
            restoredTaskId
        }
    }
}
