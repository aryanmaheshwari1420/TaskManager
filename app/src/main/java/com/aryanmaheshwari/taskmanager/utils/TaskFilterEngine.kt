package com.aryanmaheshwari.taskmanager.utils

import com.aryanmaheshwari.taskmanager.data.local.Task
import com.aryanmaheshwari.taskmanager.data.local.TaskPriority
import com.aryanmaheshwari.taskmanager.data.local.TaskSubtaskProgress
import com.aryanmaheshwari.taskmanager.ui.viewmodel.TaskListItem
import java.util.Locale
import java.util.TimeZone

/**
 * Primary task view tabs on the main workspace.
 */
enum class TaskViewFilter {
    ALL,
    TODAY,
    UPCOMING,
    OVERDUE
}

/**
 * Single source of truth for combined view selection and active filters in [com.aryanmaheshwari.taskmanager.ui.viewmodel.TaskViewModel].
 */
data class TaskFilterState(
    val view: TaskViewFilter = TaskViewFilter.ALL,
    val searchQuery: String = "",
    val priority: Int? = null,
    val category: String? = null
) {
    val hasSecondaryFilters: Boolean
        get() = priority != null || !category.isNullOrBlank()

    val hasAnyFilter: Boolean
        get() = searchQuery.isNotBlank() || hasSecondaryFilters
}

/**
 * Live active-task badge counts per view (excluding completed tasks).
 */
data class TaskViewCounts(
    val allActive: Int = 0,
    val today: Int = 0,
    val upcoming: Int = 0,
    val overdue: Int = 0
)

/**
 * Resolved effective metadata for a [Task], unifying V3 entity columns with legacy
 * description-encoded tags so filtering and display share one single source of truth.
 */
data class EffectiveTaskMetadata(
    val cleanDescription: String,
    val priority: Int,
    val categoryName: String?,
    val dueDateMillis: Long?,
    val dueDateLabel: String?
)

/**
 * Pure Kotlin filtering, date classification, and sectioned list builder used by [com.aryanmaheshwari.taskmanager.ui.viewmodel.TaskViewModel].
 */
object TaskFilterEngine {

    val DEFAULT_CATEGORIES = listOf("Work", "Personal", "Learning", "Shopping", "Health")

    /**
     * Resolves a task's effective priority, category, due date, and clean description
     * using real V3 columns first and falling back cleanly to legacy description tags.
     */
    fun resolveMetadata(
        task: Task,
        timeZone: TimeZone = TimeZone.getDefault(),
        locale: Locale = Locale.getDefault()
    ): EffectiveTaskMetadata {
        var parsedPriority: Int? = null
        var parsedCategory: String? = null
        var parsedDueRaw: String? = null
        val cleanLines = mutableListOf<String>()

        for (line in task.description.split("\n")) {
            val trimmed = line.trim()
            when {
                trimmed.startsWith("Priority:") -> {
                    val raw = trimmed.substringAfter("Priority:").trim()
                    TaskPriority.parseStrict(raw)?.let { parsedPriority = it }
                }
                trimmed.startsWith("Category:") -> {
                    val raw = trimmed.substringAfter("Category:").trim()
                    if (raw.isNotBlank() && !raw.equals("null", ignoreCase = true)) {
                        parsedCategory = raw
                    }
                }
                trimmed.startsWith("Due:") -> {
                    val raw = trimmed.substringAfter("Due:").trim()
                    if (raw.isNotBlank() && !raw.equals("null", ignoreCase = true)) {
                        parsedDueRaw = raw
                    }
                }
                trimmed.startsWith("Checklist:") || trimmed.startsWith("•") -> Unit
                trimmed.equals("null", ignoreCase = true) -> Unit
                else -> cleanLines.add(line)
            }
        }

        val effectivePriority = when {
            task.priority != TaskPriority.LOW -> task.priority
            parsedPriority != null -> parsedPriority!!
            else -> TaskPriority.LOW
        }

        val effectiveDueMillis = task.dueDateMillis
            ?: TaskDateClassifier.parseAbsoluteDueDate(task.dueDateLabel, timeZone, locale)
            ?: TaskDateClassifier.parseAbsoluteDueDate(parsedDueRaw, timeZone, locale)

        val effectiveDueLabel = when {
            effectiveDueMillis != null -> null
            !task.dueDateLabel.isNullOrBlank() -> task.dueDateLabel.trim()
            !parsedDueRaw.isNullOrBlank() -> parsedDueRaw
            else -> null
        }

        return EffectiveTaskMetadata(
            cleanDescription = TaskDescriptionResolver.cleanText(cleanLines.joinToString("\n")),
            priority = effectivePriority,
            categoryName = parsedCategory,
            dueDateMillis = effectiveDueMillis,
            dueDateLabel = effectiveDueLabel
        )
    }

