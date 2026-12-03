package com.aryanmaheshwari.taskmanager.widget

import com.aryanmaheshwari.taskmanager.data.local.Task
import com.aryanmaheshwari.taskmanager.data.local.TaskSubtaskProgress
import com.aryanmaheshwari.taskmanager.utils.DueDateBucket
import com.aryanmaheshwari.taskmanager.utils.EffectiveTaskMetadata
import com.aryanmaheshwari.taskmanager.utils.TaskDateClassifier
import com.aryanmaheshwari.taskmanager.utils.TaskFilterEngine
import java.util.Locale
import java.util.TimeZone

/**
 * Immutable row model rendered by the home screen task widget.
 */
data class TaskWidgetRow(
    val taskId: Int,
    val title: String,
    val priority: Int,
    val dueDateBucket: DueDateBucket,
    val dueBadgeText: String?,
    val subtaskProgressText: String?,
    val isAllSubtasksCompleted: Boolean
)

/**
 * Immutable snapshot of widget counts and capped prioritized task rows.
 *
 * Counts (`totalPendingCount`, `overdueCount`, `todayCount`, `upcomingCount`) always reflect
 * ALL incomplete tasks before applying [TaskWidgetDataMapper.MAX_WIDGET_ITEMS].
 */
data class TaskWidgetSnapshot(
    val totalPendingCount: Int,
    val overdueCount: Int,
    val todayCount: Int,
    val upcomingCount: Int,
    val rows: List<TaskWidgetRow>,
    val remainingCount: Int
)

/**
 * Pure Kotlin mapper that transforms Room [Task] and [TaskSubtaskProgress] records into a
 * prioritized, capped [TaskWidgetSnapshot] by reusing [TaskFilterEngine] and [TaskDateClassifier].
 */
object TaskWidgetDataMapper {

    const val MAX_WIDGET_ITEMS = 25

    private data class ClassifiedTask(
        val task: Task,
        val meta: EffectiveTaskMetadata,
        val bucket: DueDateBucket,
        val localEpochDay: Long?
    )

    fun map(
        tasks: List<Task>,
        subtaskProgressList: List<TaskSubtaskProgress> = emptyList(),
        nowMillis: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault(),
        locale: Locale = Locale.getDefault(),
        maxItems: Int = MAX_WIDGET_ITEMS
    ): TaskWidgetSnapshot {
        val progressByTaskId = subtaskProgressList.associateBy { it.taskId }

        var overdueCount = 0
        var todayCount = 0
        var upcomingCount = 0

        val classifiedActive = buildList {
            for (task in tasks) {
                if (task.isCompleted) continue
                val meta = TaskFilterEngine.resolveMetadata(task, timeZone, locale)
                val bucket = TaskDateClassifier.classify(meta.dueDateMillis, nowMillis, timeZone)
                when (bucket) {
                    DueDateBucket.OVERDUE -> overdueCount++
                    DueDateBucket.TODAY -> todayCount++
                    DueDateBucket.UPCOMING -> upcomingCount++
                    DueDateBucket.NONE -> Unit
                }
                val epochDay = meta.dueDateMillis?.let { TaskDateClassifier.localEpochDay(it, timeZone) }
                add(ClassifiedTask(task, meta, bucket, epochDay))
            }
        }

        val sorted = classifiedActive.sortedWith(widgetComparator())
        val effectiveCap = maxItems.coerceAtLeast(0)
        val cappedRows = sorted.take(effectiveCap).map { entry ->
            val dueBadge = when {
                entry.meta.dueDateMillis != null -> TaskDateClassifier.formatDueBadge(
                    dueDateMillis = entry.meta.dueDateMillis,
                    nowMillis = nowMillis,
                    timeZone = timeZone,
                    locale = locale
                )
                !entry.meta.dueDateLabel.isNullOrBlank() -> entry.meta.dueDateLabel
                else -> null
            }

            val progress = progressByTaskId[entry.task.id]?.takeIf { it.totalCount > 0 }
            TaskWidgetRow(
                taskId = entry.task.id,
                title = entry.task.title,
                priority = entry.meta.priority,
                dueDateBucket = entry.bucket,
                dueBadgeText = dueBadge,
                subtaskProgressText = progress?.formatBadge(),
                isAllSubtasksCompleted = progress?.isAllCompleted == true
            )
        }

        val totalPending = classifiedActive.size
        return TaskWidgetSnapshot(
            totalPendingCount = totalPending,
            overdueCount = overdueCount,
            todayCount = todayCount,
            upcomingCount = upcomingCount,
            rows = cappedRows,
            remainingCount = (totalPending - cappedRows.size).coerceAtLeast(0)
        )
    }

    private fun bucketOrder(bucket: DueDateBucket): Int = when (bucket) {
        DueDateBucket.OVERDUE -> 0
        DueDateBucket.TODAY -> 1
        DueDateBucket.UPCOMING -> 2
        DueDateBucket.NONE -> 3
    }

    private fun widgetComparator(): Comparator<ClassifiedTask> = Comparator { a, b ->
        val bucketDiff = bucketOrder(a.bucket) - bucketOrder(b.bucket)
        if (bucketDiff != 0) return@Comparator bucketDiff

        when (a.bucket) {
            DueDateBucket.OVERDUE -> {
                // Oldest overdue first, then priority DESC, then id ASC
                compareValues(a.meta.dueDateMillis ?: Long.MAX_VALUE, b.meta.dueDateMillis ?: Long.MAX_VALUE)
                    .takeIf { it != 0 }
                    ?: compareValues(b.meta.priority, a.meta.priority).takeIf { it != 0 }
                    ?: compareValues(a.task.id, b.task.id)
            }

            DueDateBucket.TODAY -> {
                // Highest priority first, then due time ASC, then newest id DESC
                compareValues(b.meta.priority, a.meta.priority)
                    .takeIf { it != 0 }
                    ?: compareValues(a.meta.dueDateMillis ?: Long.MAX_VALUE, b.meta.dueDateMillis ?: Long.MAX_VALUE)
                        .takeIf { it != 0 }
                    ?: compareValues(b.task.id, a.task.id)
            }

            DueDateBucket.UPCOMING -> {
                // Chronological local calendar day ASC, then priority DESC, then due time ASC, then newest id DESC
                compareValues(a.localEpochDay ?: Long.MAX_VALUE, b.localEpochDay ?: Long.MAX_VALUE)
                    .takeIf { it != 0 }
                    ?: compareValues(b.meta.priority, a.meta.priority).takeIf { it != 0 }
                    ?: compareValues(a.meta.dueDateMillis ?: Long.MAX_VALUE, b.meta.dueDateMillis ?: Long.MAX_VALUE)
                        .takeIf { it != 0 }
                    ?: compareValues(b.task.id, a.task.id)
            }

            DueDateBucket.NONE -> {
                // Highest priority first, then newest id DESC
                compareValues(b.meta.priority, a.meta.priority)
                    .takeIf { it != 0 }
                    ?: compareValues(b.task.id, a.task.id)
            }
        }
    }
}
