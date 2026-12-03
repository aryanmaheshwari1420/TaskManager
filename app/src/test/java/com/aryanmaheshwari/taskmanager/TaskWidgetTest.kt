package com.aryanmaheshwari.taskmanager

import com.aryanmaheshwari.taskmanager.data.local.Task
import com.aryanmaheshwari.taskmanager.data.local.TaskPriority
import com.aryanmaheshwari.taskmanager.data.local.TaskSubtaskProgress
import com.aryanmaheshwari.taskmanager.utils.DueDateBucket
import com.aryanmaheshwari.taskmanager.widget.TaskWidgetDataMapper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

class TaskWidgetTest {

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

    @Test
    fun map_prioritizesOverdueThenTodayThenUpcomingThenUndatedWithDeterministicTieBreakers() {
        val tz = TimeZone.getTimeZone("Asia/Kolkata")
        val now = localMillis(2026, Calendar.DECEMBER, 3, 10, 0, 0, 0, tz)

        val tasks = listOf(
            Task(id = 1, title = "Undated Low Old", description = "", priority = TaskPriority.LOW),
            Task(id = 2, title = "Undated High", description = "", priority = TaskPriority.HIGH),
            Task(id = 3, title = "Undated Low New", description = "", priority = TaskPriority.LOW),
            Task(
                id = 4,
                title = "Upcoming Later",
                description = "",
                priority = TaskPriority.URGENT,
                dueDateMillis = localMillis(2026, Calendar.DECEMBER, 10, 0, 0, 0, 0, tz)
            ),
            Task(
                id = 5,
                title = "Tomorrow Low",
                description = "",
                priority = TaskPriority.LOW,
                dueDateMillis = localMillis(2026, Calendar.DECEMBER, 4, 9, 0, 0, 0, tz)
            ),
            Task(
                id = 6,
                title = "Tomorrow High",
                description = "",
                priority = TaskPriority.HIGH,
                dueDateMillis = localMillis(2026, Calendar.DECEMBER, 4, 17, 0, 0, 0, tz)
            ),
            Task(
                id = 7,
                title = "Today Medium",
                description = "",
                priority = TaskPriority.MEDIUM,
                dueDateMillis = localMillis(2026, Calendar.DECEMBER, 3, 9, 0, 0, 0, tz)
            ),
            Task(
                id = 8,
                title = "Today Urgent",
                description = "",
                priority = TaskPriority.URGENT,
                dueDateMillis = localMillis(2026, Calendar.DECEMBER, 3, 18, 0, 0, 0, tz)
            ),
            Task(
                id = 9,
                title = "Yesterday Overdue Urgent",
                description = "",
                priority = TaskPriority.URGENT,
                dueDateMillis = localMillis(2026, Calendar.DECEMBER, 2, 0, 0, 0, 0, tz)
            ),
            Task(
                id = 10,
                title = "Oldest Overdue Low",
                description = "",
                priority = TaskPriority.LOW,
                dueDateMillis = localMillis(2026, Calendar.NOVEMBER, 28, 0, 0, 0, 0, tz)
            )
        )

        val snapshot = TaskWidgetDataMapper.map(tasks, emptyList(), now, tz, Locale.US)

        assertEquals(10, snapshot.totalPendingCount)
        assertEquals(2, snapshot.overdueCount)
        assertEquals(2, snapshot.todayCount)
        assertEquals(3, snapshot.upcomingCount)
        assertEquals(0, snapshot.remainingCount)

        // Expected order:
        // OVERDUE: 10 (Nov 28, oldest) -> 9 (Dec 2)
        // TODAY: 8 (Urgent) -> 7 (Medium)
        // UPCOMING: 6 (Dec 4 High) -> 5 (Dec 4 Low) -> 4 (Dec 10 Urgent)
        // NONE: 2 (High) -> 3 (Low, newer id 3) -> 1 (Low, older id 1)
        assertEquals(listOf(10, 9, 8, 7, 6, 5, 4, 2, 3, 1), snapshot.rows.map { it.taskId })
        assertEquals(DueDateBucket.OVERDUE, snapshot.rows[0].dueDateBucket)
        assertEquals("5d overdue • Nov 28", snapshot.rows[0].dueBadgeText)
        assertEquals("Yesterday", snapshot.rows[1].dueBadgeText)
        assertEquals("Today", snapshot.rows[2].dueBadgeText)
        assertEquals("Tomorrow", snapshot.rows[4].dueBadgeText)
        assertEquals("Dec 10", snapshot.rows[6].dueBadgeText)
        assertNull(snapshot.rows[7].dueBadgeText)
    }

