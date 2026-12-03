package com.aryanmaheshwari.taskmanager

import com.aryanmaheshwari.taskmanager.data.local.TaskPriority
import com.aryanmaheshwari.taskmanager.utils.DueDateBucket
import com.aryanmaheshwari.taskmanager.widget.TaskWidgetDataMapper
import com.aryanmaheshwari.taskmanager.widget.TaskWidgetRenderPlanner
import com.aryanmaheshwari.taskmanager.widget.TaskWidgetRow
import com.aryanmaheshwari.taskmanager.widget.TaskWidgetSnapshot
import com.aryanmaheshwari.taskmanager.widget.WidgetBoundsDp
import com.aryanmaheshwari.taskmanager.widget.WidgetNavigation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskWidgetRenderingTest {

    private fun sampleRow(
        id: Int,
        priority: Int = TaskPriority.MEDIUM,
        bucket: DueDateBucket = DueDateBucket.TODAY,
        dueBadge: String? = "Today",
        subtask: String? = null
    ) = TaskWidgetRow(
        taskId = id,
        title = "Task $id",
        priority = priority,
        dueDateBucket = bucket,
        dueBadgeText = dueBadge,
        subtaskProgressText = subtask,
        isAllSubtasksCompleted = false
    )

    @Test
    fun renderPlanner_emptySnapshotProducesEmptyStateWithoutFooter() {
        val emptySnapshot = TaskWidgetSnapshot(
            totalPendingCount = 0,
            overdueCount = 0,
            todayCount = 0,
            upcomingCount = 0,
            rows = emptyList(),
            remainingCount = 0
        )

        val plan = TaskWidgetRenderPlanner.plan(
            snapshot = emptySnapshot,
            bounds = WidgetBoundsDp(minWidthDp = 280, minHeightDp = 200)
        )

        assertTrue(plan.showEmptyState)
        assertEquals("All caught up", plan.summaryText)
        assertFalse(plan.isUrgentSummary)
        assertTrue(plan.displayedRows.isEmpty())
        assertEquals(0, plan.overflowCount)
        assertNull(plan.overflowFooterText)
    }

    @Test
    fun renderPlanner_formatsHeaderSummaryForNormalAndCompactWidthsAndPreservesRowData() {
        val rows = listOf(
            sampleRow(1, TaskPriority.URGENT, DueDateBucket.OVERDUE, "2d overdue • Dec 1", "1/3"),
            sampleRow(2, TaskPriority.HIGH, DueDateBucket.TODAY, "Today", "2/2")
        )
        val snapshot = TaskWidgetSnapshot(
            totalPendingCount = 2,
            overdueCount = 1,
            todayCount = 1,
            upcomingCount = 0,
            rows = rows,
            remainingCount = 0
        )

        val normalPlan = TaskWidgetRenderPlanner.plan(
            snapshot,
            WidgetBoundsDp(minWidthDp = 280, minHeightDp = 200)
        )
        assertFalse(normalPlan.showEmptyState)
        assertTrue(normalPlan.isUrgentSummary)
        assertEquals("2 pending • 1 overdue • 1 today", normalPlan.summaryText)
        assertEquals(2, normalPlan.displayedRows.size)
        assertEquals("1/3", normalPlan.displayedRows[0].subtaskProgressText)
        assertEquals("2d overdue • Dec 1", normalPlan.displayedRows[0].dueBadgeText)
        assertNull(normalPlan.overflowFooterText)

        // Narrow widget compacts summary so it never crowds Quick Add button
        val narrowPlan = TaskWidgetRenderPlanner.plan(
            snapshot,
            WidgetBoundsDp(minWidthDp = 180, minHeightDp = 200)
        )
        assertEquals("2 pending • 1 overdue", narrowPlan.summaryText)
    }

    @Test
    fun renderPlanner_neverClipsPartialRowsAndCalculatesExactOverflowFooter() {
        // Overhead = 20dp padding + 42dp header = 62dp; each row = 46dp; footer = 24dp
        // At 154dp: listBudget = 92dp -> fits EXACTLY 2 rows without footer (92 / 46 = 2)
        val exactTwoSnapshot = TaskWidgetSnapshot(
            totalPendingCount = 2,
            overdueCount = 0,
            todayCount = 2,
            upcomingCount = 0,
            rows = listOf(sampleRow(1), sampleRow(2)),
            remainingCount = 0
        )
        val exactFit = TaskWidgetRenderPlanner.plan(
            exactTwoSnapshot,
            WidgetBoundsDp(minWidthDp = 260, minHeightDp = 154)
        )
        assertEquals(2, exactFit.displayedRows.size)
        assertEquals(0, exactFit.overflowCount)
        assertNull(exactFit.overflowFooterText)

        // With 3 tasks at 154dp: footer reserves 24dp -> remaining 68dp -> 1 full row (46dp <= 68dp), +2 more tasks
        val threeSnapshot = TaskWidgetSnapshot(
            totalPendingCount = 3,
            overdueCount = 0,
            todayCount = 3,
            upcomingCount = 0,
            rows = listOf(sampleRow(1), sampleRow(2), sampleRow(3)),
            remainingCount = 0
        )
        val overflowTwo = TaskWidgetRenderPlanner.plan(
            threeSnapshot,
            WidgetBoundsDp(minWidthDp = 260, minHeightDp = 154)
        )
        assertEquals(1, overflowTwo.displayedRows.size)
        assertEquals(2, overflowTwo.overflowCount)
        assertEquals("+2 more tasks", overflowTwo.overflowFooterText)

        // Singular overflow text ("+1 more task"): at 178dp -> budget=116dp -> with footer=92dp -> 2 rows, 1 overflow
        val singularOverflow = TaskWidgetRenderPlanner.plan(
            threeSnapshot,
            WidgetBoundsDp(minWidthDp = 260, minHeightDp = 178)
        )
        assertEquals(2, singularOverflow.displayedRows.size)
        assertEquals(1, singularOverflow.overflowCount)
        assertEquals("+1 more task", singularOverflow.overflowFooterText)
    }

    @Test
    fun renderPlanner_respectsMax25ItemsEvenOnExtraTallDisplays() {
        val cappedRows = (1..TaskWidgetDataMapper.MAX_WIDGET_ITEMS).map { sampleRow(it) }
        val snapshot = TaskWidgetSnapshot(
            totalPendingCount = 35,
            overdueCount = 5,
            todayCount = 10,
            upcomingCount = 15,
            rows = cappedRows,
            remainingCount = 10
        )

        val giantPlan = TaskWidgetRenderPlanner.plan(
            snapshot,
            WidgetBoundsDp(minWidthDp = 400, minHeightDp = 2500)
        )

        assertEquals(TaskWidgetDataMapper.MAX_WIDGET_ITEMS, giantPlan.displayedRows.size)
        assertEquals(10, giantPlan.overflowCount)
        assertEquals("+10 more tasks", giantPlan.overflowFooterText)
    }

    @Test
    fun renderPlanner_independentlySizesMultipleWidgetInstancesFromSameSnapshot() {
        val rows = (1..12).map { sampleRow(it) }
        val sharedSnapshot = TaskWidgetSnapshot(
            totalPendingCount = 12,
            overdueCount = 2,
            todayCount = 4,
            upcomingCount = 6,
            rows = rows,
            remainingCount = 0
        )

        val smallInstance = TaskWidgetRenderPlanner.plan(
            sharedSnapshot,
            WidgetBoundsDp(minWidthDp = 180, minHeightDp = 136) // 136 - 62 - 24 = 50dp -> 1 row
        )
        val mediumInstance = TaskWidgetRenderPlanner.plan(
            sharedSnapshot,
            WidgetBoundsDp(minWidthDp = 260, minHeightDp = 224) // 224 - 62 - 24 = 138dp -> 3 rows
        )
        val largeInstance = TaskWidgetRenderPlanner.plan(
            sharedSnapshot,
            WidgetBoundsDp(minWidthDp = 320, minHeightDp = 362) // 362 - 62 - 24 = 276dp -> 6 rows
        )

        assertEquals(1, smallInstance.displayedRows.size)
        assertEquals(11, smallInstance.overflowCount)
        assertEquals("12 pending • 2 overdue", smallInstance.summaryText)

        assertEquals(3, mediumInstance.displayedRows.size)
        assertEquals(9, mediumInstance.overflowCount)
        assertEquals("12 pending • 2 overdue • 4 today", mediumInstance.summaryText)

        assertEquals(6, largeInstance.displayedRows.size)
        assertEquals(6, largeInstance.overflowCount)

        // Invariant across all widget instances: displayed + overflow == totalPendingCount
        listOf(smallInstance, mediumInstance, largeInstance).forEach { plan ->
            assertEquals(sharedSnapshot.totalPendingCount, plan.displayedRows.size + plan.overflowCount)
        }
    }

    @Test
    fun renderPlanner_filtersInvalidTaskIdsGracefully() {
        val snapshotWithInvalid = TaskWidgetSnapshot(
            totalPendingCount = 2,
            overdueCount = 0,
            todayCount = 2,
            upcomingCount = 0,
            rows = listOf(sampleRow(0), sampleRow(-5)),
            remainingCount = 0
        )

        val plan = TaskWidgetRenderPlanner.plan(
            snapshotWithInvalid,
            WidgetBoundsDp(minWidthDp = 260, minHeightDp = 200)
        )
        assertTrue(plan.showEmptyState)
        assertTrue(plan.displayedRows.isEmpty())
    }

    @Test
    fun pendingIntentIdentity_isUniqueAcrossWidgetInstancesTasksAndActions() {
        val widgetA = 101
        val widgetB = 102

        val openA1 = WidgetNavigation.requestCodeForWidgetAction(widgetA, WidgetNavigation.ACTION_CODE_OPEN_TASK, 10)
        val completeA1 = WidgetNavigation.requestCodeForWidgetAction(widgetA, WidgetNavigation.ACTION_CODE_COMPLETE_TASK, 10)
        val openA2 = WidgetNavigation.requestCodeForWidgetAction(widgetA, WidgetNavigation.ACTION_CODE_OPEN_TASK, 11)
        val openB1 = WidgetNavigation.requestCodeForWidgetAction(widgetB, WidgetNavigation.ACTION_CODE_OPEN_TASK, 10)
        val quickAddA = WidgetNavigation.requestCodeForWidgetAction(widgetA, WidgetNavigation.ACTION_CODE_QUICK_ADD)
        val quickAddB = WidgetNavigation.requestCodeForWidgetAction(widgetB, WidgetNavigation.ACTION_CODE_QUICK_ADD)
        val footerA = WidgetNavigation.requestCodeForWidgetAction(widgetA, WidgetNavigation.ACTION_CODE_MORE_FOOTER)

        val requestCodes = setOf(openA1, completeA1, openA2, openB1, quickAddA, quickAddB, footerA)
        assertEquals("All PendingIntent request codes must be distinct", 7, requestCodes.size)

        val uriOpenA1 = WidgetNavigation.uriForWidgetAction(widgetA, "open_task", 10)
        val uriCompleteA1 = WidgetNavigation.uriForWidgetAction(widgetA, "complete_task", 10)
        val uriOpenA2 = WidgetNavigation.uriForWidgetAction(widgetA, "open_task", 11)
        val uriOpenB1 = WidgetNavigation.uriForWidgetAction(widgetB, "open_task", 10)

        assertNotEquals(uriOpenA1, uriCompleteA1)
        assertNotEquals(uriOpenA1, uriOpenA2)
        assertNotEquals(uriOpenA1, uriOpenB1)
    }
}
