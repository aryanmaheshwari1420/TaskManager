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
import com.aryanmaheshwari.taskmanager.utils.DueDateBucket
import com.aryanmaheshwari.taskmanager.utils.TaskDateClassifier
import com.aryanmaheshwari.taskmanager.utils.TaskFilterEngine
import com.aryanmaheshwari.taskmanager.utils.TaskViewFilter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

class TaskViewsAndFiltersTest {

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
    // Helpers
    // -------------------------------------------------------------------------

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

    private class InMemoryStore {
        var nextTaskId = 1
        var nextChecklistId = 1
        val tasks = mutableListOf<Task>()
        val checklistItems = mutableListOf<ChecklistItem>()

        val tasksLiveData = MutableLiveData<List<Task>>(emptyList())
        val progressLiveData = MutableLiveData<List<TaskSubtaskProgress>>(emptyList())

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

    private class FakeTaskDao(private val store: InMemoryStore) : TaskDao {
        override suspend fun insertTask(task: Task) {
            insertTaskReturningId(task)
            store.notifyLiveData()
        }

        override suspend fun insertTaskReturningId(task: Task): Long {
            val id = if (task.id == 0) store.nextTaskId++ else {
                if (task.id >= store.nextTaskId) store.nextTaskId = task.id + 1
                task.id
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
            store.tasks.removeAll { it.id == task.id }
            store.checklistItems.removeAll { it.taskId == task.id }
        }

        override fun getAllTasks(): LiveData<List<Task>> = store.tasksLiveData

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

    private class FakeChecklistDao(private val store: InMemoryStore) : ChecklistItemDao {
        override suspend fun insertChecklistItem(item: ChecklistItem): Long {
            val id = if (item.id == 0) store.nextChecklistId++ else {
                if (item.id >= store.nextChecklistId) store.nextChecklistId = item.id + 1
                item.id
            }
            store.checklistItems.add(item.copy(id = id))
            return id.toLong()
        }

        override suspend fun insertChecklistItems(items: List<ChecklistItem>) {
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

    private fun createRepo(store: InMemoryStore): TaskRepository = TaskRepository(
        taskDao = FakeTaskDao(store),
        checklistItemDao = FakeChecklistDao(store),
        runInTransaction = { block -> store.runInTransaction { block() } }
    )

    private fun createViewModel(
        store: InMemoryStore,
        clock: () -> Long,
        timeZone: TimeZone,
        locale: Locale = Locale.US
    ): TaskViewModel = TaskViewModel(
        application = Application(),
        repository = createRepo(store),
        sharedPref = null,
        ioDispatcher = Dispatchers.Unconfined,
        mainDispatcher = Dispatchers.Unconfined,
        clock = clock,
        timeZoneProvider = { timeZone },
        localeProvider = { locale }
    )

    private fun <T> LiveData<T>.keepObserved(): Observer<T> {
        val observer = Observer<T> {}
        observeForever(observer)
        return observer
    }

    // =========================================================================
    // 1. DATE CLASSIFICATION, MIDNIGHT, TIMEZONE & DST TESTS
    // =========================================================================

    @Test
    fun dateClassifier_classifiesNullOverdueTodayTomorrowFarFutureAndMidnightBoundaries() {
        val tz = TimeZone.getTimeZone("Asia/Kolkata") // UTC+05:30
        val now = localMillis(2026, Calendar.NOVEMBER, 28, 14, 30, 0, 0, tz)

        val yesterdayLastMs = localMillis(2026, Calendar.NOVEMBER, 27, 23, 59, 59, 999, tz)
        val todayStart = localMillis(2026, Calendar.NOVEMBER, 28, 0, 0, 0, 0, tz)
        val todayLastMs = localMillis(2026, Calendar.NOVEMBER, 28, 23, 59, 59, 999, tz)
        val tomorrowStart = localMillis(2026, Calendar.NOVEMBER, 29, 0, 0, 0, 0, tz)
        val farFuture = localMillis(2026, Calendar.DECEMBER, 20, 9, 0, 0, 0, tz)

        assertEquals(DueDateBucket.NONE, TaskDateClassifier.classify(null, now, tz))
        assertEquals(DueDateBucket.OVERDUE, TaskDateClassifier.classify(yesterdayLastMs, now, tz))
        assertEquals(DueDateBucket.TODAY, TaskDateClassifier.classify(todayStart, now, tz))
        assertEquals(DueDateBucket.TODAY, TaskDateClassifier.classify(todayLastMs, now, tz))
        assertEquals(DueDateBucket.UPCOMING, TaskDateClassifier.classify(tomorrowStart, now, tz))
        assertEquals(DueDateBucket.UPCOMING, TaskDateClassifier.classify(farFuture, now, tz))

        assertEquals(-1, TaskDateClassifier.localCalendarDaysBetween(now, yesterdayLastMs, tz))
        assertEquals(0, TaskDateClassifier.localCalendarDaysBetween(now, todayLastMs, tz))
        assertEquals(1, TaskDateClassifier.localCalendarDaysBetween(now, tomorrowStart, tz))
        assertEquals(22, TaskDateClassifier.localCalendarDaysBetween(now, farFuture, tz))
    }

    @Test
    fun dateClassifier_respectsLocalTimezoneWhenUtcDateDiffers() {
        val kolkata = TimeZone.getTimeZone("Asia/Kolkata") // UTC+05:30
        val losAngeles = TimeZone.getTimeZone("America/Los_Angeles") // UTC-08:00

        // 2026-11-29 01:00 IST == 2026-11-28 19:30 UTC == 2026-11-28 11:30 PST
        val instant = localMillis(2026, Calendar.NOVEMBER, 29, 1, 0, 0, 0, kolkata)
        val nov28NoonUtc = localMillis(2026, Calendar.NOVEMBER, 28, 12, 0, 0, 0, TimeZone.getTimeZone("UTC"))

        // In Kolkata it's already Nov 29 -> Nov 28 is OVERDUE
        assertEquals(DueDateBucket.OVERDUE, TaskDateClassifier.classify(nov28NoonUtc, instant, kolkata))
        // In Los Angeles it's still Nov 28 -> Nov 28 is TODAY
        assertEquals(DueDateBucket.TODAY, TaskDateClassifier.classify(nov28NoonUtc, instant, losAngeles))
    }

    @Test
    fun dateClassifier_handlesDstSpringForwardAndFallBackAccurately() {
        val ny = TimeZone.getTimeZone("America/New_York")

        // Spring forward: 2026-03-08 is a 23-hour day (clocks jump 02:00 -> 03:00 EDT)
        val springNow = localMillis(2026, Calendar.MARCH, 8, 10, 0, 0, 0, ny)
        val springTodayEnd = localMillis(2026, Calendar.MARCH, 8, 23, 59, 59, 999, ny)
        val springTomorrowStart = localMillis(2026, Calendar.MARCH, 9, 0, 0, 0, 0, ny)

        assertEquals(DueDateBucket.TODAY, TaskDateClassifier.classify(springTodayEnd, springNow, ny))
        assertEquals(DueDateBucket.UPCOMING, TaskDateClassifier.classify(springTomorrowStart, springNow, ny))
        assertEquals(1, TaskDateClassifier.localCalendarDaysBetween(springNow, springTomorrowStart, ny))
        assertEquals("Tomorrow", TaskDateClassifier.formatUpcomingDateHeader(springTomorrowStart, springNow, ny, Locale.US))

        // Verify localEpochDay & upcomingDayStableId are distinct across the 23h DST boundary
        val day1Id = TaskListItem.upcomingDayStableId(TaskDateClassifier.localEpochDay(springTodayEnd, ny))
        val day2Id = TaskListItem.upcomingDayStableId(TaskDateClassifier.localEpochDay(springTomorrowStart, ny))
        assertNotEquals(day1Id, day2Id)

        // Fall back: 2026-11-01 is a 25-hour day (01:00 repeats)
        val fallNow = localMillis(2026, Calendar.NOVEMBER, 1, 10, 0, 0, 0, ny)
        val fallTodayEnd = localMillis(2026, Calendar.NOVEMBER, 1, 23, 59, 59, 999, ny)
        val fallTomorrowStart = localMillis(2026, Calendar.NOVEMBER, 2, 0, 0, 0, 0, ny)

        assertEquals(DueDateBucket.TODAY, TaskDateClassifier.classify(fallTodayEnd, fallNow, ny))
        assertEquals(DueDateBucket.UPCOMING, TaskDateClassifier.classify(fallTomorrowStart, fallNow, ny))
        assertEquals(1, TaskDateClassifier.localCalendarDaysBetween(fallNow, fallTomorrowStart, ny))
        assertEquals("Tomorrow", TaskDateClassifier.formatUpcomingDateHeader(fallTomorrowStart, fallNow, ny, Locale.US))
    }

    @Test
    fun dateClassifier_parsesAbsoluteAndRelativeCreationDates() {
        val tz = TimeZone.getTimeZone("Asia/Kolkata")
        // Saturday, Nov 28, 2026
        val now = localMillis(2026, Calendar.NOVEMBER, 28, 15, 0, 0, 0, tz)

        val todayParsed = TaskDateClassifier.parseDueDateAtCreation("today", now, tz, Locale.US)
        val tomorrowParsed = TaskDateClassifier.parseDueDateAtCreation("tomorrow", now, tz, Locale.US)
        val kalParsed = TaskDateClassifier.parseDueDateAtCreation("kal", now, tz, Locale.US)
        val in10Days = TaskDateClassifier.parseDueDateAtCreation("in 10 days", now, tz, Locale.US)
        val nextMonday = TaskDateClassifier.parseDueDateAtCreation("next monday", now, tz, Locale.US)
        val absoluteParsed = TaskDateClassifier.parseDueDateAtCreation("Dec 05, 2026", now, tz, Locale.US)

        assertEquals(DueDateBucket.TODAY, TaskDateClassifier.classify(todayParsed, now, tz))
        assertEquals(1, TaskDateClassifier.localCalendarDaysBetween(now, tomorrowParsed!!, tz))
        assertEquals(1, TaskDateClassifier.localCalendarDaysBetween(now, kalParsed!!, tz))
        assertEquals(10, TaskDateClassifier.localCalendarDaysBetween(now, in10Days!!, tz))
        assertEquals(2, TaskDateClassifier.localCalendarDaysBetween(now, nextMonday!!, tz)) // Sat -> Mon = +2 days
        assertEquals(7, TaskDateClassifier.localCalendarDaysBetween(now, absoluteParsed!!, tz))
        assertNull(TaskDateClassifier.parseDueDateAtCreation("null", now, tz, Locale.US))
    }

    // =========================================================================
    // 2. TODAY / UPCOMING / OVERDUE / ALL VIEWS + GROUPING + SORTING
    // =========================================================================

    @Test
    fun views_todayUpcomingOverdueAll_classifyGroupAndSortAccurately(): Unit = runBlocking {
        val tz = TimeZone.getTimeZone("Asia/Kolkata")
        val now = localMillis(2026, Calendar.NOVEMBER, 28, 10, 0, 0, 0, tz)

        val store = InMemoryStore()
        val repo = createRepo(store)
        val vm = createViewModel(store, { now }, tz, Locale.US)

        val itemsObs = vm.taskListItems.keepObserved()
        val countsObs = vm.viewCounts.keepObserved()
        val activeObs = vm.activeTasks.keepObserved()

        try {
            val overdueOldest = repo.insertTaskWithChecklistItems(
                Task(
                    title = "Oldest Overdue",
                    description = "Category: Work",
                    priority = TaskPriority.LOW,
                    dueDateMillis = localMillis(2026, Calendar.NOVEMBER, 20, 0, 0, 0, 0, tz)
                ),
                emptyList()
            ).toInt()
            val overdueRecent = repo.insertTaskWithChecklistItems(
                Task(
                    title = "Yesterday Overdue",
                    description = "Category: Work",
                    priority = TaskPriority.URGENT,
                    dueDateMillis = localMillis(2026, Calendar.NOVEMBER, 27, 0, 0, 0, 0, tz)
                ),
                emptyList()
            ).toInt()
            val todayLow = repo.insertTaskWithChecklistItems(
                Task(
                    title = "Today Low",
                    description = "Category: Personal",
                    priority = TaskPriority.LOW,
                    dueDateMillis = localMillis(2026, Calendar.NOVEMBER, 28, 9, 0, 0, 0, tz)
                ),
                emptyList()
            ).toInt()
            val todayUrgent = repo.insertTaskWithChecklistItems(
                Task(
                    title = "Today Urgent",
                    description = "Category: Work",
                    priority = TaskPriority.URGENT,
                    dueDateMillis = localMillis(2026, Calendar.NOVEMBER, 28, 18, 0, 0, 0, tz)
                ),
                emptyList()
            ).toInt()
            val tomorrowLow = repo.insertTaskWithChecklistItems(
                Task(
                    title = "Tomorrow Low",
                    description = "Category: Health",
                    priority = TaskPriority.LOW,
                    dueDateMillis = localMillis(2026, Calendar.NOVEMBER, 29, 0, 0, 0, 0, tz)
                ),
                emptyList()
            ).toInt()
            val tomorrowHigh = repo.insertTaskWithChecklistItems(
                Task(
                    title = "Tomorrow High",
                    description = "Category: Work",
                    priority = TaskPriority.HIGH,
                    dueDateMillis = localMillis(2026, Calendar.NOVEMBER, 29, 0, 0, 0, 0, tz)
                ),
                emptyList()
            ).toInt()
            val farFuture = repo.insertTaskWithChecklistItems(
                Task(
                    title = "Next Month Task",
                    description = "Category: Learning",
                    priority = TaskPriority.MEDIUM,
                    dueDateMillis = localMillis(2026, Calendar.DECEMBER, 15, 0, 0, 0, 0, tz)
                ),
                emptyList()
            ).toInt()
            val undated = repo.insertTaskWithChecklistItems(
                Task(
                    title = "Undated Backlog",
                    description = "Category: Personal",
                    priority = TaskPriority.HIGH,
                    dueDateMillis = null
                ),
                emptyList()
            ).toInt()
            val completedToday = repo.insertTaskWithChecklistItems(
                Task(
                    title = "Already Done Today",
                    description = "Category: Work",
                    priority = TaskPriority.URGENT,
                    dueDateMillis = localMillis(2026, Calendar.NOVEMBER, 28, 0, 0, 0, 0, tz),
                    isCompleted = true,
                    completedAt = now - 60_000L
                ),
                emptyList()
            ).toInt()

            // Verify live active counts exclude completed tasks
            val counts = vm.viewCounts.value!!
            assertEquals(8, counts.allActive)
            assertEquals(2, counts.today)
            assertEquals(3, counts.upcoming)
            assertEquals(2, counts.overdue)

            // ALL view: all 8 active tasks (id DESC) + Completed section with 1 task
            vm.setViewFilter(TaskViewFilter.ALL)
            assertEquals(8, vm.activeTasks.value!!.size)
            assertTrue(vm.activeTasks.value!!.any { it.id == undated })
            assertFalse(vm.activeTasks.value!!.any { it.id == completedToday })
            assertTrue(vm.taskListItems.value!!.any { it is TaskListItem.SectionHeader && it.isCompletedSection && it.count == 1 })

            // TODAY view: only incomplete tasks due today, priority DESC (Urgent before Low)
            vm.setViewFilter(TaskViewFilter.TODAY)
            assertEquals(listOf(todayUrgent, todayLow), vm.activeTasks.value!!.map { it.id })
            val todayHeaders = vm.taskListItems.value!!.filterIsInstance<TaskListItem.SectionHeader>()
            assertEquals(1, todayHeaders.size)
            assertEquals("Due Today", todayHeaders.first().title)

            // UPCOMING view: grouped by local calendar day, Tomorrow first (High before Low), plus Dec 15 (>7 days out!)
            vm.setViewFilter(TaskViewFilter.UPCOMING)
            assertEquals(listOf(tomorrowHigh, tomorrowLow, farFuture), vm.activeTasks.value!!.map { it.id })
            val upcomingHeaders = vm.taskListItems.value!!.filterIsInstance<TaskListItem.SectionHeader>()
            assertEquals(2, upcomingHeaders.size)
            assertEquals("Tomorrow", upcomingHeaders[0].title)
            assertEquals(2, upcomingHeaders[0].count)
            assertEquals("Tuesday, 15 December", upcomingHeaders[1].title)
            assertEquals(1, upcomingHeaders[1].count)

            // OVERDUE view: oldest overdue first, urgent accent header
            vm.setViewFilter(TaskViewFilter.OVERDUE)
            assertEquals(listOf(overdueOldest, overdueRecent), vm.activeTasks.value!!.map { it.id })
            val overdueHeader = vm.taskListItems.value!!.filterIsInstance<TaskListItem.SectionHeader>().single()
            assertEquals("Overdue", overdueHeader.title)
            assertTrue(overdueHeader.isUrgentAccent)
        } finally {
            vm.taskListItems.removeObserver(itemsObs)
            vm.viewCounts.removeObserver(countsObs)
            vm.activeTasks.removeObserver(activeObs)
        }
    }

    // =========================================================================
    // 3. COMPLETION, RESTORATION, UNDO & MIDNIGHT ROLLOVER
    // =========================================================================

    @Test
    fun completionAndRestoration_updatesOverdueAndTodayViewsAndCountsAccurately(): Unit = runBlocking {
        val tz = TimeZone.getTimeZone("Asia/Kolkata")
        var clockNow = localMillis(2026, Calendar.NOVEMBER, 28, 12, 0, 0, 0, tz)

        val store = InMemoryStore()
        val repo = createRepo(store)
        val vm = createViewModel(store, { clockNow }, tz, Locale.US)

        val itemsObs = vm.taskListItems.keepObserved()
        val countsObs = vm.viewCounts.keepObserved()
        val activeObs = vm.activeTasks.keepObserved()
        val progressObs = vm.subtaskProgressMap.keepObserved()

        try {
            val overdueId = repo.insertTaskWithChecklistItems(
                Task(
                    title = "Pay Electricity Bill",
                    description = "Category: Personal",
                    priority = TaskPriority.HIGH,
                    dueDateMillis = localMillis(2026, Calendar.NOVEMBER, 25, 0, 0, 0, 0, tz)
                ),
                listOf(
                    ChecklistItem(taskId = 0, text = "Open portal", isChecked = true),
                    ChecklistItem(taskId = 0, text = "Download receipt", isChecked = false)
                )
            ).toInt()

            val todayId = repo.insertTaskWithChecklistItems(
                Task(
                    title = "Submit Weekly Report",
                    description = "Category: Work",
                    priority = TaskPriority.MEDIUM,
                    dueDateMillis = localMillis(2026, Calendar.NOVEMBER, 28, 0, 0, 0, 0, tz)
                ),
                emptyList()
            ).toInt()

            // Verify Overdue view initially has overdueId with subtask progress 1/2
            vm.setViewFilter(TaskViewFilter.OVERDUE)
            val overdueRow = vm.taskListItems.value!!.filterIsInstance<TaskListItem.TaskRow>().single()
            assertEquals(overdueId, overdueRow.task.id)
            assertEquals("1/2", overdueRow.subtaskProgress?.formatBadge())
            assertEquals(1, vm.viewCounts.value!!.overdue)

            // Complete overdue task -> immediately disappears from Overdue & count drops to 0
            vm.completeTask(overdueRow.task)
            assertTrue(vm.activeTasks.value!!.isEmpty())
            assertTrue(vm.taskListItems.value!!.isEmpty())
            assertEquals(0, vm.viewCounts.value!!.overdue)

            // Restore completed overdue task -> immediately reappears in Overdue with subtasks intact!
            vm.restoreTask(store.tasks.first { it.id == overdueId })
            assertEquals(listOf(overdueId), vm.activeTasks.value!!.map { it.id })
            assertEquals(1, vm.viewCounts.value!!.overdue)
            val restoredRow = vm.taskListItems.value!!.filterIsInstance<TaskListItem.TaskRow>().single()
            assertEquals("1/2", restoredRow.subtaskProgress?.formatBadge())

            // Delete + Undo while in Overdue view -> restores task and subtasks back into Overdue
            vm.deleteTaskWithUndo(restoredRow.task)
            val deletedEvent = vm.uiEvent.value as TaskUiEvent.TaskDeleted
            vm.consumeUiEvent()
            assertEquals(0, vm.viewCounts.value!!.overdue)

            vm.undoDelete(deletedEvent.token)
            assertEquals(listOf(overdueId), vm.activeTasks.value!!.map { it.id })
            assertEquals("1/2", vm.subtaskProgressMap.value!![overdueId]?.formatBadge())

            // Advance clock past midnight to Nov 29 -> todayId rolls over to OVERDUE automatically on refresh
            clockNow = localMillis(2026, Calendar.NOVEMBER, 29, 0, 1, 0, 0, tz)
            vm.refreshDateClassification()
            assertEquals(2, vm.viewCounts.value!!.overdue)
            assertEquals(0, vm.viewCounts.value!!.today)
            assertEquals(listOf(overdueId, todayId), vm.activeTasks.value!!.map { it.id })
        } finally {
            vm.taskListItems.removeObserver(itemsObs)
            vm.viewCounts.removeObserver(countsObs)
            vm.activeTasks.removeObserver(activeObs)
            vm.subtaskProgressMap.removeObserver(progressObs)
        }
    }

    // =========================================================================
    // 4. COMBINED FILTERS (VIEW + SEARCH + PRIORITY + CATEGORY + CLEAR/RESET)
    // =========================================================================

    @Test
    fun combinedFilters_searchPriorityCategoryAndView_workTogetherAndClearCleanly(): Unit = runBlocking {
        val tz = TimeZone.getTimeZone("Asia/Kolkata")
        val now = localMillis(2026, Calendar.NOVEMBER, 28, 11, 0, 0, 0, tz)

        val store = InMemoryStore()
        val repo = createRepo(store)
        val vm = createViewModel(store, { now }, tz, Locale.US)

        val activeObs = vm.activeTasks.keepObserved()
        val categoriesObs = vm.availableCategories.keepObserved()
        val itemsObs = vm.taskListItems.keepObserved()

        try {
            val t1 = repo.insertTaskWithChecklistItems(
                Task(
                    title = "Prepare Q4 Sprint Deck",
                    description = "Finalize metrics slides\n\nPriority: HIGH\nCategory: Work",
                    priority = TaskPriority.HIGH,
                    dueDateMillis = localMillis(2026, Calendar.NOVEMBER, 28, 0, 0, 0, 0, tz)
                ),
                emptyList()
            ).toInt()
            val t2 = repo.insertTaskWithChecklistItems(
                Task(
                    title = "Prepare Gym Bag",
                    description = "Shoes and towel\n\nPriority: HIGH\nCategory: Fitness",
                    priority = TaskPriority.HIGH,
                    dueDateMillis = localMillis(2026, Calendar.NOVEMBER, 28, 0, 0, 0, 0, tz)
                ),
                emptyList()
            ).toInt()
            val t3 = repo.insertTaskWithChecklistItems(
                Task(
                    title = "Prepare Sprint Notes",
                    description = "Low priority notes\n\nPriority: LOW\nCategory: Work",
                    priority = TaskPriority.LOW,
                    dueDateMillis = localMillis(2026, Calendar.NOVEMBER, 28, 0, 0, 0, 0, tz)
                ),
                emptyList()
            ).toInt()
            val t4 = repo.insertTaskWithChecklistItems(
                Task(
                    title = "Prepare Sprint Demo",
                    description = "Upcoming demo\n\nPriority: HIGH\nCategory: Work",
                    priority = TaskPriority.HIGH,
                    dueDateMillis = localMillis(2026, Calendar.DECEMBER, 2, 0, 0, 0, 0, tz)
                ),
                emptyList()
            ).toInt()

            // Custom category "Fitness" discovered dynamically alongside default categories
            assertTrue(vm.availableCategories.value!!.contains("Fitness"))
            assertTrue(vm.availableCategories.value!!.contains("Work"))

            // Combine all 4: TODAY + HIGH + Work + Search("Sprint") -> only t1
            vm.setViewFilter(TaskViewFilter.TODAY)
            vm.setPriorityFilter(TaskPriority.HIGH)
            vm.setCategoryFilter("Work")
            vm.setSearchQuery("sprint")
            assertEquals(listOf(t1), vm.activeTasks.value!!.map { it.id })

            // Switch view to UPCOMING keeping search + priority + category -> only t4
            vm.setViewFilter(TaskViewFilter.UPCOMING)
            assertEquals(listOf(t4), vm.activeTasks.value!!.map { it.id })

            // Back to TODAY; clear priority ONLY -> t1 and t3 (both Today + Work + "sprint")
            vm.setViewFilter(TaskViewFilter.TODAY)
            vm.clearPriorityFilter()
            assertEquals(listOf(t1, t3), vm.activeTasks.value!!.map { it.id })
            assertEquals("Work", vm.filterState.value!!.category)
            assertEquals("sprint", vm.filterState.value!!.searchQuery)

            // Clear search + set priority HIGH + clear category -> t1 and t2
            vm.clearSearchQuery()
            vm.clearCategoryFilter()
            vm.setPriorityFilter(TaskPriority.HIGH)
            assertEquals(listOf(t2, t1).sortedByDescending { it }, vm.activeTasks.value!!.map { it.id })

            // Non-matching search yields empty list
            vm.setSearchQuery("zzzz-not-found")
            assertTrue(vm.taskListItems.value!!.isEmpty())

            // Reset all filters -> clears search, priority, category, preserves TODAY view (t1, t2, t3)
            vm.resetAllFilters()
            assertEquals(TaskViewFilter.TODAY, vm.filterState.value!!.view)
            assertFalse(vm.filterState.value!!.hasAnyFilter)
            assertEquals(3, vm.activeTasks.value!!.size)
        } finally {
            vm.activeTasks.removeObserver(activeObs)
            vm.availableCategories.removeObserver(categoriesObs)
            vm.taskListItems.removeObserver(itemsObs)
        }
    }

    // =========================================================================
    // 5. LEGACY V2 DESCRIPTION COMPATIBILITY & AI GENERATED TASKS
    // =========================================================================

    @Test
    fun legacyDescriptionMetadata_classifiesAndFiltersWithoutSchemaChanges() {
        val tz = TimeZone.getTimeZone("Asia/Kolkata")
        val now = localMillis(2026, Calendar.NOVEMBER, 28, 9, 0, 0, 0, tz)

        val legacyOverdue = Task(
            id = 1,
            title = "Legacy Overdue Task",
            description = "Call accountant\n\nPriority: HIGH\nCategory: Work\nDue: Nov 24, 2026",
            priority = TaskPriority.LOW, // default column value before V3 UI populated it
            dueDateMillis = null
        )
        val legacyToday = Task(
            id = 2,
            title = "Legacy Today Task",
            description = "Buy groceries\n\nPriority: MEDIUM\nCategory: Shopping\nDue: Nov 28, 2026",
            priority = TaskPriority.LOW,
            dueDateMillis = null
        )
        val aiUpcoming = Task(
            id = 3,
            title = "AI Planned Launch",
            description = "Launch checklist\n\nPriority: URGENT\nCategory: Work\nDue: in 5 days",
            priority = TaskPriority.URGENT,
            dueDateMillis = TaskDateClassifier.parseDueDateAtCreation("in 5 days", now, tz, Locale.US),
            dueDateLabel = "in 5 days",
            source = TaskSource.AI_TEXT
        )

        val all = listOf(aiUpcoming, legacyToday, legacyOverdue)
        val counts = TaskFilterEngine.computeViewCounts(all, now, tz, Locale.US)

        assertEquals(3, counts.allActive)
        assertEquals(1, counts.overdue)
        assertEquals(1, counts.today)
        assertEquals(1, counts.upcoming)

        val overdueMeta = TaskFilterEngine.resolveMetadata(legacyOverdue, tz, Locale.US)
        assertEquals(TaskPriority.HIGH, overdueMeta.priority)
        assertEquals("Work", overdueMeta.categoryName)
        assertEquals("Call accountant", overdueMeta.cleanDescription)
        assertNotNull(overdueMeta.dueDateMillis)
        assertTrue(TaskDateClassifier.formatDueBadge(overdueMeta.dueDateMillis!!, now, tz, Locale.US).contains("4d overdue"))
    }
}
