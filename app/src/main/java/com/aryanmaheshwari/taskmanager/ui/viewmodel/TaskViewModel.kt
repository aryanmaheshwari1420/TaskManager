package com.aryanmaheshwari.taskmanager.ui.viewmodel

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import androidx.lifecycle.*
import com.aryanmaheshwari.taskmanager.data.local.ChecklistItem
import com.aryanmaheshwari.taskmanager.data.local.Task
import com.aryanmaheshwari.taskmanager.data.local.TaskDatabase
import com.aryanmaheshwari.taskmanager.data.local.TaskSubtaskProgress
import com.aryanmaheshwari.taskmanager.data.repository.DeletedTaskSnapshot
import com.aryanmaheshwari.taskmanager.data.repository.TaskRepository
import com.aryanmaheshwari.taskmanager.utils.TaskFilterEngine
import com.aryanmaheshwari.taskmanager.utils.TaskFilterState
import com.aryanmaheshwari.taskmanager.utils.TaskViewCounts
import com.aryanmaheshwari.taskmanager.utils.TaskViewFilter
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.*

/**
 * Flat UI items rendered by [com.aryanmaheshwari.taskmanager.ui.adapter.TaskAdapter]
 * for the sectioned Active / Completed and Today / Upcoming / Overdue task lists.
 */
sealed class TaskListItem(val stableId: Long) {
    data class SectionHeader(
        val title: String,
        val count: Int,
        val isCompletedSection: Boolean,
        val isExpanded: Boolean,
        val customStableId: Long? = null,
        val isUrgentAccent: Boolean = false
    ) : TaskListItem(
        customStableId ?: if (isCompletedSection) ID_COMPLETED_HEADER else ID_ACTIVE_HEADER
    )

    data class EmptyActiveHint(
        val message: String
    ) : TaskListItem(ID_EMPTY_ACTIVE_HINT)

    data class TaskRow(
        val task: Task,
        val subtaskProgress: TaskSubtaskProgress?
    ) : TaskListItem(task.id.toLong())

    companion object {
        const val ID_ACTIVE_HEADER = -1L
        const val ID_COMPLETED_HEADER = -2L
        const val ID_EMPTY_ACTIVE_HINT = -3L
        const val ID_TODAY_HEADER = -4L
        const val ID_OVERDUE_HEADER = -5L

        fun upcomingDayStableId(localEpochDay: Long): Long =
            -(100_000L + localEpochDay)
    }
}

/**
 * One-shot UI events emitted by [TaskViewModel] for Undo Snackbar and error feedback.
 */
sealed interface TaskUiEvent {
    data class TaskDeleted(val token: String, val taskTitle: String) : TaskUiEvent
    data class OperationError(val message: String) : TaskUiEvent
}

/**
 * TaskViewModel handles business logic for tasks, completion, Undo delete, subtasks, and ad-related events.
 */