    @Test
    fun map_excludesCompletedTasksFromRowsAndAllCounts() {
        val tz = TimeZone.getTimeZone("Asia/Kolkata")
        val now = localMillis(2026, Calendar.DECEMBER, 3, 12, 0, 0, 0, tz)

        val tasks = listOf(
            Task(
                id = 1,
                title = "Done Overdue",
                description = "",
                priority = TaskPriority.URGENT,
                dueDateMillis = localMillis(2026, Calendar.DECEMBER, 1, 0, 0, 0, 0, tz),
                isCompleted = true,
                completedAt = now - 3_600_000L
            ),
            Task(
                id = 2,
                title = "Done Today",
                description = "",
                priority = TaskPriority.HIGH,
                dueDateMillis = localMillis(2026, Calendar.DECEMBER, 3, 0, 0, 0, 0, tz),
                isCompleted = true,
                completedAt = now - 1_800_000L
            ),
            Task(
                id = 3,
                title = "Done Upcoming",
                description = "",
                priority = TaskPriority.MEDIUM,
                dueDateMillis = localMillis(2026, Calendar.DECEMBER, 5, 0, 0, 0, 0, tz),
                isCompleted = true,
                completedAt = now - 900_000L
            ),
            Task(
                id = 4,
                title = "Active Today",
                description = "",
                priority = TaskPriority.MEDIUM,
                dueDateMillis = localMillis(2026, Calendar.DECEMBER, 3, 0, 0, 0, 0, tz),
                isCompleted = false
            )
        )

        val snapshot = TaskWidgetDataMapper.map(tasks, emptyList(), now, tz, Locale.US)

        assertEquals(1, snapshot.totalPendingCount)
        assertEquals(0, snapshot.overdueCount)
        assertEquals(1, snapshot.todayCount)
        assertEquals(0, snapshot.upcomingCount)
        assertEquals(listOf(4), snapshot.rows.map { it.taskId })
    }

    @Test
    fun map_enforces25ItemCapWhilePreservingFullPendingAndBucketCounts() {
        val tz = TimeZone.getTimeZone("UTC")
        val now = localMillis(2026, Calendar.DECEMBER, 3, 12, 0, 0, 0, tz)

        // 10 overdue + 10 today + 10 upcoming + 5 undated = 35 active tasks
        val tasks = buildList {
            for (i in 1..10) {
                add(
                    Task(
                        id = i,
                        title = "Overdue $i",
                        description = "",
                        priority = TaskPriority.HIGH,
                        dueDateMillis = localMillis(2026, Calendar.NOVEMBER, 20 + i, 0, 0, 0, 0, tz)
                    )
                )
            }
            for (i in 11..20) {
                add(
                    Task(
                        id = i,
                        title = "Today $i",
                        description = "",
                        priority = TaskPriority.MEDIUM,
                        dueDateMillis = localMillis(2026, Calendar.DECEMBER, 3, 0, 0, 0, 0, tz)
                    )
                )
            }
            for (i in 21..30) {
                add(
                    Task(
                        id = i,
                        title = "Upcoming $i",
                        description = "",
                        priority = TaskPriority.LOW,
                        dueDateMillis = localMillis(2026, Calendar.DECEMBER, 4 + (i - 21), 0, 0, 0, 0, tz)
                    )
                )
            }
            for (i in 31..35) {
                add(Task(id = i, title = "Undated $i", description = "", priority = TaskPriority.LOW))
            }
        }

        val snapshot = TaskWidgetDataMapper.map(tasks, emptyList(), now, tz, Locale.US)

        assertEquals(35, snapshot.totalPendingCount)
        assertEquals(10, snapshot.overdueCount)
        assertEquals(10, snapshot.todayCount)
        assertEquals(10, snapshot.upcomingCount)
        assertEquals(TaskWidgetDataMapper.MAX_WIDGET_ITEMS, snapshot.rows.size)
        assertEquals(10, snapshot.remainingCount)

        // All 10 overdue + all 10 today + first 5 upcoming must be included before the cap cuts off
        assertEquals(10, snapshot.rows.count { it.dueDateBucket == DueDateBucket.OVERDUE })
        assertEquals(10, snapshot.rows.count { it.dueDateBucket == DueDateBucket.TODAY })
        assertEquals(5, snapshot.rows.count { it.dueDateBucket == DueDateBucket.UPCOMING })
    }