    /**
     * Computes live active counts across All, Today, Upcoming, and Overdue
     * (completed tasks are strictly excluded from all active view counts).
     */
    fun computeViewCounts(
        tasks: List<Task>,
        nowMillis: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault(),
        locale: Locale = Locale.getDefault()
    ): TaskViewCounts {
        var allActive = 0
        var today = 0
        var upcoming = 0
        var overdue = 0

        for (task in tasks) {
            if (task.isCompleted) continue
            allActive++
            val meta = resolveMetadata(task, timeZone, locale)
            when (TaskDateClassifier.classify(meta.dueDateMillis, nowMillis, timeZone)) {
                DueDateBucket.TODAY -> today++
                DueDateBucket.UPCOMING -> upcoming++
                DueDateBucket.OVERDUE -> overdue++
                DueDateBucket.NONE -> Unit
            }
        }
        return TaskViewCounts(allActive = allActive, today = today, upcoming = upcoming, overdue = overdue)
    }

    /**
     * Collects default categories plus any distinct custom categories present in [tasks].
     */
    fun collectAvailableCategories(tasks: List<Task>): List<String> {
        val seenLower = LinkedHashSet<String>()
        val result = mutableListOf<String>()

        fun addIfNew(name: String) {
            val trimmed = name.trim()
            if (trimmed.isNotEmpty() && seenLower.add(trimmed.lowercase(Locale.ROOT))) {
                result.add(trimmed)
            }
        }

        DEFAULT_CATEGORIES.forEach { addIfNew(it) }
        tasks.forEach { task ->
            resolveMetadata(task).categoryName?.let { addIfNew(it) }
        }
        return result
    }

    /**
     * Applies combined search + priority + category filters to [tasks].
     */
    fun filterByCriteria(
        tasks: List<Task>,
        state: TaskFilterState,
        timeZone: TimeZone = TimeZone.getDefault(),
        locale: Locale = Locale.getDefault()
    ): List<Task> {
        val query = state.searchQuery.trim().lowercase(locale)
        val priorityFilter = state.priority
        val categoryFilter = state.category?.trim()?.takeIf { it.isNotEmpty() }

        if (query.isEmpty() && priorityFilter == null && categoryFilter == null) {
            return tasks
        }

        return tasks.filter { task ->
            val meta = resolveMetadata(task, timeZone, locale)

            if (priorityFilter != null && meta.priority != priorityFilter) {
                return@filter false
            }

            if (categoryFilter != null &&
                !meta.categoryName.equals(categoryFilter, ignoreCase = true)
            ) {
                return@filter false
            }

            if (query.isNotEmpty()) {
                val matchesTitle = task.title.lowercase(locale).contains(query)
                val matchesDesc = meta.cleanDescription.lowercase(locale).contains(query)
                val matchesCat = meta.categoryName?.lowercase(locale)?.contains(query) == true
                if (!matchesTitle && !matchesDesc && !matchesCat) {
                    return@filter false
                }
            }

            true
        }
    }

    /**
     * Returns only the active tasks matching the currently selected [TaskFilterState] (view + search + priority + category),
     * sorted appropriately for that view. Completed tasks are strictly excluded.
     */
    fun activeTasksForState(
        tasks: List<Task>,
        state: TaskFilterState,
        nowMillis: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault(),
        locale: Locale = Locale.getDefault()
    ): List<Task> {
        val matchingActive = filterByCriteria(tasks, state, timeZone, locale)
            .filter { !it.isCompleted }

        return when (state.view) {
            TaskViewFilter.ALL -> matchingActive // preserves existing newest-first (id DESC) ordering

            TaskViewFilter.TODAY -> matchingActive
                .map { it to resolveMetadata(it, timeZone, locale) }
                .filter { (_, meta) ->
                    TaskDateClassifier.classify(meta.dueDateMillis, nowMillis, timeZone) == DueDateBucket.TODAY
                }
                .sortedWith(
                    compareByDescending<Pair<Task, EffectiveTaskMetadata>> { it.second.priority }
                        .thenBy { it.second.dueDateMillis ?: Long.MAX_VALUE }
                        .thenByDescending { it.first.id }
                )
                .map { it.first }

            TaskViewFilter.UPCOMING -> matchingActive
                .map { it to resolveMetadata(it, timeZone, locale) }
                .filter { (_, meta) ->
                    TaskDateClassifier.classify(meta.dueDateMillis, nowMillis, timeZone) == DueDateBucket.UPCOMING
                }
                .sortedWith(
                    compareBy<Pair<Task, EffectiveTaskMetadata>> {
                        TaskDateClassifier.startOfLocalDay(it.second.dueDateMillis!!, timeZone)
                    }
                        .thenByDescending { it.second.priority }
                        .thenBy { it.second.dueDateMillis ?: Long.MAX_VALUE }
                        .thenByDescending { it.first.id }
                )
                .map { it.first }

            TaskViewFilter.OVERDUE -> matchingActive
                .map { it to resolveMetadata(it, timeZone, locale) }
                .filter { (_, meta) ->
                    TaskDateClassifier.classify(meta.dueDateMillis, nowMillis, timeZone) == DueDateBucket.OVERDUE
                }
                .sortedWith(
                    compareBy<Pair<Task, EffectiveTaskMetadata>> { it.second.dueDateMillis ?: Long.MAX_VALUE }
                        .thenByDescending { it.second.priority }
                        .thenBy { it.first.id }
                )
                .map { it.first }
        }
    }