class TaskViewModel internal constructor(
    application: Application,
    private val repository: TaskRepository,
    private val sharedPref: SharedPreferences?,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val timeZoneProvider: () -> TimeZone = { TimeZone.getDefault() },
    private val localeProvider: () -> Locale = { Locale.getDefault() }
) : AndroidViewModel(application) {

    constructor(application: Application) : this(
        application = application,
        repository = TaskRepository(TaskDatabase.getDatabase(application)),
        sharedPref = application.getSharedPreferences("ads_pref", Context.MODE_PRIVATE)
    )

    val allTasks: LiveData<List<Task>> = repository.allTasks
    val subtaskProgressMap: LiveData<Map<Int, TaskSubtaskProgress>> =
        repository.allSubtaskProgress.map { list ->
            list.associateBy { it.taskId }
        }

    private var taskCountInternal: Int
        get() = sharedPref?.getInt("task_count", 0) ?: 0
        set(value) {
            sharedPref?.edit()?.putInt("task_count", value)?.apply()
        }

    // Premium status (watch rewarded ad to unlock for the day)
    val isPremium: Boolean
        get() {
            val lastDate = sharedPref?.getString("premium_date", "") ?: ""
            val currentDate = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date())
            return lastDate == currentDate
        }

    // Free task restriction limit (set to 10 for demonstration)
    private val FREE_TASK_LIMIT = 10

    // Pending Undo snapshots keyed by unique token (supports rapid consecutive deletes safely)
    private val pendingUndoSnapshots = LinkedHashMap<String, DeletedTaskSnapshot>()

    private val _uiEvent = MutableLiveData<TaskUiEvent?>()
    val uiEvent: LiveData<TaskUiEvent?> = _uiEvent

    private val _isCompletedExpanded = MutableLiveData(true)
    val isCompletedExpanded: LiveData<Boolean> = _isCompletedExpanded

    /**
     * Unlocks unlimited task creation for the current day.
     */
    fun setPremiumForToday() {
        val currentDate = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date())
        sharedPref?.edit()?.putString("premium_date", currentDate)?.apply()
    }

    /**
     * Checks if task creation is restricted.
     */
    fun canAddTask(): Boolean {
        if (isPremium) return true
        val currentTaskCount = allTasks.value?.size ?: 0
        return currentTaskCount < FREE_TASK_LIMIT
    }

    /**
     * Logic to check if an interstitial ad should be shown.
     * Resets the counter if true.
     */
    fun checkAndResetInterstitialTrigger(): Boolean {
        if (taskCountInternal >= 4) {
            taskCountInternal = 0
            return true
        }
        return false
    }

    private val _filterState = MutableLiveData(TaskFilterState())
    val filterState: LiveData<TaskFilterState> = _filterState

    // Incrementing tick allows refreshing local date boundaries onResume (midnight / timezone changes)
    private val dateRefreshTick = MutableLiveData(0)

    val availableCategories: LiveData<List<String>> = allTasks.map { tasks ->
        TaskFilterEngine.collectAvailableCategories(tasks)
    }

    val viewCounts: LiveData<TaskViewCounts> = MediatorLiveData<TaskViewCounts>().apply {
        fun rebuildCounts() {
            value = TaskFilterEngine.computeViewCounts(
                tasks = allTasks.value.orEmpty(),
                nowMillis = clock(),
                timeZone = timeZoneProvider(),
                locale = localeProvider()
            )
        }
        addSource(allTasks) { rebuildCounts() }
        addSource(dateRefreshTick) { rebuildCounts() }
    }

    val filteredTasks: LiveData<List<Task>> = MediatorLiveData<List<Task>>().apply {
        fun rebuildFiltered() {
            val state = _filterState.value ?: TaskFilterState()
            value = TaskFilterEngine.filterByCriteria(
                tasks = allTasks.value.orEmpty(),
                state = state,
                timeZone = timeZoneProvider(),
                locale = localeProvider()
            )
        }
        addSource(allTasks) { rebuildFiltered() }
        addSource(_filterState) { rebuildFiltered() }
    }

    val activeTasks: LiveData<List<Task>> = MediatorLiveData<List<Task>>().apply {
        fun rebuildActive() {
            val state = _filterState.value ?: TaskFilterState()
            value = TaskFilterEngine.activeTasksForState(
                tasks = allTasks.value.orEmpty(),
                state = state,
                nowMillis = clock(),
                timeZone = timeZoneProvider(),
                locale = localeProvider()
            )
        }
        addSource(allTasks) { rebuildActive() }
        addSource(_filterState) { rebuildActive() }
        addSource(dateRefreshTick) { rebuildActive() }
    }

    val completedTasks: LiveData<List<Task>> = filteredTasks.map { tasks ->
        tasks
            .filter { it.isCompleted }
            .sortedWith(
                compareByDescending<Task> { it.completedAt ?: 0L }
                    .thenByDescending { it.id }
            )
    }

    /**
     * Combines all tasks, active view/filter state, Completed section expand/collapse state,
     * date boundary refreshes, and aggregate subtask progress into a single sectioned list
     * for [com.aryanmaheshwari.taskmanager.ui.adapter.TaskAdapter].
     */
    val taskListItems: LiveData<List<TaskListItem>> = MediatorLiveData<List<TaskListItem>>().apply {
        fun rebuild() {
            val tasks = allTasks.value.orEmpty()
            val state = _filterState.value ?: TaskFilterState()
            val progressMap = subtaskProgressMap.value.orEmpty()
            val expanded = _isCompletedExpanded.value ?: true
            value = TaskFilterEngine.buildListItems(
                tasks = tasks,
                state = state,
                progressMap = progressMap,
                isCompletedExpanded = expanded,
                nowMillis = clock(),
                timeZone = timeZoneProvider(),
                locale = localeProvider()
            )
        }
        addSource(allTasks) { rebuild() }
        addSource(_filterState) { rebuild() }
        addSource(subtaskProgressMap) { rebuild() }
        addSource(_isCompletedExpanded) { rebuild() }
        addSource(dateRefreshTick) { rebuild() }
    }

    fun setViewFilter(view: TaskViewFilter) {
        val current = _filterState.value ?: TaskFilterState()
        if (current.view != view) {
            _filterState.value = current.copy(view = view)
        }
    }

    fun setSearchQuery(query: String) {
        val current = _filterState.value ?: TaskFilterState()
        if (current.searchQuery != query) {
            _filterState.value = current.copy(searchQuery = query)
        }
    }

    fun setPriorityFilter(priority: Int?) {
        val current = _filterState.value ?: TaskFilterState()
        if (current.priority != priority) {
            _filterState.value = current.copy(priority = priority)
        }
    }

    fun togglePriorityFilter(priority: Int) {
        val current = _filterState.value ?: TaskFilterState()
        val next = if (current.priority == priority) null else priority
        _filterState.value = current.copy(priority = next)
    }

    fun setCategoryFilter(category: String?) {
        val normalized = category?.trim()?.takeIf { it.isNotEmpty() }
        val current = _filterState.value ?: TaskFilterState()
        if (current.category != normalized) {
            _filterState.value = current.copy(category = normalized)
        }
    }

    fun clearPriorityFilter() = setPriorityFilter(null)

    fun clearCategoryFilter() = setCategoryFilter(null)

    fun clearSearchQuery() = setSearchQuery("")

    fun resetAllFilters() {
        val current = _filterState.value ?: TaskFilterState()
        _filterState.value = current.copy(
            searchQuery = "",
            priority = null,
            category = null
        )
    }

    fun refreshDateClassification() {
        dateRefreshTick.value = (dateRefreshTick.value ?: 0) + 1
    }

    fun toggleCompletedSection() {
        _isCompletedExpanded.value = !(_isCompletedExpanded.value ?: true)
    }

    fun consumeUiEvent() {
        _uiEvent.value = null
    }

    // --- Task Completion & Undo Delete ---

    fun completeTask(task: Task) = viewModelScope.launch(ioDispatcher) {
        try {
            val updated = repository.completeTask(task.id, clock())
            if (!updated) {
                emitUiEvent(TaskUiEvent.OperationError("Could not complete task."))
            }
        } catch (_: Exception) {
            emitUiEvent(TaskUiEvent.OperationError("Failed to complete task."))
        }
    }

    fun restoreTask(task: Task) = viewModelScope.launch(ioDispatcher) {
        try {
            val updated = repository.restoreTask(task.id, clock())
            if (!updated) {
                emitUiEvent(TaskUiEvent.OperationError("Could not restore task."))
            }
        } catch (_: Exception) {
            emitUiEvent(TaskUiEvent.OperationError("Failed to restore task."))
        }
    }

    fun toggleTaskCompletion(task: Task) {
        if (task.isCompleted) {
            restoreTask(task)
        } else {
            completeTask(task)
        }
    }

    fun deleteTaskWithUndo(task: Task) = viewModelScope.launch(ioDispatcher) {
        try {
            val snapshot = repository.deleteTaskWithSnapshot(task)
            synchronized(pendingUndoSnapshots) {
                pendingUndoSnapshots[snapshot.token] = snapshot
            }
            emitUiEvent(TaskUiEvent.TaskDeleted(snapshot.token, snapshot.task.title))
        } catch (_: Exception) {
            emitUiEvent(TaskUiEvent.OperationError("Failed to delete task."))
        }
    }

    /**
     * Atomically consumes [token] once (preventing double-restore) and restores the deleted
     * task along with all its original subtasks.
     */
    fun undoDelete(token: String) = viewModelScope.launch(ioDispatcher) {
        val snapshot = synchronized(pendingUndoSnapshots) {
            pendingUndoSnapshots.remove(token)
        } ?: return@launch

        try {
            repository.restoreDeletedTask(snapshot)
        } catch (_: Exception) {
            emitUiEvent(TaskUiEvent.OperationError("Failed to undo delete."))
        }
    }

    /**
     * Releases a pending Undo snapshot once its Snackbar expires or is dismissed without Undo.
     */
    fun discardUndo(token: String) {
        synchronized(pendingUndoSnapshots) {
            pendingUndoSnapshots.remove(token)
        }
    }

    internal fun pendingUndoCount(): Int = synchronized(pendingUndoSnapshots) {
        pendingUndoSnapshots.size
    }

    private suspend fun emitUiEvent(event: TaskUiEvent) {
        withContext(mainDispatcher) {
            _uiEvent.value = event
        }
    }

    // --- Existing Task CRUD ---

    fun loadTaskById(taskId: Int, onResult: (Task?) -> Unit) = viewModelScope.launch(ioDispatcher) {
        val loaded = try {
            if (taskId > 0) repository.getTaskByIdSync(taskId) else null
        } catch (_: Exception) {
            null
        }
        withContext(mainDispatcher) {
            onResult(loaded)
        }
    }

    fun delete(task: Task) = viewModelScope.launch(ioDispatcher) { repository.delete(task) }

    fun update(task: Task) = viewModelScope.launch(ioDispatcher) { repository.update(task) }

    fun insert(task: Task) = viewModelScope.launch(ioDispatcher) {
        repository.insert(task)
        
        // Increment counter after successful insertion
        taskCountInternal++
    }

    // --- Interactive Subtasks ---

    fun getChecklistItems(taskId: Int): LiveData<List<ChecklistItem>> =
        repository.getChecklistItems(taskId)

    fun insertWithSubtasks(
        task: Task,
        draftSubtasks: List<ChecklistItem>,
        onComplete: ((Boolean) -> Unit)? = null
    ) = viewModelScope.launch(ioDispatcher) {
        try {
            repository.insertTaskWithChecklistItems(task, draftSubtasks)
            taskCountInternal++
            withContext(mainDispatcher) {
                onComplete?.invoke(true)
            }
        } catch (_: Exception) {
            withContext(mainDispatcher) {
                onComplete?.invoke(false)
            }
        }
    }

    fun updateWithOptionalSubtask(
        task: Task,
        pendingSubtaskText: String?,
        onComplete: () -> Unit
    ) = viewModelScope.launch(ioDispatcher) {
        if (!pendingSubtaskText.isNullOrBlank()) {
            repository.addChecklistItem(task.id, pendingSubtaskText)
        }
        repository.update(task)
        withContext(mainDispatcher) {
            onComplete()
        }
    }

    fun addSubtask(taskId: Int, text: String) = viewModelScope.launch(ioDispatcher) {
        repository.addChecklistItem(taskId, text)
    }

    fun toggleSubtask(itemId: Int, isChecked: Boolean) = viewModelScope.launch(ioDispatcher) {
        repository.toggleChecklistItem(itemId, isChecked)
    }

    fun deleteSubtask(item: ChecklistItem) = viewModelScope.launch(ioDispatcher) {
        repository.deleteChecklistItemAndReindex(item)
    }

    fun importLegacySubtasksIfEmpty(taskId: Int, checklistTexts: List<String>) =
        viewModelScope.launch(ioDispatcher) {
            repository.importLegacyChecklistIfEmpty(taskId, checklistTexts)
        }
}
