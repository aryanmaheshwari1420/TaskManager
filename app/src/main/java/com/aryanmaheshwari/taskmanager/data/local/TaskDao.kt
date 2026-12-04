package com.aryanmaheshwari.taskmanager.data.local

import androidx.lifecycle.LiveData
import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update

@Dao
interface TaskDao {

    @Insert
    suspend fun insertTask(task: Task)

    @Insert
    suspend fun insertTaskReturningId(task: Task): Long

    @Update
    suspend fun updateTask(task: Task)

    @Delete
    suspend fun deleteTask(task: Task)

    // Returns newest first
    @Query("SELECT * FROM task_table ORDER BY id DESC")
    fun getAllTasks(): LiveData<List<Task>>

    @Query("SELECT * FROM task_table WHERE isCompleted = 0 ORDER BY id DESC")
    suspend fun getActiveTasksSync(): List<Task>

    // % wildcards allow partial title match
    @Query("SELECT * FROM task_table WHERE title LIKE :query ORDER BY id DESC")
    fun searchTasks(query: String): LiveData<List<Task>>

    @Query("SELECT COUNT(*) FROM task_table WHERE title = :title")
    suspend fun countByTitle(title: String): Int

    @Query("SELECT * FROM task_table WHERE id = :taskId LIMIT 1")
    suspend fun getTaskByIdSync(taskId: Int): Task?

    @Query(
        """
        UPDATE task_table
        SET isCompleted = :isCompleted,
            completedAt = :completedAt,
            updatedAt = :updatedAt
        WHERE id = :taskId
        """
    )
    suspend fun updateTaskCompletion(
        taskId: Int,
        isCompleted: Boolean,
        completedAt: Long?,
        updatedAt: Long
    ): Int
}
