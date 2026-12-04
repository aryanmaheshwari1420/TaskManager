package com.aryanmaheshwari.taskmanager

import android.app.Application
import androidx.arch.core.executor.ArchTaskExecutor
import androidx.arch.core.executor.TaskExecutor
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.Observer
import com.aryanmaheshwari.taskmanager.data.local.ChecklistItem
import com.aryanmaheshwari.taskmanager.data.local.ChecklistItemDao
import com.aryanmaheshwari.taskmanager.data.local.Task
import com.aryanmaheshwari.taskmanager.data.local.TaskDao
import com.aryanmaheshwari.taskmanager.data.local.TaskPriority
import com.aryanmaheshwari.taskmanager.data.local.TaskSource
import com.aryanmaheshwari.taskmanager.data.local.TaskSubtaskProgress
import com.aryanmaheshwari.taskmanager.data.repository.TaskRepository
import com.aryanmaheshwari.taskmanager.ui.viewmodel.TaskListItem
import com.aryanmaheshwari.taskmanager.ui.viewmodel.TaskUiEvent
import com.aryanmaheshwari.taskmanager.ui.viewmodel.TaskViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class TaskCompletionTest {

    @Before
    fun setupArchExecutor() {
        ArchTaskExecutor.getInstance().setDelegate(object : TaskExecutor() {
            override fun executeOnDiskIO(runnable: Runnable) = runnable.run()
            override fun postToMainThread(runnable: Runnable) = runnable.run()
            override fun isMainThread(): Boolean = true
        })
    }

    @After
    fun tearDownArchExecutor() {
        ArchTaskExecutor.getInstance().setDelegate(null)
    }

    // -------------------------------------------------------------------------
    // Reactive Transactional In-Memory Store & DAOs
    // -------------------------------------------------------------------------

    private class ReactiveStore {
        var nextTaskId = 1
        var nextChecklistId = 1
        val tasks = mutableListOf<Task>()
        val checklistItems = mutableListOf<ChecklistItem>()

        val tasksLiveData = MutableLiveData<List<Task>>(emptyList())
        val progressLiveData = MutableLiveData<List<TaskSubtaskProgress>>(emptyList())

        var failOnComplete = false
        var failOnRestore = false
        var failOnDelete = false
        var failOnChecklistBatchInsert = false

        fun notifyLiveData() {
            tasksLiveData.value = tasks.sortedByDescending { it.id }.map { it.copy() }
            progressLiveData.value = checklistItems.groupBy { it.taskId }.map { (taskId, items) ->
                TaskSubtaskProgress(
                    taskId = taskId,
                    totalCount = items.size,
                    completedCount = items.count { it.isChecked }
                )
            }
        }

        suspend fun <T> runInTransaction(block: suspend () -> T): T {
            val savedTaskId = nextTaskId
            val savedChecklistId = nextChecklistId
            val tasksBackup = tasks.map { it.copy() }
            val checklistBackup = checklistItems.map { it.copy() }
            return try {
                val res = block()
                notifyLiveData()
                res
            } catch (e: Throwable) {
                nextTaskId = savedTaskId
                nextChecklistId = savedChecklistId
                tasks.clear()
                tasks.addAll(tasksBackup)
                checklistItems.clear()
                checklistItems.addAll(checklistBackup)
                notifyLiveData()
                throw e
            }
        }
    }

    private class FakeTaskDao(private val store: ReactiveStore) : TaskDao {
        override suspend fun insertTask(task: Task) {
            insertTaskReturningId(task)
            store.notifyLiveData()
        }

        override suspend fun insertTaskReturningId(task: Task): Long {
            val id = if (task.id == 0) store.nextTaskId++ else {
                if (task.id >= store.nextTaskId) store.nextTaskId = task.id + 1
                task.id
            }
            if (store.tasks.any { it.id == id }) {
                throw IllegalStateException("UNIQUE constraint failed: task_table.id ($id)")
            }
            store.tasks.add(task.copy(id = id))
            return id.toLong()
        }

        override suspend fun updateTask(task: Task) {
            val idx = store.tasks.indexOfFirst { it.id == task.id }
            if (idx != -1) store.tasks[idx] = task.copy()
            store.notifyLiveData()
        }

        override suspend fun deleteTask(task: Task) {
            if (store.failOnDelete) throw IllegalStateException("Simulated DB delete failure")
            store.tasks.removeAll { it.id == task.id }
            // Simulate SQLite ON DELETE CASCADE on checklist_item_table
            store.checklistItems.removeAll { it.taskId == task.id }
        }

        override fun getAllTasks(): LiveData<List<Task>> = store.tasksLiveData

        override suspend fun getActiveTasksSync(): List<Task> =
            store.tasks.filter { !it.isCompleted }.sortedByDescending { it.id }.map { it.copy() }

        override fun searchTasks(query: String): LiveData<List<Task>> {
            val needle = query.trim('%').lowercase()
            return MutableLiveData(
                store.tasks
                    .filter { it.title.lowercase().contains(needle) }
                    .sortedByDescending { it.id }
                    .map { it.copy() }
            )
        }

        override suspend fun countByTitle(title: String): Int = store.tasks.count { it.title == title }

        override suspend fun getTaskByIdSync(taskId: Int): Task? =
            store.tasks.firstOrNull { it.id == taskId }?.copy()

        override suspend fun updateTaskCompletion(
            taskId: Int,
            isCompleted: Boolean,
            completedAt: Long?,
            updatedAt: Long
        ): Int {
            if (isCompleted && store.failOnComplete) throw IllegalStateException("Simulated complete error")
            if (!isCompleted && store.failOnRestore) throw IllegalStateException("Simulated restore error")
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

    private class FakeChecklistDao(private val store: ReactiveStore) : ChecklistItemDao {
        override suspend fun insertChecklistItem(item: ChecklistItem): Long {
            val id = if (item.id == 0) store.nextChecklistId++ else {
                if (item.id >= store.nextChecklistId) store.nextChecklistId = item.id + 1
                item.id
            }
            store.checklistItems.add(item.copy(id = id))
            return id.toLong()
        }

        override suspend fun insertChecklistItems(items: List<ChecklistItem>) {
            if (store.failOnChecklistBatchInsert) {
                throw IllegalStateException("Simulated checklist restore failure")
            }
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
            MutableLiveData(sortedForTask(taskId))

        override suspend fun getChecklistItemsForTaskSync(taskId: Int): List<ChecklistItem> =
            sortedForTask(taskId)

        override suspend fun getCountForTask(taskId: Int): Int =
            store.checklistItems.count { it.taskId == taskId }

        override suspend fun getNextPositionForTask(taskId: Int): Int =
            (store.checklistItems.filter { it.taskId == taskId }.maxOfOrNull { it.position } ?: -1) + 1

        override suspend fun toggleChecklistItem(itemId: Int, isChecked: Boolean) {
            val idx = store.checklistItems.indexOfFirst { it.id == itemId }
            if (idx != -1) store.checklistItems[idx] = store.checklistItems[idx].copy(isChecked = isChecked)
            store.notifyLiveData()
        }

        override fun getSubtaskProgressForAllTasks(): LiveData<List<TaskSubtaskProgress>> =
            store.progressLiveData

        override suspend fun getSubtaskProgressForAllTasksSync(): List<TaskSubtaskProgress> =
            store.checklistItems.groupBy { it.taskId }.map { (taskId, items) ->
                TaskSubtaskProgress(
                    taskId = taskId,
                    totalCount = items.size,
                    completedCount = items.count { it.isChecked }
                )
            }

        override suspend fun deleteChecklistItemsForTask(taskId: Int) {
            store.checklistItems.removeAll { it.taskId == taskId }
        }

        private fun sortedForTask(taskId: Int): List<ChecklistItem> =
            store.checklistItems
                .filter { it.taskId == taskId }
                .sortedWith(compareBy<ChecklistItem> { it.position }.thenBy { it.id })
                .map { it.copy() }
    }

    private fun createRepo(store: ReactiveStore): TaskRepository = TaskRepository(
        taskDao = FakeTaskDao(store),
        checklistItemDao = FakeChecklistDao(store),
        runInTransaction = { block -> store.runInTransaction { block() } }
    )

    private fun createViewModel(
        store: ReactiveStore,
        clock: () -> Long = { 1_760_000_000_000L }
    ): TaskViewModel = TaskViewModel(
        application = Application(),
        repository = createRepo(store),
        sharedPref = null,
        ioDispatcher = Dispatchers.Unconfined,
        mainDispatcher = Dispatchers.Unconfined,
        clock = clock
    )

    private fun <T> LiveData<T>.observeForeverAndKeep(): Observer<T> {
        val observer = Observer<T> {}
        observeForever(observer)
        return observer
    }

    // =========================================================================
    // REPOSITORY / DATABASE TESTS (Items 1 - 15)
    // =========================================================================

    @Test
    fun completeAndRestoreTask_updatesIsCompletedAndCompletedAtAccurately(): Unit = runBlocking {
        val store = ReactiveStore()
        val repo = createRepo(store)
        val taskId = repo.insertTaskWithChecklistItems(
            Task(title = "Ship feature", description = "Priority: HIGH"),
            emptyList()
        ).toInt()

        // 1 & 2: Complete active task & verify completedAt populated
        val completed = repo.completeTask(taskId, completedAt = 10_000L)
        assertTrue(completed)
        val afterComplete = store.tasks.first { it.id == taskId }
        assertTrue(afterComplete.isCompleted)
        assertEquals(10_000L, afterComplete.completedAt)

        // 3 & 4: Restore completed task & verify completedAt is null
        val restored = repo.restoreTask(taskId, updatedAt = 20_000L)
        assertTrue(restored)
        val afterRestore = store.tasks.first { it.id == taskId }
        assertFalse(afterRestore.isCompleted)
        assertNull(afterRestore.completedAt)
    }

    @Test
    fun idempotentCompletionAndRestoration_handlesAlreadyCompletedAndAlreadyActiveTasks(): Unit = runBlocking {
        val store = ReactiveStore()
        val repo = createRepo(store)
        val taskId = repo.insertTaskWithChecklistItems(
            Task(title = "Idempotent Task", description = ""),
            emptyList()
        ).toInt()

        // 6: Restore already active task
        assertTrue(repo.restoreTask(taskId, updatedAt = 1_000L))
        assertFalse(store.tasks.first { it.id == taskId }.isCompleted)
        assertNull(store.tasks.first { it.id == taskId }.completedAt)

        // 5: Complete active task, then complete already completed task (preserves original completedAt)
        assertTrue(repo.completeTask(taskId, completedAt = 5_000L))
        assertTrue(repo.completeTask(taskId, completedAt = 9_999L))
        val task = store.tasks.first { it.id == taskId }
        assertTrue(task.isCompleted)
        assertEquals(5_000L, task.completedAt)
    }

    @Test
    fun deleteAndAtomicRestore_preservesTaskAndAllSubtaskIdsCheckedStatesAndPositions(): Unit = runBlocking {
        val store = ReactiveStore()
        val repo = createRepo(store)

        val taskId = repo.insertTaskWithChecklistItems(
            Task(
                title = "AI Project Plan",
                description = "Detailed plan",
                priority = TaskPriority.URGENT,
                categoryId = null,
                source = TaskSource.AI_TEXT,
                createdAt = null,
                updatedAt = null
            ),
            listOf(
                ChecklistItem(taskId = 0, text = "Subtask 0", isChecked = false),
                ChecklistItem(taskId = 0, text = "Subtask 1", isChecked = true),
                ChecklistItem(taskId = 0, text = "Subtask 2", isChecked = false)
            )
        ).toInt()
        repo.completeTask(taskId, completedAt = 42_000L)

        val originalTask = store.tasks.first { it.id == taskId }
        val originalSubtasks = FakeChecklistDao(store).getChecklistItemsForTaskSync(taskId)
        assertEquals(3, originalSubtasks.size)

        // 7 & 8: Delete task -> verifies task and associated subtasks are deleted
        val snapshot = repo.deleteTaskWithSnapshot(originalTask)
        assertTrue(store.tasks.isEmpty())
        assertTrue(store.checklistItems.isEmpty())

        // 9, 10, 11, 12, 13: Restore deleted task atomically -> verifies IDs, checked states, positions, fields
        val restoredId = repo.restoreDeletedTask(snapshot)
        assertEquals(originalTask.id.toLong(), restoredId)

        val restoredTask = store.tasks.first { it.id == originalTask.id }
        assertEquals(originalTask, restoredTask)

        val restoredSubtasks = FakeChecklistDao(store).getChecklistItemsForTaskSync(originalTask.id)
        assertEquals(originalSubtasks.map { it.id }, restoredSubtasks.map { it.id })
        assertEquals(originalSubtasks.map { it.taskId }, restoredSubtasks.map { it.taskId })
        assertEquals(originalSubtasks.map { it.text }, restoredSubtasks.map { it.text })
        assertEquals(listOf(false, true, false), restoredSubtasks.map { it.isChecked })
        assertEquals(listOf(0, 1, 2), restoredSubtasks.map { it.position })
    }

    @Test
    fun restoreDeletedTask_rollsBackAtomicallyWhenChecklistInsertFails(): Unit = runBlocking {
        val store = ReactiveStore()
        val repo = createRepo(store)

        val taskId = repo.insertTaskWithChecklistItems(
            Task(title = "Rollback Test", description = ""),
            listOf(ChecklistItem(taskId = 0, text = "Step 1", isChecked = true))
        ).toInt()
        val snapshot = repo.deleteTaskWithSnapshot(store.tasks.first { it.id == taskId })

        // 14: Fail during subtask restoration -> entire restore transaction rolls back
        store.failOnChecklistBatchInsert = true
        try {
            repo.restoreDeletedTask(snapshot)
            fail("Expected checklist restore failure")
        } catch (expected: IllegalStateException) {
            assertTrue(expected.message?.contains("Simulated") == true)
        }

        assertTrue("Partial task must be rolled back on restore failure", store.tasks.isEmpty())
        assertTrue("No orphaned checklist rows allowed", store.checklistItems.isEmpty())
    }

    @Test
    fun multipleTasksCompletedIndependently_andSubtaskStatesAreNeverOverwritten(): Unit = runBlocking {
        val store = ReactiveStore()
        val repo = createRepo(store)

        // Edge cases: no subtasks, unchecked subtasks, partially checked, all checked
        val idNone = repo.insertTaskWithChecklistItems(Task(title = "No Subtasks", description = ""), emptyList()).toInt()
        val idUnchecked = repo.insertTaskWithChecklistItems(
            Task(title = "Unchecked Subtasks", description = ""),
            listOf(ChecklistItem(taskId = 0, text = "U1", isChecked = false))
        ).toInt()
        val idPartial = repo.insertTaskWithChecklistItems(
            Task(title = "Partial Subtasks", description = ""),
            listOf(
                ChecklistItem(taskId = 0, text = "P1", isChecked = true),
                ChecklistItem(taskId = 0, text = "P2", isChecked = false)
            )
        ).toInt()
        val idAllChecked = repo.insertTaskWithChecklistItems(
            Task(title = "All Checked Subtasks", description = ""),
            listOf(ChecklistItem(taskId = 0, text = "A1", isChecked = true))
        ).toInt()

        // 15: Complete three independently, leave idNone active
        repo.completeTask(idUnchecked, completedAt = 100L)
        repo.completeTask(idPartial, completedAt = 200L)
        repo.completeTask(idAllChecked, completedAt = 300L)

        assertFalse(store.tasks.first { it.id == idNone }.isCompleted)
        assertTrue(store.tasks.first { it.id == idUnchecked }.isCompleted)
        assertTrue(store.tasks.first { it.id == idPartial }.isCompleted)
        assertTrue(store.tasks.first { it.id == idAllChecked }.isCompleted)

        // Subtask checked states MUST remain untouched
        assertEquals(listOf(false), FakeChecklistDao(store).getChecklistItemsForTaskSync(idUnchecked).map { it.isChecked })
        assertEquals(listOf(true, false), FakeChecklistDao(store).getChecklistItemsForTaskSync(idPartial).map { it.isChecked })
        assertEquals(listOf(true), FakeChecklistDao(store).getChecklistItemsForTaskSync(idAllChecked).map { it.isChecked })
    }

    // =========================================================================
    // VIEWMODEL TESTS (Items 1 - 8 + Edge Cases)
    // =========================================================================

    @Test
    fun viewModel_completionRestorationSectionsSortingAndSubtaskProgress(): Unit = runBlocking {
        val store = ReactiveStore()
        var currentTime = 1_000L
        val vm = createViewModel(store) { currentTime }
        val repo = createRepo(store)

        val activeObs = vm.activeTasks.observeForeverAndKeep()
        val completedObs = vm.completedTasks.observeForeverAndKeep()
        val itemsObs = vm.taskListItems.observeForeverAndKeep()
        val progressObs = vm.subtaskProgressMap.observeForeverAndKeep()

        try {
            // Both sections empty -> empty list
            assertTrue(vm.taskListItems.value.orEmpty().isEmpty())

            val id1 = repo.insertTaskWithChecklistItems(
                Task(title = "Legacy Task", description = "Notes\n\nPriority: LOW", createdAt = null, updatedAt = null),
                listOf(
                    ChecklistItem(taskId = 0, text = "S1", isChecked = true),
                    ChecklistItem(taskId = 0, text = "S2", isChecked = false)
                )
            ).toInt()
            val id2 = repo.insertTaskWithChecklistItems(
                Task(title = "AI Task", description = "Priority: HIGH", source = TaskSource.AI_TEXT),
                emptyList()
            ).toInt()

            // Only Active tasks present -> no Completed header
            assertEquals(2, vm.activeTasks.value?.size)
            assertEquals(0, vm.completedTasks.value?.size)
            assertFalse(vm.taskListItems.value!!.any { it is TaskListItem.SectionHeader && it.isCompletedSection })

            // Subtask progress map available for id1 (1/2)
            assertEquals("1/2", vm.subtaskProgressMap.value?.get(id1)?.formatBadge())

            // Complete id1 at t=1000, then id2 at t=2000 (rapid consecutive completions)
            currentTime = 1_000L
            vm.completeTask(store.tasks.first { it.id == id1 })
            currentTime = 2_000L
            vm.completeTask(store.tasks.first { it.id == id2 })

            // Active empty -> shows EmptyActiveHint; Completed sorted newest-first (id2 then id1)
            assertEquals(0, vm.activeTasks.value?.size)
            assertEquals(listOf(id2, id1), vm.completedTasks.value?.map { it.id })
            assertTrue(vm.taskListItems.value!!.any { it is TaskListItem.EmptyActiveHint })

            // Collapse Completed section -> completed rows hidden, header still visible
            vm.toggleCompletedSection()
            assertEquals(false, vm.isCompletedExpanded.value)
            assertFalse(vm.taskListItems.value!!.any { it is TaskListItem.TaskRow })
            assertTrue(vm.taskListItems.value!!.any { it is TaskListItem.SectionHeader && it.isCompletedSection && it.count == 2 })

            // Expand Completed section again -> completed rows return with subtask progress intact
            vm.toggleCompletedSection()
            val row1 = vm.taskListItems.value!!.filterIsInstance<TaskListItem.TaskRow>().first { it.task.id == id1 }
            assertEquals("1/2", row1.subtaskProgress?.formatBadge())

            // Restore id1 -> moves back to Active, id2 remains Completed
            vm.restoreTask(row1.task)
            assertEquals(listOf(id1), vm.activeTasks.value?.map { it.id })
            assertEquals(listOf(id2), vm.completedTasks.value?.map { it.id })
        } finally {
            vm.activeTasks.removeObserver(activeObs)
            vm.completedTasks.removeObserver(completedObs)
            vm.taskListItems.removeObserver(itemsObs)
            vm.subtaskProgressMap.removeObserver(progressObs)
        }
    }

    @Test
    fun viewModel_deleteWithUndo_rapidConsecutiveDeletesAndSingleUseUndoGuard(): Unit = runBlocking {
        val store = ReactiveStore()
        val vm = createViewModel(store)
        val repo = createRepo(store)

        val progressObs = vm.subtaskProgressMap.observeForeverAndKeep()
        val activeObs = vm.activeTasks.observeForeverAndKeep()

        try {
            val idA = repo.insertTaskWithChecklistItems(
                Task(title = "Task A", description = ""),
                listOf(ChecklistItem(taskId = 0, text = "A-1", isChecked = true))
            ).toInt()
            val idB = repo.insertTaskWithChecklistItems(
                Task(title = "Task B", description = ""),
                listOf(
                    ChecklistItem(taskId = 0, text = "B-1", isChecked = false),
                    ChecklistItem(taskId = 0, text = "B-2", isChecked = true)
                )
            ).toInt()

            // Delete Task A, capture token A
            vm.deleteTaskWithUndo(store.tasks.first { it.id == idA })
            val eventA = vm.uiEvent.value as TaskUiEvent.TaskDeleted
            vm.consumeUiEvent()

            // Immediately delete Task B before Task A's Undo expires -> both snapshots retained safely
            vm.deleteTaskWithUndo(store.tasks.first { it.id == idB })
            val eventB = vm.uiEvent.value as TaskUiEvent.TaskDeleted
            vm.consumeUiEvent()

            assertEquals(2, vm.pendingUndoCount())
            assertTrue(store.tasks.isEmpty())
            assertTrue(store.checklistItems.isEmpty())

            // Expire Task A's Snackbar (dismiss without Undo) -> Task A stays deleted, Task B still restorable
            vm.discardUndo(eventA.token)
            assertEquals(1, vm.pendingUndoCount())

            // Undo Task B -> restores Task B and its 2 subtasks with checked states & progress intact
            vm.undoDelete(eventB.token)
            assertEquals(0, vm.pendingUndoCount())
            assertEquals(listOf(idB), store.tasks.map { it.id })
            assertEquals("1/2", vm.subtaskProgressMap.value?.get(idB)?.formatBadge())

            // Calling undoDelete a second time with the same token MUST be a safe no-op (no duplicate restore!)
            vm.undoDelete(eventB.token)
            assertEquals(1, store.tasks.size)
            assertEquals(2, store.checklistItems.size)
        } finally {
            vm.subtaskProgressMap.removeObserver(progressObs)
            vm.activeTasks.removeObserver(activeObs)
        }
    }

    @Test
    fun viewModel_repositoryErrors_emitErrorEventAndNeverEmitFalseSuccess(): Unit = runBlocking {
        val store = ReactiveStore()
        val vm = createViewModel(store)
        val repo = createRepo(store)

        val id = repo.insertTaskWithChecklistItems(Task(title = "Error Case", description = ""), emptyList()).toInt()
        val task = store.tasks.first { it.id == id }

        // A. Complete error -> emits OperationError, task stays active
        store.failOnComplete = true
        vm.completeTask(task)
        assertTrue(vm.uiEvent.value is TaskUiEvent.OperationError)
        assertFalse(store.tasks.first { it.id == id }.isCompleted)
        vm.consumeUiEvent()
        store.failOnComplete = false

        // B. Delete error -> emits OperationError (NOT TaskDeleted!), zero pending undo, task preserved
        store.failOnDelete = true
        vm.deleteTaskWithUndo(task)
        assertTrue("Delete error must emit OperationError, not TaskDeleted", vm.uiEvent.value is TaskUiEvent.OperationError)
        assertEquals(0, vm.pendingUndoCount())
        assertEquals(1, store.tasks.size)
        vm.consumeUiEvent()
        store.failOnDelete = false

        // C. Restore error -> emits OperationError, task stays completed
        vm.completeTask(task)
        store.failOnRestore = true
        vm.restoreTask(store.tasks.first { it.id == id })
        assertTrue(vm.uiEvent.value is TaskUiEvent.OperationError)
        assertTrue(store.tasks.first { it.id == id }.isCompleted)
    }
}
