package com.aryanmaheshwari.taskmanager

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import com.aryanmaheshwari.taskmanager.data.local.ChecklistItem
import com.aryanmaheshwari.taskmanager.data.local.ChecklistItemDao
import com.aryanmaheshwari.taskmanager.data.local.Task
import com.aryanmaheshwari.taskmanager.data.local.TaskDao
import com.aryanmaheshwari.taskmanager.data.local.TaskPriority
import com.aryanmaheshwari.taskmanager.data.local.TaskSubtaskProgress
import com.aryanmaheshwari.taskmanager.data.repository.TaskRepository
import com.aryanmaheshwari.taskmanager.utils.DueDateBucket
import com.aryanmaheshwari.taskmanager.widget.TaskWidgetDataMapper
import com.aryanmaheshwari.taskmanager.widget.TaskWidgetRefreshCoordinator
import com.aryanmaheshwari.taskmanager.widget.TaskWidgetRenderPlanner
import com.aryanmaheshwari.taskmanager.widget.TaskWidgetScheduleHelper
import com.aryanmaheshwari.taskmanager.widget.WidgetBoundsDp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicInteger

class TaskWidgetSyncTest {

    private fun localMillis(
        year: Int,
        monthZeroBased: Int,
        day: Int,
        hour: Int = 0,
        minute: Int = 0,
        second: Int = 0,
        millisecond: Int = 0,
        timeZone: TimeZone
    ): Long = Calendar.getInstance(timeZone).apply {
        clear()
        set(year, monthZeroBased, day, hour, minute, second)
        set(Calendar.MILLISECOND, millisecond)
    }.timeInMillis

    // =========================================================================
    // 1. RAPID CONSECUTIVE MUTATION COALESCING (THREAD-SAFE DEBOUNCING)
    // =========================================================================

