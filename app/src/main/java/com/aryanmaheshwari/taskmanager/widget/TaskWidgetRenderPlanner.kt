package com.aryanmaheshwari.taskmanager.widget

/**
 * Dimensions reported by [android.appwidget.AppWidgetManager.getAppWidgetOptions] for a single
 * home screen widget instance (in dp).
 */
data class WidgetBoundsDp(
    val minWidthDp: Int = 0,
    val maxWidthDp: Int = 0,
    val minHeightDp: Int = 0,
    val maxHeightDp: Int = 0
)

/**
 * Pure render plan describing exactly what a single widget instance should display for its
 * current dimensions without partially clipping any task row.
 */
data class WidgetRenderPlan(
    val summaryText: String,
    val isUrgentSummary: Boolean,
    val displayedRows: List<TaskWidgetRow>,
    val showEmptyState: Boolean,
    val overflowCount: Int,
    val overflowFooterText: String?
)

/**
 * Pure Kotlin responsive layout planner for [TaskWidgetProvider].
 *
 * All constants mirror the exact dp dimensions declared in `widget_task_list.xml` and
 * `widget_task_row.xml` so every rendered row fits cleanly within the guaranteed vertical height.
 */
object TaskWidgetRenderPlanner {

    const val PADDING_VERTICAL_DP = 20        // 10dp top + 10dp bottom
    const val HEADER_TOTAL_DP = 42            // 36dp header + 6dp bottom margin
    const val ROW_PITCH_DP = 46               // 42dp row card + 4dp bottom spacing
    const val FOOTER_TOTAL_DP = 24            // 22dp footer + 2dp top margin
    const val DEFAULT_HEIGHT_DP = 180         // Safe medium fallback when launcher reports 0
    const val COMPACT_WIDTH_THRESHOLD_DP = 220
    const val MAX_RENDERABLE_ROWS = TaskWidgetDataMapper.MAX_WIDGET_ITEMS

    /**
     * Resolves the conservative safe vertical height for a widget instance.
     * Prefers [WidgetBoundsDp.minHeightDp] (portrait/compact bound) so rows are never clipped
     * when the launcher renders at minimum height; falls back to [WidgetBoundsDp.maxHeightDp]
     * or [DEFAULT_HEIGHT_DP] when unreported.
     */
    fun resolveSafeHeightDp(bounds: WidgetBoundsDp): Int = when {
        bounds.minHeightDp > 0 -> bounds.minHeightDp
        bounds.maxHeightDp > 0 -> bounds.maxHeightDp
        else -> DEFAULT_HEIGHT_DP
    }

    /**
     * Returns the exact number of complete rows (0..[MAX_RENDERABLE_ROWS]) that fit in [availableDp]
     * without partial clipping.
     */
    fun maxCompleteRowsForHeight(availableDp: Int): Int {
        if (availableDp < ROW_PITCH_DP) return 0
        return (availableDp / ROW_PITCH_DP).coerceAtMost(MAX_RENDERABLE_ROWS)
    }

    /**
     * Formats the header summary line ("All caught up", "5 pending • 2 overdue • 1 today", etc.).
     * Automatically compacts the suffix on narrow widgets to prevent clipping next to Quick Add.
     */
    fun formatSummary(snapshot: TaskWidgetSnapshot, isCompactWidth: Boolean): String {
        if (snapshot.totalPendingCount <= 0) return "All caught up"

        val base = "${snapshot.totalPendingCount} pending"
        return when {
            snapshot.overdueCount > 0 && snapshot.todayCount > 0 && !isCompactWidth ->
                "$base • ${snapshot.overdueCount} overdue • ${snapshot.todayCount} today"
            snapshot.overdueCount > 0 ->
                "$base • ${snapshot.overdueCount} overdue"
            snapshot.todayCount > 0 ->
                "$base • ${snapshot.todayCount} due today"
            else -> base
        }
    }

    fun formatOverflowFooter(overflowCount: Int): String? = when {
        overflowCount <= 0 -> null
        overflowCount == 1 -> "+1 more task"
        else -> "+$overflowCount more tasks"
    }

    /**
     * Computes the exact display plan for a single widget instance's [bounds].
     */
    fun plan(
        snapshot: TaskWidgetSnapshot,
        bounds: WidgetBoundsDp
    ): WidgetRenderPlan {
        val safeWidthDp = when {
            bounds.minWidthDp > 0 -> bounds.minWidthDp
            bounds.maxWidthDp > 0 -> bounds.maxWidthDp
            else -> 250
        }
        val isCompactWidth = safeWidthDp < COMPACT_WIDTH_THRESHOLD_DP
        val summary = formatSummary(snapshot, isCompactWidth)
        val isUrgentSummary = snapshot.overdueCount > 0

        // Filter out any defensive invalid task IDs before rendering
        val validRows = snapshot.rows.filter { it.taskId > 0 }
        val totalPending = snapshot.totalPendingCount.coerceAtLeast(validRows.size)

        if (totalPending == 0 || validRows.isEmpty()) {
            return WidgetRenderPlan(
                summaryText = if (totalPending == 0) "All caught up" else summary,
                isUrgentSummary = false,
                displayedRows = emptyList(),
                showEmptyState = true,
                overflowCount = 0,
                overflowFooterText = null
            )
        }

        val safeHeightDp = resolveSafeHeightDp(bounds)
        val listBudgetDp = (safeHeightDp - PADDING_VERTICAL_DP - HEADER_TOTAL_DP).coerceAtLeast(0)
        val capacityNoFooter = maxCompleteRowsForHeight(listBudgetDp)

        val fitsAllWithoutFooter = snapshot.remainingCount == 0 && totalPending <= capacityNoFooter
        val displayedRows: List<TaskWidgetRow>
        val overflowCount: Int

        if (fitsAllWithoutFooter) {
            displayedRows = validRows.take(capacityNoFooter)
            overflowCount = 0
        } else {
            val budgetWithFooter = (listBudgetDp - FOOTER_TOTAL_DP).coerceAtLeast(0)
            val capacityWithFooter = maxCompleteRowsForHeight(budgetWithFooter)
            displayedRows = validRows.take(capacityWithFooter)
            overflowCount = (totalPending - displayedRows.size).coerceAtLeast(0)
        }

        return WidgetRenderPlan(
            summaryText = summary,
            isUrgentSummary = isUrgentSummary,
            displayedRows = displayedRows,
            showEmptyState = false,
            overflowCount = overflowCount,
            overflowFooterText = formatOverflowFooter(overflowCount)
        )
    }
}
