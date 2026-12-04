package com.aryanmaheshwari.taskmanager

import android.os.Build
import com.aryanmaheshwari.taskmanager.data.local.TaskPriority
import com.aryanmaheshwari.taskmanager.utils.DueDateBucket
import com.aryanmaheshwari.taskmanager.widget.DynamicTextColorMode
import com.aryanmaheshwari.taskmanager.widget.TaskWidgetDataMapper
import com.aryanmaheshwari.taskmanager.widget.TaskWidgetRenderPlanner
import com.aryanmaheshwari.taskmanager.widget.TaskWidgetRow
import com.aryanmaheshwari.taskmanager.widget.TaskWidgetSnapshot
import com.aryanmaheshwari.taskmanager.widget.TaskWidgetStyleResolver
import com.aryanmaheshwari.taskmanager.widget.WidgetBoundsDp
import com.aryanmaheshwari.taskmanager.widget.WidgetLayoutMode
import com.aryanmaheshwari.taskmanager.widget.WidgetNavigation
import com.aryanmaheshwari.taskmanager.widget.WidgetSizeDp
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
        subtask: String? = null,
        allSubtasksDone: Boolean = false
    ) = TaskWidgetRow(
        taskId = id,
        title = "Task $id",
        priority = priority,
        dueDateBucket = bucket,
        dueBadgeText = dueBadge,
        subtaskProgressText = subtask,
        isAllSubtasksCompleted = allSubtasksDone
    )

    @Test
    fun renderPlanner_emptySnapshotProducesEmptyStateWithoutFooterForStandardAndCompactHeights() {
        val emptySnapshot = TaskWidgetSnapshot(
            totalPendingCount = 0,
            overdueCount = 0,
            todayCount = 0,
            upcomingCount = 0,
            rows = emptyList(),
            remainingCount = 0
        )

        val standardPlan = TaskWidgetRenderPlanner.plan(
            snapshot = emptySnapshot,
            bounds = WidgetBoundsDp(minWidthDp = 280, minHeightDp = 200)
        )
        assertTrue(standardPlan.showEmptyState)
        assertEquals(WidgetLayoutMode.STANDARD, standardPlan.layoutMode)
        assertFalse(standardPlan.isCompactWidth)
        assertEquals("All caught up", standardPlan.summaryText)
        assertFalse(standardPlan.isUrgentSummary)
        assertTrue(standardPlan.displayedRows.isEmpty())
        assertEquals(0, standardPlan.overflowCount)
        assertNull(standardPlan.overflowFooterText)

        // Compact minResizeHeight (110dp) selects compact horizontal empty state to prevent clipping
        val compactPlan = TaskWidgetRenderPlanner.planForSize(
            snapshot = emptySnapshot,
            size = WidgetSizeDp(widthDp = 180, heightDp = 110)
        )
        assertTrue(compactPlan.showEmptyState)
        assertEquals(WidgetLayoutMode.COMPACT, compactPlan.layoutMode)
        assertTrue(compactPlan.isCompactWidth)
        assertEquals("All caught up", compactPlan.summaryText)
        assertNull(compactPlan.overflowFooterText)
    }

    @Test
    fun renderPlanner_formatsHeaderSummaryAndCompactsOverdueMetadataOnNarrowWidth() {
        val rows = listOf(
            sampleRow(1, TaskPriority.URGENT, DueDateBucket.OVERDUE, "2d overdue • Dec 1", "1/3"),
            sampleRow(2, TaskPriority.HIGH, DueDateBucket.TODAY, "Today", "2/2", allSubtasksDone = true)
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
        assertFalse(normalPlan.isCompactWidth)
        assertTrue(normalPlan.isUrgentSummary)
        assertEquals("2 pending • 1 overdue • 1 today", normalPlan.summaryText)
        assertEquals(2, normalPlan.displayedRows.size)
        assertEquals("1/3", normalPlan.displayedRows[0].subtaskProgressText)
        assertEquals("2d overdue • Dec 1", normalPlan.displayedRows[0].dueBadgeText)
        assertNull(normalPlan.overflowFooterText)

        // Narrow widget (<220dp) compacts header summary AND verbose overdue badge while preserving subtask badge
        val narrowPlan = TaskWidgetRenderPlanner.plan(
            snapshot,
            WidgetBoundsDp(minWidthDp = 180, minHeightDp = 200)
        )
        assertTrue(narrowPlan.isCompactWidth)
        assertEquals("2 pending • 1 overdue", narrowPlan.summaryText)
        assertEquals("2d overdue", narrowPlan.displayedRows[0].dueBadgeText)
        assertEquals("1/3", narrowPlan.displayedRows[0].subtaskProgressText)
        assertEquals("Today", narrowPlan.displayedRows[1].dueBadgeText)
        assertEquals("2/2", narrowPlan.displayedRows[1].subtaskProgressText)
    }

    @Test
    fun renderPlanner_neverClipsPartialRowsAndCalculatesExactOverflowFooter() {
        // Standard metrics: 20dp padding + 50dp header = 70dp; row pitch = 54dp; footer = 30dp
        // At 178dp: listBudget = 108dp -> fits EXACTLY 2 rows without footer (108 / 54 = 2)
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
            WidgetBoundsDp(minWidthDp = 260, minHeightDp = 178)
        )
        assertEquals(WidgetLayoutMode.STANDARD, exactFit.layoutMode)
        assertEquals(2, exactFit.displayedRows.size)
        assertEquals(0, exactFit.overflowCount)
        assertNull(exactFit.overflowFooterText)

        // With 3 tasks at 178dp: footer reserves 30dp -> remaining 78dp -> 1 full row (54dp <= 78dp), +2 more tasks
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
            WidgetBoundsDp(minWidthDp = 260, minHeightDp = 178)
        )
        assertEquals(1, overflowTwo.displayedRows.size)
        assertEquals(2, overflowTwo.overflowCount)
        assertEquals("+2 more tasks", overflowTwo.overflowFooterText)

        // Singular overflow text ("+1 more task"): at 208dp -> budget=138dp -> with footer=108dp -> 2 rows, 1 overflow
        val singularOverflow = TaskWidgetRenderPlanner.plan(
            threeSnapshot,
            WidgetBoundsDp(minWidthDp = 260, minHeightDp = 208)
        )
        assertEquals(2, singularOverflow.displayedRows.size)
        assertEquals(1, singularOverflow.overflowCount)
        assertEquals("+1 more task", singularOverflow.overflowFooterText)
    }

    @Test
    fun renderPlanner_minResizeHeightShowsCompleteRowAcrossTaskCountsAndNeverForcesPartialRow() {
        // Compact metrics (<156dp): 12dp padding + 40dp header = 52dp; row pitch = 46dp; footer = 24dp
        val oneTask = TaskWidgetSnapshot(
            totalPendingCount = 1,
            overdueCount = 0,
            todayCount = 1,
            upcomingCount = 0,
            rows = listOf(sampleRow(1)),
            remainingCount = 0
        )
        val fiveTasks = TaskWidgetSnapshot(
            totalPendingCount = 5,
            overdueCount = 2,
            todayCount = 2,
            upcomingCount = 1,
            rows = (1..5).map { sampleRow(it) },
            remainingCount = 0
        )

        // At minResizeHeight (110dp): budget = 58dp -> 1 full row (46dp) fits cleanly even with 5 tasks!
        val minHeightOne = TaskWidgetRenderPlanner.planForSize(oneTask, WidgetSizeDp(180, 110))
        assertEquals(WidgetLayoutMode.COMPACT, minHeightOne.layoutMode)
        assertEquals(1, minHeightOne.displayedRows.size)
        assertEquals(0, minHeightOne.overflowCount)
        assertNull(minHeightOne.overflowFooterText)

        val minHeightFive = TaskWidgetRenderPlanner.planForSize(fiveTasks, WidgetSizeDp(180, 110))
        assertEquals(WidgetLayoutMode.COMPACT, minHeightFive.layoutMode)
        assertEquals(1, minHeightFive.displayedRows.size)
        assertEquals(4, minHeightFive.overflowCount)
        assertNull("Footer must not crowd out the only task row at 110dp", minHeightFive.overflowFooterText)
        assertEquals("5 pending • 2 overdue", minHeightFive.summaryText)

        // At 122dp: budget = 70dp -> 1 full row (46dp) + compact footer (24dp) = 70dp exact fit
        val compactWithFooter = TaskWidgetRenderPlanner.planForSize(fiveTasks, WidgetSizeDp(240, 122))
        assertEquals(WidgetLayoutMode.COMPACT, compactWithFooter.layoutMode)
        assertEquals(1, compactWithFooter.displayedRows.size)
        assertEquals(4, compactWithFooter.overflowCount)
        assertEquals("+4 more tasks", compactWithFooter.overflowFooterText)

        // At ultra-tiny unsupported height (80dp -> budget 28dp < 46dp): NEVER force a partial clipped row
        val ultraTiny = TaskWidgetRenderPlanner.planForSize(fiveTasks, WidgetSizeDp(180, 80))
        assertTrue(ultraTiny.displayedRows.isEmpty())
        assertEquals(5, ultraTiny.overflowCount)
        assertEquals("+5 more tasks", ultraTiny.overflowFooterText)
    }

    @Test
    fun renderPlanner_resolvesPortraitLandscapeAndExplicitSizesResponsively() {
        val rows = (1..10).map { sampleRow(it) }
        val snapshot = TaskWidgetSnapshot(
            totalPendingCount = 10,
            overdueCount = 1,
            todayCount = 3,
            upcomingCount = 6,
            rows = rows,
            remainingCount = 0
        )

        // Typical phone launcher bounds: portrait is taller (maxHeight=280, minWidth=240),
        // landscape is shorter & wider (minHeight=136, maxWidth=340)
        val bounds = WidgetBoundsDp(
            minWidthDp = 240,
            maxWidthDp = 340,
            minHeightDp = 136,
            maxHeightDp = 280
        )
        val portraitSize = TaskWidgetRenderPlanner.resolvePortraitSizeDp(bounds)
        val landscapeSize = TaskWidgetRenderPlanner.resolveLandscapeSizeDp(bounds)
        assertEquals(WidgetSizeDp(240, 280), portraitSize)
        assertEquals(WidgetSizeDp(340, 136), landscapeSize)

        val portraitPlan = TaskWidgetRenderPlanner.planForSize(snapshot, portraitSize)
        val landscapePlan = TaskWidgetRenderPlanner.planForSize(snapshot, landscapeSize)

        // Portrait uses full 280dp height (280 - 70 - 30 = 180 -> 3 standard rows + footer)
        assertEquals(WidgetLayoutMode.STANDARD, portraitPlan.layoutMode)
        assertEquals(3, portraitPlan.displayedRows.size)
        assertEquals(7, portraitPlan.overflowCount)

        // Landscape uses 136dp compact height (136 - 52 - 24 = 60 -> 1 compact row + footer)
        assertEquals(WidgetLayoutMode.COMPACT, landscapePlan.layoutMode)
        assertEquals(1, landscapePlan.displayedRows.size)
        assertEquals(9, landscapePlan.overflowCount)

        // Explicit sizes filtering ignores invalid <=0 entries (OPTION_APPWIDGET_SIZES safeguard)
        val validExplicit = TaskWidgetRenderPlanner.filterValidExplicitSizes(
            listOf(
                WidgetSizeDp(0, 200),
                WidgetSizeDp(250, -10),
                WidgetSizeDp(180, 110),
                WidgetSizeDp(320, 316)
            )
        )
        assertEquals(listOf(WidgetSizeDp(180, 110), WidgetSizeDp(320, 316)), validExplicit)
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
            WidgetBoundsDp(minWidthDp = 180, minHeightDp = 136) // Compact: 136 - 52 - 24 = 60dp -> 1 row
        )
        val mediumInstance = TaskWidgetRenderPlanner.plan(
            sharedSnapshot,
            WidgetBoundsDp(minWidthDp = 260, minHeightDp = 262) // Standard: 262 - 70 - 30 = 162dp -> 3 rows
        )
        val largeInstance = TaskWidgetRenderPlanner.plan(
            sharedSnapshot,
            WidgetBoundsDp(minWidthDp = 320, minHeightDp = 424) // Standard: 424 - 70 - 30 = 324dp -> 6 rows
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
    fun styleResolver_mapsAllFourPrioritiesToDistinctDrawables() {
        val low = TaskWidgetStyleResolver.priorityBarDrawable(TaskPriority.LOW)
        val medium = TaskWidgetStyleResolver.priorityBarDrawable(TaskPriority.MEDIUM)
        val high = TaskWidgetStyleResolver.priorityBarDrawable(TaskPriority.HIGH)
        val urgent = TaskWidgetStyleResolver.priorityBarDrawable(TaskPriority.URGENT)

        assertEquals(R.drawable.bg_widget_priority_low, low)
        assertEquals(R.drawable.bg_widget_priority_medium, medium)
        assertEquals(R.drawable.bg_widget_priority_high, high)
        assertEquals(R.drawable.bg_widget_priority_urgent, urgent)
        assertEquals(
            "All 4 priority levels must map to distinct priority bar drawables",
            4,
            setOf(low, medium, high, urgent).size
        )
    }

    @Test
    fun styleResolver_selectsWidgetThemeTokensAndApiGuardedDynamicTextColorMode() {
        // Dedicated widget-specific high-contrast tokens (never mutating main app tokens)
        assertEquals(R.color.widget_overdue_text, TaskWidgetStyleResolver.summaryTextColor(isUrgentSummary = true))
        assertEquals(R.color.widget_text_secondary, TaskWidgetStyleResolver.summaryTextColor(isUrgentSummary = false))

        val overdueStyle = TaskWidgetStyleResolver.dueBadgeStyle(DueDateBucket.OVERDUE)
        assertEquals(R.color.widget_overdue_text, overdueStyle.textColorRes)
        assertEquals(R.drawable.bg_widget_badge_overdue, overdueStyle.backgroundDrawableRes)

        val todayStyle = TaskWidgetStyleResolver.dueBadgeStyle(DueDateBucket.TODAY)
        assertEquals(R.color.widget_due_today_text, todayStyle.textColorRes)
        assertEquals(R.drawable.bg_widget_badge_today, todayStyle.backgroundDrawableRes)

        val upcomingStyle = TaskWidgetStyleResolver.dueBadgeStyle(DueDateBucket.UPCOMING)
        assertEquals(R.color.widget_due_upcoming_text, upcomingStyle.textColorRes)
        assertEquals(R.drawable.bg_widget_badge_upcoming, upcomingStyle.backgroundDrawableRes)

        val partialSubtask = TaskWidgetStyleResolver.subtaskBadgeStyle(isAllCompleted = false)
        assertEquals(R.color.widget_subtask_text, partialSubtask.textColorRes)
        assertEquals(R.drawable.bg_widget_badge_subtask, partialSubtask.backgroundDrawableRes)

        val doneSubtask = TaskWidgetStyleResolver.subtaskBadgeStyle(isAllCompleted = true)
        assertEquals(R.color.widget_subtask_done_text, doneSubtask.textColorRes)
        assertEquals(R.drawable.bg_widget_badge_subtask_done, doneSubtask.backgroundDrawableRes)

        // API 31+ uses night-aware @ColorRes binding; API 24-30 falls back to resolved @ColorInt
        var nightAwareCalled = false
        var legacyCalled = false
        var capturedColorRes = 0
        var capturedColorInt = 0

        val api31Mode = TaskWidgetStyleResolver.applyDynamicTextColor(
            sdkInt = Build.VERSION_CODES.S,
            viewId = 100,
            colorRes = R.color.widget_due_today_text,
            applyNightAwareColorRes = { _, res ->
                nightAwareCalled = true
                capturedColorRes = res
            },
            applyLegacyColorInt = { _, _ -> legacyCalled = true },
            resolveLegacyColorInt = { 0xFF0F766E.toInt() }
        )
        assertEquals(DynamicTextColorMode.NIGHT_AWARE_RESOURCE, api31Mode)
        assertTrue(nightAwareCalled)
        assertFalse(legacyCalled)
        assertEquals(R.color.widget_due_today_text, capturedColorRes)

        nightAwareCalled = false
        legacyCalled = false
        val api30Mode = TaskWidgetStyleResolver.applyDynamicTextColor(
            sdkInt = Build.VERSION_CODES.R,
            viewId = 100,
            colorRes = R.color.widget_due_today_text,
            applyNightAwareColorRes = { _, _ -> nightAwareCalled = true },
            applyLegacyColorInt = { _, colorInt ->
                legacyCalled = true
                capturedColorInt = colorInt
            },
            resolveLegacyColorInt = { 0xFF0F766E.toInt() }
        )
        assertEquals(DynamicTextColorMode.LEGACY_RESOLVED_INT, api30Mode)
        assertFalse(nightAwareCalled)
        assertTrue(legacyCalled)
        assertEquals(0xFF0F766E.toInt(), capturedColorInt)
    }

    @Test
    fun styleResolver_formatsPerTaskCheckboxAndBodyAccessibilityDescriptions() {
        assertEquals("Complete Buy milk", TaskWidgetStyleResolver.formatCompleteCheckboxDescription("Buy milk"))
        assertEquals("Complete task", TaskWidgetStyleResolver.formatCompleteCheckboxDescription("   "))

        val row = sampleRow(
            id = 7,
            priority = TaskPriority.URGENT,
            bucket = DueDateBucket.TODAY,
            dueBadge = "Today",
            subtask = "2/3"
        )
        assertEquals(
            "Task 7, Urgent priority, Due Today, 2/3 subtasks",
            TaskWidgetStyleResolver.formatTaskBodyDescription(row)
        )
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