    @Test
    fun coordinator_coalescesRapidConcurrentMutationsIntoSingleRefresh(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val refreshCount = AtomicInteger(0)
            val finished = CompletableDeferred<Unit>()
            val coordinator = TaskWidgetRefreshCoordinator(
                scope = scope,
                debounceMillis = 60L,
                hasActiveWidgets = { true },
                performRefresh = {
                    refreshCount.incrementAndGet()
                    finished.complete(Unit)
                }
            )

            // Fire 12 concurrent mutation requests across worker threads within the debounce window
            val jobs = (1..12).map {
                launch(Dispatchers.Default) {
                    coordinator.requestDebouncedRefresh()
                }
            }
            jobs.joinAll()

            finished.await()
            delay(120L)

            assertEquals("12 rapid mutations must coalesce into 1 refresh", 1, refreshCount.get())
            assertFalse(coordinator.hasPendingRefresh())
        } finally {
            scope.cancel()
        }
    }

    // =========================================================================
    // 2. SERIALIZED EXECUTION + TRAILING REFRESH WITH LATEST STATE
    // =========================================================================

    @Test
    fun coordinator_serializesOverlappingRefreshesAndRendersLatestTrailingState(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val activeConcurrency = AtomicInteger(0)
            val maxObservedConcurrency = AtomicInteger(0)
            val stateVersion = AtomicInteger(1)
            val renderedVersions = mutableListOf<Int>()

            val firstEntered = CompletableDeferred<Unit>()
            val releaseFirst = CompletableDeferred<Unit>()
            val secondFinished = CompletableDeferred<Unit>()

            val coordinator = TaskWidgetRefreshCoordinator(
                scope = scope,
                debounceMillis = 40L,
                hasActiveWidgets = { true },
                performRefresh = {
                    val concurrent = activeConcurrency.incrementAndGet()
                    maxObservedConcurrency.accumulateAndGet(concurrent, ::maxOf)
                    try {
                        val observed = stateVersion.get()
                        synchronized(renderedVersions) {
                            renderedVersions.add(observed)
                        }
                        if (observed == 1) {
                            firstEntered.complete(Unit)
                            releaseFirst.await()
                        } else {
                            secondFinished.complete(Unit)
                        }
                    } finally {
                        activeConcurrency.decrementAndGet()
                    }
                }
            )

            // Kick off initial refresh at version 1
            coordinator.requestDebouncedRefresh()
            firstEntered.await()

            // While pass #1 is still running, mutate state 3 more times (2 -> 3 -> 4)
            stateVersion.set(2)
            coordinator.requestDebouncedRefresh()
            stateVersion.set(3)
            coordinator.requestDebouncedRefresh()
            stateVersion.set(4)
            coordinator.requestDebouncedRefresh()

            // Release pass #1 -> coordinator must automatically execute 1 trailing pass at version 4
            releaseFirst.complete(Unit)
            secondFinished.await()
            delay(100L)

            assertEquals("Refreshes must never overlap", 1, maxObservedConcurrency.get())
            assertEquals("Must render initial pass then one trailing pass with latest state", listOf(1, 4), renderedVersions)
            assertFalse(coordinator.hasPendingRefresh())
        } finally {
            scope.cancel()
        }
    }

    // =========================================================================
    // 3. REFRESH-NOW DEDUPLICATION, CANCELLATION & NO-WIDGET SHORT-CIRCUIT
    // =========================================================================

    @Test
    fun coordinator_refreshNowCancelsPendingDebounceWithoutDuplicateRefresh(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val refreshCount = AtomicInteger(0)
            val coordinator = TaskWidgetRefreshCoordinator(
                scope = scope,
                debounceMillis = 80L,
                hasActiveWidgets = { true },
                performRefresh = {
                    refreshCount.incrementAndGet()
                }
            )

            // Simulates TaskRepository.completeTask() queuing a debounced refresh, immediately
            // followed by TaskWidgetActionReceiver calling refreshNowAndAwait()
            coordinator.requestDebouncedRefresh()
            coordinator.refreshNowAndAwait()
            assertEquals(1, refreshCount.get())

            // Wait past the original debounce window -> must NOT fire a duplicate second refresh
            delay(150L)
            assertEquals("Pending debounce timer must be cancelled by refreshNowAndAwait", 1, refreshCount.get())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun coordinator_cancelPendingAbortsQueuedRefreshAndNoWidgetShortCircuits(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val refreshCount = AtomicInteger(0)
            var widgetsInstalled = true

            val coordinator = TaskWidgetRefreshCoordinator(
                scope = scope,
                debounceMillis = 80L,
                hasActiveWidgets = { widgetsInstalled },
                performRefresh = { refreshCount.incrementAndGet() }
            )

            // Schedule then cancel (simulates onDisabled removing last widget)
            coordinator.requestDebouncedRefresh()
            assertTrue(coordinator.hasPendingRefresh())
            coordinator.cancelPending()
            assertFalse(coordinator.hasPendingRefresh())
            delay(130L)
            assertEquals("Cancelled refresh must not execute", 0, refreshCount.get())

            // No widgets installed -> both debounced and immediate refresh must short-circuit
            widgetsInstalled = false
            coordinator.requestDebouncedRefresh()
            coordinator.refreshNowAndAwait()
            delay(130L)
            assertEquals("Zero refreshes allowed when no widgets are installed", 0, refreshCount.get())
        } finally {
            scope.cancel()
        }
    }

    // =========================================================================
    // 4. MIDNIGHT SCHEDULING, DST, TIMEZONE SHIFTS & MULTI-INSTANCE SYNC
    // =========================================================================

    @Test
    fun scheduleHelper_computesDstSafeNextMidnightAndDetectsDateOrTimezoneChanges() {
        val ny = TimeZone.getTimeZone("America/New_York")
        val kolkata = TimeZone.getTimeZone("Asia/Kolkata")

        // Spring-forward 23-hour day (2026-03-08) -> next midnight is 2026-03-09 00:00:00.000 EDT
        val springNow = localMillis(2026, Calendar.MARCH, 8, 15, 30, 0, 0, ny)
        val springNextMidnight = TaskWidgetScheduleHelper.computeNextMidnightMillis(springNow, ny)
        assertEquals(localMillis(2026, Calendar.MARCH, 9, 0, 0, 0, 0, ny), springNextMidnight)

        // Fall-back 25-hour day (2026-11-01) -> next midnight is 2026-11-02 00:00:00.000 EST
        val fallNow = localMillis(2026, Calendar.NOVEMBER, 1, 10, 0, 0, 0, ny)
        val fallNextMidnight = TaskWidgetScheduleHelper.computeNextMidnightMillis(fallNow, ny)
        assertEquals(localMillis(2026, Calendar.NOVEMBER, 2, 0, 0, 0, 0, ny), fallNextMidnight)

        // Same day & same timezone -> should NOT trigger redundant MainActivity.onResume() refresh
        val renderedAtMorning = TaskWidgetScheduleHelper.currentDateTimezoneStamp(
            localMillis(2026, Calendar.DECEMBER, 4, 8, 0, 0, 0, kolkata),
            kolkata
        )
        assertFalse(
            TaskWidgetScheduleHelper.shouldRefreshForDateOrTimezoneChange(
                lastRenderedStamp = renderedAtMorning,
                nowMillis = localMillis(2026, Calendar.DECEMBER, 4, 23, 59, 0, 0, kolkata),
                timeZone = kolkata
            )
        )

        // Crossing midnight -> MUST trigger refresh
        assertTrue(
            TaskWidgetScheduleHelper.shouldRefreshForDateOrTimezoneChange(
                lastRenderedStamp = renderedAtMorning,
                nowMillis = localMillis(2026, Calendar.DECEMBER, 5, 0, 1, 0, 0, kolkata),
                timeZone = kolkata
            )
        )

        // Switching timezone -> MUST trigger refresh
        assertTrue(
            TaskWidgetScheduleHelper.shouldRefreshForDateOrTimezoneChange(
                lastRenderedStamp = renderedAtMorning,
                nowMillis = localMillis(2026, Calendar.DECEMBER, 4, 12, 0, 0, 0, ny),
                timeZone = ny
            )
        )

        // Null last stamp (cold start) -> MUST trigger refresh
        assertTrue(
            TaskWidgetScheduleHelper.shouldRefreshForDateOrTimezoneChange(
                lastRenderedStamp = null,
                nowMillis = springNow,
                timeZone = ny
            )
        )
    }

    @Test
    fun midnightRolloverAndTimezoneChange_updateLabelsOrderAndAllWidgetInstances() {
        val kolkata = TimeZone.getTimeZone("Asia/Kolkata")
        val losAngeles = TimeZone.getTimeZone("America/Los_Angeles")

        val utc = TimeZone.getTimeZone("UTC")
        // Dec 4 12:00 UTC == Dec 4 17:30 IST == Dec 4 04:00 PST (same calendar day in both IST and PST!)
        // Dec 5 12:00 UTC == Dec 5 17:30 IST == Dec 5 04:00 PST
        val tasks = listOf(
            Task(
                id = 1,
                title = "Due Dec 4",
                description = "",
                priority = TaskPriority.MEDIUM,
                dueDateMillis = localMillis(2026, Calendar.DECEMBER, 4, 12, 0, 0, 0, utc)
            ),
            Task(
                id = 2,
                title = "Due Dec 5",
                description = "",
                priority = TaskPriority.HIGH,
                dueDateMillis = localMillis(2026, Calendar.DECEMBER, 5, 12, 0, 0, 0, utc)
            ),
            Task(
                id = 3,
                title = "Undated Goal",
                description = "",
                priority = TaskPriority.LOW
            )
        )

        // Before midnight (Dec 4, 23:55 IST): Task 1 is TODAY, Task 2 is Tomorrow (UPCOMING)
        val beforeMidnight = localMillis(2026, Calendar.DECEMBER, 4, 23, 55, 0, 0, kolkata)
        val snapBefore = TaskWidgetDataMapper.map(tasks, emptyList(), beforeMidnight, kolkata, Locale.US)
        assertEquals(0, snapBefore.overdueCount)
        assertEquals(1, snapBefore.todayCount)
        assertEquals("Today", snapBefore.rows[0].dueBadgeText)
        assertEquals("Tomorrow", snapBefore.rows[1].dueBadgeText)

        // After midnight (Dec 5, 00:05 IST): Task 1 flips to OVERDUE ("Yesterday"), Task 2 flips to TODAY
        val afterMidnight = localMillis(2026, Calendar.DECEMBER, 5, 0, 5, 0, 0, kolkata)
        val snapAfter = TaskWidgetDataMapper.map(tasks, emptyList(), afterMidnight, kolkata, Locale.US)
        assertEquals(1, snapAfter.overdueCount)
        assertEquals(1, snapAfter.todayCount)
        assertEquals(DueDateBucket.OVERDUE, snapAfter.rows[0].dueDateBucket)
        assertEquals("Yesterday", snapAfter.rows[0].dueBadgeText)
        assertEquals(DueDateBucket.TODAY, snapAfter.rows[1].dueDateBucket)
        assertEquals("Today", snapAfter.rows[1].dueBadgeText)

        // Multiple widget instances of different sizes receive the updated snapshot independently
        val smallPlan = TaskWidgetRenderPlanner.plan(snapAfter, WidgetBoundsDp(minWidthDp = 180, minHeightDp = 136))
        val largePlan = TaskWidgetRenderPlanner.plan(snapAfter, WidgetBoundsDp(minWidthDp = 300, minHeightDp = 280))
        assertTrue(smallPlan.isUrgentSummary)
        assertTrue(largePlan.isUrgentSummary)
        assertEquals(1, smallPlan.displayedRows.size)
        assertEquals(2, smallPlan.overflowCount)
        assertEquals(3, largePlan.displayedRows.size)
        assertEquals(0, largePlan.overflowCount)

        // Same instant (Dec 5 00:05 IST == Dec 4 10:35 PST) in Los Angeles is still Dec 4 -> 0 overdue!
        val snapLosAngeles = TaskWidgetDataMapper.map(tasks, emptyList(), afterMidnight, losAngeles, Locale.US)
        assertEquals(0, snapLosAngeles.overdueCount)
    }

    // =========================================================================
    // 5. FULL TASK & SUBTASK MUTATION SYNCHRONIZATION COVERAGE
    // =========================================================================

    private class MemoryStore {
        var nextTaskId = 1
        var nextSubId = 1
        val tasks = mutableListOf<Task>()
        val subtasks = mutableListOf<ChecklistItem>()
    }

    private class FakeTaskDao(private val s: MemoryStore) : TaskDao {
        override suspend fun insertTask(task: Task) { insertTaskReturningId(task) }
        override suspend fun insertTaskReturningId(task: Task): Long {
            val id = if (task.id == 0) s.nextTaskId++ else task.id
            s.tasks.add(task.copy(id = id))
            return id.toLong()
        }
        override suspend fun updateTask(task: Task) {
            val i = s.tasks.indexOfFirst { it.id == task.id }
            if (i != -1) s.tasks[i] = task.copy()
        }
        override suspend fun deleteTask(task: Task) {
            s.tasks.removeAll { it.id == task.id }
            s.subtasks.removeAll { it.taskId == task.id }
        }
        override fun getAllTasks(): LiveData<List<Task>> = MutableLiveData(s.tasks.toList())
        override suspend fun getActiveTasksSync(): List<Task> = s.tasks.filter { !it.isCompleted }
        override fun searchTasks(query: String): LiveData<List<Task>> = MutableLiveData(emptyList())
        override suspend fun countByTitle(title: String): Int = s.tasks.count { it.title == title }
        override suspend fun getTaskByIdSync(taskId: Int): Task? = s.tasks.firstOrNull { it.id == taskId }?.copy()
        override suspend fun updateTaskCompletion(taskId: Int, isCompleted: Boolean, completedAt: Long?, updatedAt: Long): Int {
            val i = s.tasks.indexOfFirst { it.id == taskId }
            if (i == -1) return 0
            s.tasks[i] = s.tasks[i].copy(isCompleted = isCompleted, completedAt = completedAt, updatedAt = updatedAt)
            return 1
        }
    }

    private class FakeChecklistDao(private val s: MemoryStore) : ChecklistItemDao {
        override suspend fun insertChecklistItem(item: ChecklistItem): Long {
            val id = if (item.id == 0) s.nextSubId++ else item.id
            s.subtasks.add(item.copy(id = id))
            return id.toLong()
        }
        override suspend fun insertChecklistItems(items: List<ChecklistItem>) { items.forEach { insertChecklistItem(it) } }
        override suspend fun updateChecklistItem(item: ChecklistItem) {
            val i = s.subtasks.indexOfFirst { it.id == item.id }
            if (i != -1) s.subtasks[i] = item.copy()
        }
        override suspend fun updateChecklistItems(items: List<ChecklistItem>) { items.forEach { updateChecklistItem(it) } }
        override suspend fun deleteChecklistItem(item: ChecklistItem) { s.subtasks.removeAll { it.id == item.id } }
        override fun getChecklistItemsForTask(taskId: Int): LiveData<List<ChecklistItem>> = MutableLiveData(emptyList())
        override suspend fun getChecklistItemsForTaskSync(taskId: Int): List<ChecklistItem> =
            s.subtasks.filter { it.taskId == taskId }.sortedBy { it.position }
        override suspend fun getCountForTask(taskId: Int): Int = s.subtasks.count { it.taskId == taskId }
        override suspend fun getNextPositionForTask(taskId: Int): Int =
            (s.subtasks.filter { it.taskId == taskId }.maxOfOrNull { it.position } ?: -1) + 1
        override suspend fun toggleChecklistItem(itemId: Int, isChecked: Boolean) {
            val i = s.subtasks.indexOfFirst { it.id == itemId }
            if (i != -1) s.subtasks[i] = s.subtasks[i].copy(isChecked = isChecked)
        }
        override fun getSubtaskProgressForAllTasks(): LiveData<List<TaskSubtaskProgress>> = MutableLiveData(emptyList())
        override suspend fun getSubtaskProgressForAllTasksSync(): List<TaskSubtaskProgress> = emptyList()
        override suspend fun deleteChecklistItemsForTask(taskId: Int) { s.subtasks.removeAll { it.taskId == taskId } }
    }

    @Test
    fun allRepositoryMutations_triggerWidgetRefreshCallback(): Unit = runBlocking {
        val store = MemoryStore()
        val refreshHits = AtomicInteger(0)
        val repo = TaskRepository(
            taskDao = FakeTaskDao(store),
            checklistItemDao = FakeChecklistDao(store),
            onDataChanged = { refreshHits.incrementAndGet() }
        )

        // 1. Create task with subtasks
        val taskId = repo.insertTaskWithChecklistItems(
            Task(title = "Sync Audit", description = "Category: Work", priority = TaskPriority.MEDIUM),
            listOf(ChecklistItem(taskId = 0, text = "Sub A", isChecked = false))
        ).toInt()
        assertEquals(1, refreshHits.get())

        // 2. Edit task (priority + due date + category)
        val edited = store.tasks.first { it.id == taskId }.copy(
            priority = TaskPriority.URGENT,
            dueDateMillis = 1_796_000_000_000L,
            description = "Category: Personal"
        )
        repo.update(edited)
        assertEquals(2, refreshHits.get())

        // 3. Subtask add, toggle, delete
        val subId = repo.addChecklistItem(taskId, "Sub B")!!.toInt()
        assertEquals(3, refreshHits.get())
        repo.toggleChecklistItem(subId, true)
        assertEquals(4, refreshHits.get())
        repo.deleteChecklistItemAndReindex(store.subtasks.first { it.id == subId })
        assertEquals(5, refreshHits.get())

        // 4. Complete & restore task
        repo.completeTask(taskId, completedAt = 10_000L)
        assertEquals(6, refreshHits.get())
        repo.restoreTask(taskId, updatedAt = 20_000L)
        assertEquals(7, refreshHits.get())

        // 5. Delete with snapshot & Undo restore
        val snapshot = repo.deleteTaskWithSnapshot(store.tasks.first { it.id == taskId })
        assertEquals(8, refreshHits.get())
        repo.restoreDeletedTask(snapshot)
        assertEquals(9, refreshHits.get())
    }
}
