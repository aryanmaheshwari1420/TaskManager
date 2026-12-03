package com.aryanmaheshwari.taskmanager

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import com.aryanmaheshwari.taskmanager.data.local.ChecklistItem
import com.aryanmaheshwari.taskmanager.data.local.ChecklistItemDao
import com.aryanmaheshwari.taskmanager.data.local.Task
import com.aryanmaheshwari.taskmanager.data.local.TaskDao
import com.aryanmaheshwari.taskmanager.data.local.TaskSubtaskProgress
import com.aryanmaheshwari.taskmanager.data.repository.TaskRepository
import com.aryanmaheshwari.taskmanager.utils.SubtaskIntentHelper
import com.aryanmaheshwari.taskmanager.utils.SubtaskLegacyHelper
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class InteractiveSubtasksTest {

    // -------------------------------------------------------------------------
    // Transactional In-Memory Fakes for Repository & Rollback Verification
    // -------------------------------------------------------------------------

    private class InMemoryStore {
        var nextTaskId = 1
        var nextChecklistId = 1
        val tasks = mutableListOf<Task>()
        val checklistItems = mutableListOf<ChecklistItem>()
        var failOnChecklistBatchInsert = false

        suspend fun <T> runInTransaction(block: suspend () -> T): T {
            val savedNextTaskId = nextTaskId
            val savedNextChecklistId = nextChecklistId
            val tasksSnapshot = tasks.map { it.copy() }
            val checklistSnapshot = checklistItems.map { it.copy() }
            return try {
                block()
            } catch (e: Throwable) {
                nextTaskId = savedNextTaskId
                nextChecklistId = savedNextChecklistId
                tasks.clear()
                tasks.addAll(tasksSnapshot)
                checklistItems.clear()
                checklistItems.addAll(checklistSnapshot)
                throw e
            }
        }
    }

    private class FakeTaskDao(private val store: InMemoryStore) : TaskDao {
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
            if (idx != -1) store.tasks[idx] = task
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

    private class FakeChecklistItemDao(private val store: InMemoryStore) : ChecklistItemDao {
        override suspend fun insertChecklistItem(item: ChecklistItem): Long {
            val id = if (item.id == 0) store.nextChecklistId++ else item.id
            store.checklistItems.add(item.copy(id = id))
            return id.toLong()
        }

        override suspend fun insertChecklistItems(items: List<ChecklistItem>) {
            if (store.failOnChecklistBatchInsert) {
                throw IllegalStateException("Simulated checklist insert failure")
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
            if (idx != -1) {
                store.checklistItems[idx] = store.checklistItems[idx].copy(isChecked = isChecked)
            }
        }

        override fun getSubtaskProgressForAllTasks(): LiveData<List<TaskSubtaskProgress>> {
            val grouped = store.checklistItems.groupBy { it.taskId }.map { (taskId, items) ->
                TaskSubtaskProgress(
                    taskId = taskId,
                    totalCount = items.size,
                    completedCount = items.count { it.isChecked }
                )
            }
            return MutableLiveData(grouped)
        }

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

    private fun createRepo(store: InMemoryStore): TaskRepository = TaskRepository(
        taskDao = FakeTaskDao(store),
        checklistItemDao = FakeChecklistItemDao(store),
        runInTransaction = { block -> store.runInTransaction { block() } }
    )

    // -------------------------------------------------------------------------
    // 1. Atomic Manual Task + Subtasks Creation
    // -------------------------------------------------------------------------

    @Test
    fun manualTaskCreationWithSubtasks_insertsAtomicallyWithSequentialPositionsAndCheckedState(): Unit = runBlocking {
        val store = InMemoryStore()
        val repo = createRepo(store)

        val draftSubtasks = listOf(
            ChecklistItem(id = -1, taskId = 0, text = "  Step One  ", isChecked = true, position = 0),
            ChecklistItem(id = -2, taskId = 0, text = "   ", isChecked = true, position = 1),
            ChecklistItem(id = -3, taskId = 0, text = "Step Two", isChecked = false, position = 2),
            ChecklistItem(id = -4, taskId = 0, text = "Step Three", isChecked = true, position = 3)
        )

        val newTaskId = repo.insertTaskWithChecklistItems(
            Task(title = "Release v1.1", description = "Priority: HIGH"),
            draftSubtasks
        )

        assertEquals(1L, newTaskId)
        assertEquals(1, store.tasks.size)
        assertEquals(3, store.checklistItems.size)
        assertEquals(listOf("Step One", "Step Two", "Step Three"), store.checklistItems.map { it.text })
        assertEquals(listOf(true, false, true), store.checklistItems.map { it.isChecked })
        assertEquals(listOf(0, 1, 2), store.checklistItems.map { it.position })
        assertTrue(store.checklistItems.all { it.taskId == newTaskId.toInt() })
    }

    // -------------------------------------------------------------------------
    // 2. Transaction Rollback Leaves Zero Partial Task
    // -------------------------------------------------------------------------

    @Test
    fun taskAndChecklistInsertionFailure_rollsBackTransaction_leavingNoPartialTask(): Unit = runBlocking {
        val store = InMemoryStore().apply { failOnChecklistBatchInsert = true }
        val repo = createRepo(store)

        try {
            repo.insertTaskWithChecklistItems(
                Task(title = "Must Roll Back", description = ""),
                listOf(ChecklistItem(taskId = 0, text = "Subtask A"))
            )
            fail("Expected checklist insert failure to propagate")
        } catch (expected: IllegalStateException) {
            assertTrue(expected.message?.contains("Simulated") == true)
        }

        assertTrue("Task must be rolled back when checklist insert fails", store.tasks.isEmpty())
        assertTrue("Checklist table must remain empty on rollback", store.checklistItems.isEmpty())
    }

    // -------------------------------------------------------------------------
    // 3. Editing Existing Tasks: Add, Toggle, Delete + Reindex, Reorder
    // -------------------------------------------------------------------------

    @Test
    fun existingTask_addToggleDeleteAndReorder_maintainsSequentialOrdering(): Unit = runBlocking {
        val store = InMemoryStore()
        val repo = createRepo(store)
        val taskId = repo.insertTaskWithChecklistItems(
            Task(title = "Existing Task", description = ""),
            listOf(
                ChecklistItem(taskId = 0, text = "First", isChecked = false),
                ChecklistItem(taskId = 0, text = "Second", isChecked = false)
            )
        ).toInt()

        // Add third subtask -> position should be 2
        val addedId = repo.addChecklistItem(taskId, "  Third  ")
        assertTrue(addedId != null && addedId > 0)
        assertEquals(null, repo.addChecklistItem(taskId, "   "))

        var current = FakeChecklistItemDao(store).getChecklistItemsForTaskSync(taskId)
        assertEquals(listOf("First", "Second", "Third"), current.map { it.text })
        assertEquals(listOf(0, 1, 2), current.map { it.position })

        // Toggle Second -> true
        repo.toggleChecklistItem(current[1].id, true)
        current = FakeChecklistItemDao(store).getChecklistItemsForTaskSync(taskId)
        assertEquals(listOf(false, true, false), current.map { it.isChecked })

        // Delete First -> remaining reindexed to 0, 1
        repo.deleteChecklistItemAndReindex(current[0])
        current = FakeChecklistItemDao(store).getChecklistItemsForTaskSync(taskId)
        assertEquals(listOf("Second", "Third"), current.map { it.text })
        assertEquals(listOf(0, 1), current.map { it.position })
        assertEquals(listOf(true, false), current.map { it.isChecked })

        // Reorder: Third before Second
        repo.reorderChecklistItems(taskId, listOf(current[1], current[0]))
        current = FakeChecklistItemDao(store).getChecklistItemsForTaskSync(taskId)
        assertEquals(listOf("Third", "Second"), current.map { it.text })
        assertEquals(listOf(0, 1), current.map { it.position })
    }

    // -------------------------------------------------------------------------
    // 4. AI-Generated Checklist Preservation (isChecked + sequential position)
    // -------------------------------------------------------------------------

    @Test
    fun aiGeneratedChecklist_preservesPreviewCheckedStatesAndSequentialOrder(): Unit = runBlocking {
        val store = InMemoryStore()
        val repo = createRepo(store)

        val aiItems = listOf(
            ChecklistItem(taskId = 0, text = "Book flight tickets", isChecked = true),
            ChecklistItem(taskId = 0, text = "Reserve hotel", isChecked = false),
            ChecklistItem(taskId = 0, text = "Pack essentials", isChecked = true)
        )

        val taskId = repo.insertTaskWithChecklistItems(
            Task(title = "Plan Goa Trip", description = "3-day itinerary\n\nPriority: MEDIUM"),
            aiItems
        ).toInt()

        val saved = FakeChecklistItemDao(store).getChecklistItemsForTaskSync(taskId)
        assertEquals(3, saved.size)
        assertEquals(listOf("Book flight tickets", "Reserve hotel", "Pack essentials"), saved.map { it.text })
        assertEquals(listOf(true, false, true), saved.map { it.isChecked })
        assertEquals(listOf(0, 1, 2), saved.map { it.position })
    }

    // -------------------------------------------------------------------------
    // 5. AI Refine Intent Extras (Checked/Unchecked + Missing/Mismatched Arrays)
    // -------------------------------------------------------------------------

    @Test
    fun aiRefineIntentExtras_preservesCheckedStateAndHandlesMismatchedArraysSafely() {
        // A. Matching arrays
        val matched = SubtaskIntentHelper.fromRefineExtras(
            texts = listOf("Step 1", "Step 2", "Step 3"),
            checkedStates = booleanArrayOf(true, false, true)
        )
        assertEquals(listOf("Step 1", "Step 2", "Step 3"), matched.map { it.text })
        assertEquals(listOf(true, false, true), matched.map { it.isChecked })
        assertEquals(listOf(0, 1, 2), matched.map { it.position })
        assertTrue(matched.all { it.id < 0 && it.taskId == 0 })

        // B. Null checkedStates defaults all to false
        val nullChecked = SubtaskIntentHelper.fromRefineExtras(
            texts = listOf("Alpha", "Beta"),
            checkedStates = null
        )
        assertEquals(listOf(false, false), nullChecked.map { it.isChecked })

        // C. Shorter checkedStates defaults remaining items to false
        val shorterChecked = SubtaskIntentHelper.fromRefineExtras(
            texts = listOf("A", "B", "C"),
            checkedStates = booleanArrayOf(true)
        )
        assertEquals(listOf(true, false, false), shorterChecked.map { it.isChecked })

        // D. Blank entry skipped WITHOUT misaligning subsequent checked states
        val withBlanks = SubtaskIntentHelper.fromRefineExtras(
            texts = listOf("Keep 1", "   ", "Keep 2"),
            checkedStates = booleanArrayOf(false, true, true, true)
        )
        assertEquals(listOf("Keep 1", "Keep 2"), withBlanks.map { it.text })
        assertEquals(listOf(false, true), withBlanks.map { it.isChecked })
        assertEquals(listOf(0, 1), withBlanks.map { it.position })

        // E. Null or empty texts
        assertTrue(SubtaskIntentHelper.fromRefineExtras(null, booleanArrayOf(true)).isEmpty())
    }

    // -------------------------------------------------------------------------
    // 6. Legacy Description Fallback & Zero Duplication
    // -------------------------------------------------------------------------

    @Test
    fun legacyDescriptionFallback_extractsValidTrailingChecklistAndPreservesUserProse() {
        // Valid legacy AI checklist block
        val legacyDesc = """
            Prepare for Android interview.

            Checklist:
            • Review Coroutines
            • Study Room migrations
        """.trimIndent()

        val extracted = SubtaskLegacyHelper.extractLegacyChecklist(legacyDesc)
        assertTrue(extracted.hasLegacyChecklist)
        assertEquals("Prepare for Android interview.", extracted.cleanDescription)
        assertEquals(listOf("Review Coroutines", "Study Room migrations"), extracted.checklistItems)

        // Normal user prose with bullets (no Checklist: header) -> NEVER stripped
        val proseBullets = "Shopping notes:\n• Milk\n• Bread"
        val untouched1 = SubtaskLegacyHelper.extractLegacyChecklist(proseBullets)
        assertFalse(untouched1.hasLegacyChecklist)
        assertEquals(proseBullets, untouched1.cleanDescription)

        // User text after Checklist bullets -> conservative abort preserves verbatim
        val trailingProse = "Checklist:\n• Step 1\nCall Rohan after meeting"
        val untouched2 = SubtaskLegacyHelper.extractLegacyChecklist(trailingProse)
        assertFalse(untouched2.hasLegacyChecklist)
        assertEquals(trailingProse, untouched2.cleanDescription)
    }

    @Test
    fun legacyFallbackImport_prefersExistingRoomRowsAndPreventsDuplicates(): Unit = runBlocking {
        val store = InMemoryStore()
        val repo = createRepo(store)

        // Task A already has Room checklist rows -> import MUST return false and add nothing
        val taskWithRows = repo.insertTaskWithChecklistItems(
            Task(title = "Already Migrated", description = ""),
            listOf(ChecklistItem(taskId = 0, text = "Existing Step", isChecked = true))
        ).toInt()

        val importedA = repo.importLegacyChecklistIfEmpty(taskWithRows, listOf("Existing Step", "Extra"))
        assertFalse("Must not import when Room rows already exist", importedA)
        assertEquals(1, FakeChecklistItemDao(store).getCountForTask(taskWithRows))

        // Task B has 0 Room rows -> import succeeds once, second call is a no-op
        val taskWithoutRows = repo.insertTaskWithChecklistItems(
            Task(title = "Legacy Refined Task", description = ""),
            emptyList()
        ).toInt()

        val importedFirst = repo.importLegacyChecklistIfEmpty(taskWithoutRows, listOf("Step 1", "Step 2"))
        val importedSecond = repo.importLegacyChecklistIfEmpty(taskWithoutRows, listOf("Step 1", "Step 2"))
        assertTrue(importedFirst)
        assertFalse("Second import attempt must not duplicate rows", importedSecond)

        val rowsB = FakeChecklistItemDao(store).getChecklistItemsForTaskSync(taskWithoutRows)
        assertEquals(listOf("Step 1", "Step 2"), rowsB.map { it.text })
        assertEquals(listOf(0, 1), rowsB.map { it.position })
    }

    // -------------------------------------------------------------------------
    // 7. Subtask Progress Model Verification
    // -------------------------------------------------------------------------

    @Test
    fun subtaskProgressModel_calculatesBadgeAndCompletionState() {
        val empty = TaskSubtaskProgress(taskId = 1, totalCount = 0, completedCount = 0)
        assertFalse(empty.isAllCompleted)

        val partial = TaskSubtaskProgress(taskId = 1, totalCount = 5, completedCount = 2)
        assertFalse(partial.isAllCompleted)
        assertEquals("2/5", partial.formatBadge())

        val complete = TaskSubtaskProgress(taskId = 1, totalCount = 5, completedCount = 5)
        assertTrue(complete.isAllCompleted)
        assertEquals("5/5", complete.formatBadge())
    }
}
