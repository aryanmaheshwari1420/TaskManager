package com.aryanmaheshwari.taskmanager

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import com.aryanmaheshwari.taskmanager.data.local.ChecklistItem
import com.aryanmaheshwari.taskmanager.data.local.ChecklistItemDao
import com.aryanmaheshwari.taskmanager.data.local.Task
import com.aryanmaheshwari.taskmanager.data.local.TaskDao
import com.aryanmaheshwari.taskmanager.data.local.TaskSubtaskProgress
import com.aryanmaheshwari.taskmanager.data.repository.TaskRepository
import com.aryanmaheshwari.taskmanager.widget.TaskWidgetCompletionHandler
import com.aryanmaheshwari.taskmanager.widget.WidgetCompletionOutcome
import com.aryanmaheshwari.taskmanager.widget.WidgetLaunchDestination
import com.aryanmaheshwari.taskmanager.widget.WidgetNavigation
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class TaskWidgetNavigationAndActionTest {

    // -------------------------------------------------------------------------
    // Minimal Transactional Store & Fakes for TaskRepository Tests
    // -------------------------------------------------------------------------

    private class Store {
        var nextTaskId = 1
        var nextChecklistId = 1
        val tasks = mutableListOf<Task>()
        val checklistItems = mutableListOf<ChecklistItem>()
        var failChecklistInsert = false

        suspend fun <T> runInTransaction(block: suspend () -> T): T {
            val savedTaskId = nextTaskId
            val savedChecklistId = nextChecklistId
            val tasksBackup = tasks.map { it.copy() }
            val checklistBackup = checklistItems.map { it.copy() }
            return try {
                block()
            } catch (t: Throwable) {
                nextTaskId = savedTaskId
                nextChecklistId = savedChecklistId
                tasks.clear()
                tasks.addAll(tasksBackup)
                checklistItems.clear()
                checklistItems.addAll(checklistBackup)
                throw t
            }
        }
    }

    private class FakeTaskDao(private val store: Store) : TaskDao {
        override suspend fun insertTask(task: Task) {
            insertTaskReturningId(task)
        }

        override suspend fun insertTaskReturningId(task: Task): Long {
            val id = if (task.id == 0) store.nextTaskId++ else task.id
            store.tasks.add(task.copy(id = id))
            return id.toLong()
        }

        override suspend fun updateTask(task: Task) {
            val idx = store.tasks.indexOfFirst { it.id == task.id }
            if (idx != -1) store.tasks[idx] = task.copy()
        }

        override suspend fun deleteTask(task: Task) {
            store.tasks.removeAll { it.id == task.id }
            store.checklistItems.removeAll { it.taskId == task.id }
        }

        override fun getAllTasks(): LiveData<List<Task>> = MutableLiveData(store.tasks.toList())

        override suspend fun getActiveTasksSync(): List<Task> =
            store.tasks.filter { !it.isCompleted }.sortedByDescending { it.id }.map { it.copy() }

        override fun searchTasks(query: String): LiveData<List<Task>> = MutableLiveData(emptyList())

        override suspend fun countByTitle(title: String): Int = store.tasks.count { it.title == title }

        override suspend fun getTaskByIdSync(taskId: Int): Task? =
            store.tasks.firstOrNull { it.id == taskId }?.copy()

        override suspend fun updateTaskCompletion(
            taskId: Int,
            isCompleted: Boolean,
            completedAt: Long?,
            updatedAt: Long
        ): Int {
            val idx = store.tasks.indexOfFirst { it.id == taskId }
            if (idx == -1) return 0
            store.tasks[idx] = store.tasks[idx].copy(
                isCompleted = isCompleted,
                completedAt = completedAt,
                updatedAt = updatedAt
            )
            return 1
        }
    }

    private class FakeChecklistDao(private val store: Store) : ChecklistItemDao {
        override suspend fun insertChecklistItem(item: ChecklistItem): Long {
            val id = if (item.id == 0) store.nextChecklistId++ else item.id
            store.checklistItems.add(item.copy(id = id))
            return id.toLong()
        }

        override suspend fun insertChecklistItems(items: List<ChecklistItem>) {
            if (store.failChecklistInsert) throw IllegalStateException("Simulated checklist failure")
            items.forEach { insertChecklistItem(it) }
        }

        override suspend fun updateChecklistItem(item: ChecklistItem) {
            val idx = store.checklistItems.indexOfFirst { it.id == item.id }
            if (idx != -1) store.checklistItems[idx] = item.copy()
        }

        override suspend fun updateChecklistItems(items: List<ChecklistItem>) {
            items.forEach { updateChecklistItem(it) }
        }

        override suspend fun deleteChecklistItem(item: ChecklistItem) {
            store.checklistItems.removeAll { it.id == item.id }
        }

        override fun getChecklistItemsForTask(taskId: Int): LiveData<List<ChecklistItem>> =
            MutableLiveData(emptyList())

        override suspend fun getChecklistItemsForTaskSync(taskId: Int): List<ChecklistItem> =
            store.checklistItems.filter { it.taskId == taskId }.map { it.copy() }

        override suspend fun getCountForTask(taskId: Int): Int =
            store.checklistItems.count { it.taskId == taskId }

        override suspend fun getNextPositionForTask(taskId: Int): Int =
            (store.checklistItems.filter { it.taskId == taskId }.maxOfOrNull { it.position } ?: -1) + 1

        override suspend fun toggleChecklistItem(itemId: Int, isChecked: Boolean) {
            val idx = store.checklistItems.indexOfFirst { it.id == itemId }
            if (idx != -1) store.checklistItems[idx] = store.checklistItems[idx].copy(isChecked = isChecked)
        }

        override fun getSubtaskProgressForAllTasks(): LiveData<List<TaskSubtaskProgress>> =
            MutableLiveData(emptyList())

        override suspend fun getSubtaskProgressForAllTasksSync(): List<TaskSubtaskProgress> =
            emptyList()

        override suspend fun deleteChecklistItemsForTask(taskId: Int) {
            store.checklistItems.removeAll { it.taskId == taskId }
        }
    }

    // =========================================================================
    // 1. TASK-ID, INVALID-ID & QUICK-ADD ROUTING (COLD & WARM START)
    // =========================================================================

    @Test
    fun routing_resolvesValidTaskIdQuickAddInvalidIdsAndStandardLauncher() {
        // Standard launcher intent (no widget action or task extra)
        assertEquals(
            WidgetLaunchDestination.None,
            WidgetNavigation.resolveDestination(
                action = "android.intent.action.MAIN",
                hasTaskIdExtra = false,
                taskId = WidgetNavigation.INVALID_TASK_ID
            )
        )

        // Open task via explicit ACTION_OPEN_TASK + valid positive ID
        assertEquals(
            WidgetLaunchDestination.OpenTask(42),
            WidgetNavigation.resolveDestination(
                action = WidgetNavigation.ACTION_OPEN_TASK,
                hasTaskIdExtra = true,
                taskId = 42
            )
        )

        // Open task via canonical EXTRA_TASK_ID even if action is null
        assertEquals(
            WidgetLaunchDestination.OpenTask(7),
            WidgetNavigation.resolveDestination(
                action = null,
                hasTaskIdExtra = true,
                taskId = 7
            )
        )

        // Quick Add action
        assertEquals(
            WidgetLaunchDestination.QuickAdd,
            WidgetNavigation.resolveDestination(
                action = WidgetNavigation.ACTION_QUICK_ADD,
                hasTaskIdExtra = false,
                taskId = WidgetNavigation.INVALID_TASK_ID
            )
        )

        // Invalid task IDs (missing, 0, negative)
        assertEquals(
            WidgetLaunchDestination.InvalidTask,
            WidgetNavigation.resolveDestination(
                action = WidgetNavigation.ACTION_OPEN_TASK,
                hasTaskIdExtra = false,
                taskId = WidgetNavigation.INVALID_TASK_ID
            )
        )
        assertEquals(
            WidgetLaunchDestination.InvalidTask,
            WidgetNavigation.resolveDestination(
                action = WidgetNavigation.ACTION_OPEN_TASK,
                hasTaskIdExtra = true,
                taskId = 0
            )
        )
        assertEquals(
            WidgetLaunchDestination.InvalidTask,
            WidgetNavigation.resolveDestination(
                action = null,
                hasTaskIdExtra = true,
                taskId = -9
            )
        )
    }

    @Test
    fun routing_supportsColdStartOneShotConsumptionAndWarmStartOverrides() {
        // Cold start: widget opens task 15
        var currentAction: String? = WidgetNavigation.ACTION_OPEN_TASK
        var hasExtra = true
        var currentTaskId = 15

        assertEquals(
            WidgetLaunchDestination.OpenTask(15),
            WidgetNavigation.resolveDestination(currentAction, hasExtra, currentTaskId)
        )

        // Extras cleared after consumption -> rotation / re-check does not re-open
        currentAction = null
        hasExtra = false
        currentTaskId = WidgetNavigation.INVALID_TASK_ID
        assertEquals(
            WidgetLaunchDestination.None,
            WidgetNavigation.resolveDestination(currentAction, hasExtra, currentTaskId)
        )

        // Warm start (onNewIntent): user taps Quick Add from widget while app is alive
        currentAction = WidgetNavigation.ACTION_QUICK_ADD
        assertEquals(
            WidgetLaunchDestination.QuickAdd,
            WidgetNavigation.resolveDestination(currentAction, hasExtra, currentTaskId)
        )

        // Warm start (onNewIntent): user taps a different task (99) from widget
        currentAction = WidgetNavigation.ACTION_OPEN_TASK
        hasExtra = true
        currentTaskId = 99
        assertEquals(
            WidgetLaunchDestination.OpenTask(99),
            WidgetNavigation.resolveDestination(currentAction, hasExtra, currentTaskId)
        )
    }

    // =========================================================================
    // 2. CHECKBOX COMPLETION, SUBTASK PRESERVATION & REFRESH DEDUPLICATION
    // =========================================================================

    @Test
    fun completionHandler_completesTaskPreservesSubtasksAndRefreshesOnceWithoutDuplicates(): Unit = runBlocking {
        val store = Store()
        val refreshCount = AtomicInteger(0)
        val repo = TaskRepository(
            taskDao = FakeTaskDao(store),
            checklistItemDao = FakeChecklistDao(store),
            runInTransaction = { block -> store.runInTransaction { block() } },
            onDataChanged = { refreshCount.incrementAndGet() }
        )

        val taskId = repo.insertTaskWithChecklistItems(
            Task(title = "Ship widget batch 2", description = ""),
            listOf(
                ChecklistItem(taskId = 0, text = "Step 1", isChecked = true),
                ChecklistItem(taskId = 0, text = "Step 2", isChecked = false)
            )
        ).toInt()
        // Initial insert triggered 1 post-commit refresh; reset counter for completion check
        assertEquals(1, refreshCount.get())
        refreshCount.set(0)

        var now = 50_000L
        val handler = TaskWidgetCompletionHandler(
            completeTask = { id, ts -> repo.completeTask(id, ts) },
            clock = { now }
        )

        // Invalid IDs ignored with 0 refreshes
        assertEquals(WidgetCompletionOutcome.IGNORED_INVALID_ID, handler.handleCompleteTap(0))
        assertEquals(WidgetCompletionOutcome.IGNORED_INVALID_ID, handler.handleCompleteTap(-3))
        assertEquals(0, refreshCount.get())

        // Missing / deleted task ID returns NOT_FOUND_OR_UNCHANGED with 0 refreshes
        assertEquals(WidgetCompletionOutcome.NOT_FOUND_OR_UNCHANGED, handler.handleCompleteTap(999))
        assertEquals(0, refreshCount.get())

        // Valid checkbox tap completes task, preserves subtasks, fires exactly 1 post-commit refresh
        assertEquals(WidgetCompletionOutcome.COMPLETED, handler.handleCompleteTap(taskId))
        val completedTask = store.tasks.first { it.id == taskId }
        assertTrue(completedTask.isCompleted)
        assertEquals(50_000L, completedTask.completedAt)
        assertEquals(
            listOf(true, false),
            store.checklistItems.filter { it.taskId == taskId }.map { it.isChecked }
        )
        assertEquals(1, refreshCount.get())
        assertEquals(0, handler.inFlightCount())

        // Sequential duplicate tap on already-completed task -> preserves completedAt & fires 0 extra refreshes!
        now = 99_999L
        assertEquals(WidgetCompletionOutcome.COMPLETED, handler.handleCompleteTap(taskId))
        assertEquals(50_000L, store.tasks.first { it.id == taskId }.completedAt)
        assertEquals(1, refreshCount.get())
    }

    @Test
    fun completionHandler_blocksConcurrentDuplicateTapsAndCleansUpAfterFailure(): Unit = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val dbCalls = AtomicInteger(0)

        val handler = TaskWidgetCompletionHandler(
            completeTask = { _, _ ->
                dbCalls.incrementAndGet()
                entered.complete(Unit)
                release.await()
                true
            }
        )

        val firstTap = async { handler.handleCompleteTap(10) }
        entered.await()

        // Second rapid tap while first is in flight MUST be ignored immediately
        assertEquals(
            WidgetCompletionOutcome.IGNORED_DUPLICATE_IN_FLIGHT,
            handler.handleCompleteTap(10)
        )
        assertEquals(1, dbCalls.get())
        assertEquals(1, handler.inFlightCount())

        release.complete(Unit)
        assertEquals(WidgetCompletionOutcome.COMPLETED, firstTap.await())
        assertEquals(0, handler.inFlightCount())

        // Error path must still release in-flight lock so subsequent retries work
        val failingHandler = TaskWidgetCompletionHandler(
            completeTask = { _, _ -> throw IllegalStateException("DB busy") }
        )
        assertEquals(WidgetCompletionOutcome.FAILED, failingHandler.handleCompleteTap(10))
        assertEquals(0, failingHandler.inFlightCount())
    }

    @Test
    fun repository_triggersRefreshAfterSuccessfulSavesAndNeverOnRollback(): Unit = runBlocking {
        val store = Store()
        val refreshCount = AtomicInteger(0)
        val repo = TaskRepository(
            taskDao = FakeTaskDao(store),
            checklistItemDao = FakeChecklistDao(store),
            runInTransaction = { block -> store.runInTransaction { block() } },
            onDataChanged = { refreshCount.incrementAndGet() }
        )

        // Normal Quick Add save path (insert) triggers 1 refresh
        repo.insert(Task(title = "Quick Added Task", description = ""))
        assertEquals(1, refreshCount.get())

        // Rolled-back insertTaskWithChecklistItems MUST NOT trigger a refresh
        store.failChecklistInsert = true
        try {
            repo.insertTaskWithChecklistItems(
                Task(title = "Rolled Back Task", description = ""),
                listOf(ChecklistItem(taskId = 0, text = "Sub 1", isChecked = false))
            )
            fail("Expected checklist failure")
        } catch (_: IllegalStateException) {
            // Expected
        }
        assertEquals("Rollback must not trigger widget refresh", 1, refreshCount.get())
        assertFalse(store.tasks.any { it.title == "Rolled Back Task" })
    }
}