    /**
     * Builds the sectioned list for [com.aryanmaheshwari.taskmanager.ui.adapter.TaskAdapter]
     * for the selected view, combined filters, Completed collapse state, and subtask progress.
     */
    fun buildListItems(
        tasks: List<Task>,
        state: TaskFilterState,
        progressMap: Map<Int, TaskSubtaskProgress>,
        isCompletedExpanded: Boolean,
        nowMillis: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault(),
        locale: Locale = Locale.getDefault()
    ): List<TaskListItem> {
        val criteriaMatched = filterByCriteria(tasks, state, timeZone, locale)
        val activeForView = activeTasksForState(tasks, state, nowMillis, timeZone, locale)

        return when (state.view) {
            TaskViewFilter.ALL -> {
                val completed = criteriaMatched
                    .filter { it.isCompleted }
                    .sortedWith(
                        compareByDescending<Task> { it.completedAt ?: 0L }
                            .thenByDescending { it.id }
                    )
                if (activeForView.isEmpty() && completed.isEmpty()) {
                    return emptyList()
                }
                buildList {
                    add(
                        TaskListItem.SectionHeader(
                            title = "Active Tasks",
                            count = activeForView.size,
                            isCompletedSection = false,
                            isExpanded = true
                        )
                    )
                    if (activeForView.isEmpty()) {
                        add(TaskListItem.EmptyActiveHint("All caught up! Add a new task or review Completed below."))
                    } else {
                        activeForView.forEach { task ->
                            add(TaskListItem.TaskRow(task, progressMap[task.id]))
                        }
                    }
                    if (completed.isNotEmpty()) {
                        add(
                            TaskListItem.SectionHeader(
                                title = "Completed",
                                count = completed.size,
                                isCompletedSection = true,
                                isExpanded = isCompletedExpanded
                            )
                        )
                        if (isCompletedExpanded) {
                            completed.forEach { task ->
                                add(TaskListItem.TaskRow(task, progressMap[task.id]))
                            }
                        }
                    }
                }
            }

            TaskViewFilter.TODAY -> {
                if (activeForView.isEmpty()) return emptyList()
                buildList {
                    add(
                        TaskListItem.SectionHeader(
                            title = "Due Today",
                            count = activeForView.size,
                            isCompletedSection = false,
                            isExpanded = true,
                            customStableId = TaskListItem.ID_TODAY_HEADER
                        )
                    )
                    activeForView.forEach { task ->
                        add(TaskListItem.TaskRow(task, progressMap[task.id]))
                    }
                }
            }

            TaskViewFilter.UPCOMING -> {
                if (activeForView.isEmpty()) return emptyList()
                // Group upcoming tasks by DST-invariant local epoch day index
                val groupedByDay = LinkedHashMap<Long, MutableList<Pair<Task, Long>>>()
                for (task in activeForView) {
                    val dueMillis = resolveMetadata(task, timeZone, locale).dueDateMillis ?: continue
                    val localDay = TaskDateClassifier.localEpochDay(dueMillis, timeZone)
                    groupedByDay.getOrPut(localDay) { mutableListOf() }.add(task to dueMillis)
                }

                buildList {
                    for ((localDay, dayEntries) in groupedByDay) {
                        val representativeDueMillis = dayEntries.first().second
                        val headerTitle = TaskDateClassifier.formatUpcomingDateHeader(
                            dueDateMillis = representativeDueMillis,
                            nowMillis = nowMillis,
                            timeZone = timeZone,
                            locale = locale
                        )
                        val dayStableId = TaskListItem.upcomingDayStableId(localDay)
                        add(
                            TaskListItem.SectionHeader(
                                title = headerTitle,
                                count = dayEntries.size,
                                isCompletedSection = false,
                                isExpanded = true,
                                customStableId = dayStableId
                            )
                        )
                        dayEntries.forEach { (task, _) ->
                            add(TaskListItem.TaskRow(task, progressMap[task.id]))
                        }
                    }
                }
            }

            TaskViewFilter.OVERDUE -> {
                if (activeForView.isEmpty()) return emptyList()
                buildList {
                    add(
                        TaskListItem.SectionHeader(
                            title = "Overdue",
                            count = activeForView.size,
                            isCompletedSection = false,
                            isExpanded = true,
                            customStableId = TaskListItem.ID_OVERDUE_HEADER,
                            isUrgentAccent = true
                        )
                    )
                    activeForView.forEach { task ->
                        add(TaskListItem.TaskRow(task, progressMap[task.id]))
                    }
                }
            }
        }
    }
}