    @Test
    fun map_mapsSubtaskProgressBadgesAndIgnoresZeroTotalEntries() {
        val tz = TimeZone.getTimeZone("Asia/Kolkata")
        val now = localMillis(2026, Calendar.DECEMBER, 3, 12, 0, 0, 0, tz)

        val tasks = listOf(
            Task(id = 1, title = "Partial Subtasks", description = "", priority = TaskPriority.HIGH),
            Task(id = 2, title = "All Subtasks Done", description = "", priority = TaskPriority.MEDIUM),
            Task(id = 3, title = "Zero Subtasks Row", description = "", priority = TaskPriority.LOW),
            Task(id = 4, title = "No Progress Entry", description = "", priority = TaskPriority.LOW)
        )
        val progress = listOf(
            TaskSubtaskProgress(taskId = 1, totalCount = 5, completedCount = 2),
            TaskSubtaskProgress(taskId = 2, totalCount = 3, completedCount = 3),
            TaskSubtaskProgress(taskId = 3, totalCount = 0, completedCount = 0),
            TaskSubtaskProgress(taskId = 999, totalCount = 4, completedCount = 1) // unrelated task
        )

        val snapshot = TaskWidgetDataMapper.map(tasks, progress, now, tz, Locale.US)
        val byId = snapshot.rows.associateBy { it.taskId }

        assertEquals("2/5", byId.getValue(1).subtaskProgressText)
        assertFalse(byId.getValue(1).isAllSubtasksCompleted)

        assertEquals("3/3", byId.getValue(2).subtaskProgressText)
        assertTrue(byId.getValue(2).isAllSubtasksCompleted)

        assertNull(byId.getValue(3).subtaskProgressText)
        assertFalse(byId.getValue(3).isAllSubtasksCompleted)

        assertNull(byId.getValue(4).subtaskProgressText)
        assertFalse(byId.getValue(4).isAllSubtasksCompleted)
    }

    @Test
    fun map_resolvesLegacyDescriptionMetadataAndPreservesRelativeDueLabels() {
        val tz = TimeZone.getTimeZone("Asia/Kolkata")
        val now = localMillis(2026, Calendar.DECEMBER, 3, 9, 0, 0, 0, tz)

        val legacyOverdue = Task(
            id = 1,
            title = "Legacy Overdue",
            description = "Pay rent\n\nPriority: HIGH\nCategory: Personal\nDue: Dec 01, 2026",
            priority = TaskPriority.LOW,
            dueDateMillis = null
        )
        val legacyToday = Task(
            id = 2,
            title = "Legacy Today",
            description = "Send invoice\n\nPriority: URGENT\nDue: Dec 03, 2026",
            priority = TaskPriority.LOW,
            dueDateMillis = null
        )
        val relativeLabelOnly = Task(
            id = 3,
            title = "Unanchored Relative",
            description = "Review deck\n\nPriority: MEDIUM\nDue: next week",
            priority = TaskPriority.LOW,
            dueDateMillis = null,
            dueDateLabel = "next week"
        )

        val snapshot = TaskWidgetDataMapper.map(
            listOf(relativeLabelOnly, legacyToday, legacyOverdue),
            emptyList(),
            now,
            tz,
            Locale.US
        )

        assertEquals(3, snapshot.totalPendingCount)
        assertEquals(1, snapshot.overdueCount)
        assertEquals(1, snapshot.todayCount)
        assertEquals(0, snapshot.upcomingCount)
        assertEquals(listOf(1, 2, 3), snapshot.rows.map { it.taskId })

        assertEquals(TaskPriority.HIGH, snapshot.rows[0].priority)
        assertEquals("2d overdue • Dec 1", snapshot.rows[0].dueBadgeText)
        assertEquals(TaskPriority.URGENT, snapshot.rows[1].priority)
        assertEquals("Today", snapshot.rows[1].dueBadgeText)
        assertEquals(DueDateBucket.NONE, snapshot.rows[2].dueDateBucket)
        assertEquals("next week", snapshot.rows[2].dueBadgeText)
    }

    @Test
    fun map_respectsLocalTimezoneDstAndEmptyInputWithoutMutatingSourceList() {
        val ny = TimeZone.getTimeZone("America/New_York")
        // Spring-forward 23-hour day (2026-03-08)
        val springNow = localMillis(2026, Calendar.MARCH, 8, 10, 0, 0, 0, ny)
        val todayEnd = localMillis(2026, Calendar.MARCH, 8, 23, 59, 59, 999, ny)
        val tomorrowStart = localMillis(2026, Calendar.MARCH, 9, 0, 0, 0, 0, ny)

        val source = mutableListOf(
            Task(id = 2, title = "Tomorrow", description = "", dueDateMillis = tomorrowStart),
            Task(id = 1, title = "Late Today", description = "", dueDateMillis = todayEnd)
        )
        val originalOrder = source.map { it.id }

        val snapshot = TaskWidgetDataMapper.map(source, emptyList(), springNow, ny, Locale.US)

        assertEquals(listOf(1, 2), snapshot.rows.map { it.taskId })
        assertEquals(1, snapshot.todayCount)
        assertEquals(1, snapshot.upcomingCount)
        assertEquals("Today", snapshot.rows[0].dueBadgeText)
        assertEquals("Tomorrow", snapshot.rows[1].dueBadgeText)
        assertEquals("Source list must never be mutated", originalOrder, source.map { it.id })

        val empty = TaskWidgetDataMapper.map(emptyList(), emptyList(), springNow, ny, Locale.US)
        assertEquals(0, empty.totalPendingCount)
        assertEquals(0, empty.remainingCount)
        assertTrue(empty.rows.isEmpty())
    }
}
