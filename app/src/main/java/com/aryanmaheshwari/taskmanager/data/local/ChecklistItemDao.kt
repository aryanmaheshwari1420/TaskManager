package com.aryanmaheshwari.taskmanager.data.local

import androidx.lifecycle.LiveData
import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update

data class TaskSubtaskProgress(
    val taskId: Int,
    val totalCount: Int,
    val completedCount: Int
) {
    val isAllCompleted: Boolean
        get() = totalCount > 0 && completedCount >= totalCount

    fun formatBadge(): String = "$completedCount/$totalCount"
}

@Dao
interface ChecklistItemDao {

    @Insert
    suspend fun insertChecklistItem(item: ChecklistItem): Long

    @Insert
    suspend fun insertChecklistItems(items: List<ChecklistItem>)

    @Update
    suspend fun updateChecklistItem(item: ChecklistItem)

    @Update
    suspend fun updateChecklistItems(items: List<ChecklistItem>)

    @Delete
    suspend fun deleteChecklistItem(item: ChecklistItem)

    @Query("SELECT * FROM checklist_item_table WHERE taskId = :taskId ORDER BY position ASC, id ASC")
    fun getChecklistItemsForTask(taskId: Int): LiveData<List<ChecklistItem>>

    @Query("SELECT * FROM checklist_item_table WHERE taskId = :taskId ORDER BY position ASC, id ASC")
    suspend fun getChecklistItemsForTaskSync(taskId: Int): List<ChecklistItem>

    @Query("SELECT COUNT(*) FROM checklist_item_table WHERE taskId = :taskId")
    suspend fun getCountForTask(taskId: Int): Int

    @Query("SELECT COALESCE(MAX(position), -1) + 1 FROM checklist_item_table WHERE taskId = :taskId")
    suspend fun getNextPositionForTask(taskId: Int): Int

    @Query("UPDATE checklist_item_table SET isChecked = :isChecked WHERE id = :itemId")
    suspend fun toggleChecklistItem(itemId: Int, isChecked: Boolean)

    @Query(
        """
        SELECT taskId,
               COUNT(*) AS totalCount,
               SUM(CASE WHEN isChecked = 1 THEN 1 ELSE 0 END) AS completedCount
        FROM checklist_item_table
        GROUP BY taskId
        """
    )
    fun getSubtaskProgressForAllTasks(): LiveData<List<TaskSubtaskProgress>>

    @Query(
        """
        SELECT taskId,
               COUNT(*) AS totalCount,
               SUM(CASE WHEN isChecked = 1 THEN 1 ELSE 0 END) AS completedCount
        FROM checklist_item_table
        GROUP BY taskId
        """
    )
    suspend fun getSubtaskProgressForAllTasksSync(): List<TaskSubtaskProgress>

    @Query("DELETE FROM checklist_item_table WHERE taskId = :taskId")
    suspend fun deleteChecklistItemsForTask(taskId: Int)
}
