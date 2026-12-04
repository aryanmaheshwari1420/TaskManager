package com.aryanmaheshwari.taskmanager.widget

import com.aryanmaheshwari.taskmanager.utils.DueDateBucket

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
 * Concrete width and height (in dp) for a single rendered widget layout variant.
 */
data class WidgetSizeDp(
    val widthDp: Int,
    val heightDp: Int
)

/**
 * Vertical density tier chosen for a widget instance based on its guaranteed height.
 */
enum class WidgetLayoutMode {
    COMPACT,
    STANDARD
}

/**
 * Vertical dp geometry synchronized with the matching XML layouts (`widget_task_list*.xml` and
 * `widget_task_row*.xml`).
 */
data class WidgetLayoutMetrics(
    val mode: WidgetLayoutMode,
    val paddingVerticalDp: Int,
    val headerTotalDp: Int,
    val rowPitchDp: Int,
    val footerTotalDp: Int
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
    val overflowFooterText: String?,
    val layoutMode: WidgetLayoutMode = WidgetLayoutMode.STANDARD,
    val isCompactWidth: Boolean = false
)

/**
 * Pure Kotlin responsive layout planner for [TaskWidgetProvider].
 *
 * All constants mirror the exact dp dimensions declared in `widget_task_list.xml`,
 * `widget_task_row.xml`, `widget_task_list_compact.xml`, and `widget_task_row_compact.xml`
 * so every rendered row fits cleanly within the guaranteed vertical height.
 */
object TaskWidgetRenderPlanner {

    // Standard layout metrics (widget_task_list.xml + widget_task_row.xml)
    const val PADDING_VERTICAL_DP = 20        // 10dp top + 10dp bottom
    const val HEADER_TOTAL_DP = 50            // 44dp header + 6dp bottom margin
    const val ROW_PITCH_DP = 54               // 48dp row card + 6dp bottom spacing
    const val FOOTER_TOTAL_DP = 30            // 28dp footer + 2dp top margin

    // Compact layout metrics (widget_task_list_compact.xml + widget_task_row_compact.xml)
    const val COMPACT_PADDING_VERTICAL_DP = 12 // 6dp top + 6dp bottom
    const val COMPACT_HEADER_TOTAL_DP = 40     // 36dp header + 4dp bottom margin
    const val COMPACT_ROW_PITCH_DP = 46        // 44dp row card + 2dp bottom spacing
    const val COMPACT_FOOTER_TOTAL_DP = 24     // 22dp footer + 2dp top margin

    const val COMPACT_HEIGHT_THRESHOLD_DP = 156
    const val COMPACT_WIDTH_THRESHOLD_DP = 220
    const val DEFAULT_WIDTH_DP = 250
    const val DEFAULT_HEIGHT_DP = 180
    const val MAX_RENDERABLE_ROWS = TaskWidgetDataMapper.MAX_WIDGET_ITEMS

    fun metricsForHeight(heightDp: Int): WidgetLayoutMetrics =
        if (heightDp < COMPACT_HEIGHT_THRESHOLD_DP) {
            WidgetLayoutMetrics(
                mode = WidgetLayoutMode.COMPACT,
                paddingVerticalDp = COMPACT_PADDING_VERTICAL_DP,
                headerTotalDp = COMPACT_HEADER_TOTAL_DP,
                rowPitchDp = COMPACT_ROW_PITCH_DP,
                footerTotalDp = COMPACT_FOOTER_TOTAL_DP
            )
        } else {
            WidgetLayoutMetrics(
                mode = WidgetLayoutMode.STANDARD,
                paddingVerticalDp = PADDING_VERTICAL_DP,
                headerTotalDp = HEADER_TOTAL_DP,
                rowPitchDp = ROW_PITCH_DP,
                footerTotalDp = FOOTER_TOTAL_DP
            )
        }

    /**
     * Resolves the portrait target dimensions from legacy `AppWidgetManager` option bounds
     * (`OPTION_APPWIDGET_MIN_WIDTH` x `OPTION_APPWIDGET_MAX_HEIGHT`), falling back cleanly
     * when either bound is unreported.
     */
    fun resolvePortraitSizeDp(bounds: WidgetBoundsDp): WidgetSizeDp {
        val widthDp = when {
            bounds.minWidthDp > 0 -> bounds.minWidthDp
            bounds.maxWidthDp > 0 -> bounds.maxWidthDp
            else -> DEFAULT_WIDTH_DP
        }
        val heightDp = when {
            bounds.maxHeightDp > 0 -> bounds.maxHeightDp
            bounds.minHeightDp > 0 -> bounds.minHeightDp
            else -> DEFAULT_HEIGHT_DP
        }
        return WidgetSizeDp(widthDp = widthDp, heightDp = heightDp)
    }

    /**
     * Resolves the landscape target dimensions from legacy `AppWidgetManager` option bounds
     * (`OPTION_APPWIDGET_MAX_WIDTH` x `OPTION_APPWIDGET_MIN_HEIGHT`), falling back cleanly
     * when either bound is unreported.
     */
    fun resolveLandscapeSizeDp(bounds: WidgetBoundsDp): WidgetSizeDp {
        val widthDp = when {
            bounds.maxWidthDp > 0 -> bounds.maxWidthDp
            bounds.minWidthDp > 0 -> bounds.minWidthDp
            else -> DEFAULT_WIDTH_DP
        }
        val heightDp = when {
            bounds.minHeightDp > 0 -> bounds.minHeightDp
            bounds.maxHeightDp > 0 -> bounds.maxHeightDp
            else -> DEFAULT_HEIGHT_DP
        }
        return WidgetSizeDp(widthDp = widthDp, heightDp = heightDp)
    }

    /**
     * Resolves the portrait/primary height for [bounds].
     */
    fun resolveSafeHeightDp(bounds: WidgetBoundsDp): Int =
        resolvePortraitSizeDp(bounds).heightDp

    /**
     * Filters explicit launcher-reported sizes (e.g. from API 31+ `OPTION_APPWIDGET_SIZES`)
     * to valid positive dp pairs.
     */
    fun filterValidExplicitSizes(sizes: List<WidgetSizeDp>): List<WidgetSizeDp> =
        sizes.filter { it.widthDp > 0 && it.heightDp > 0 }

    /**
     * Returns the exact number of complete rows (0..[MAX_RENDERABLE_ROWS]) that fit in
     * [availableDp] for the given [rowPitchDp] without partial clipping.
     */
    fun maxCompleteRowsForHeight(
        availableDp: Int,
        rowPitchDp: Int = ROW_PITCH_DP
    ): Int {
        if (rowPitchDp <= 0 || availableDp < rowPitchDp) return 0
        return (availableDp / rowPitchDp).coerceAtMost(MAX_RENDERABLE_ROWS)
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

    /**
     * Compacts verbose overdue due-date labels (`"5d overdue • Nov 28"` -> `"5d overdue"`) on
     * narrow widgets so both the due badge and subtask progress badge remain readable.
     */
    fun formatDueBadgeForWidth(
        dueBadgeText: String?,
        dueDateBucket: DueDateBucket,
        isCompactWidth: Boolean
    ): String? {
        val trimmed = dueBadgeText?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (!isCompactWidth) return trimmed
        if (dueDateBucket == DueDateBucket.OVERDUE && trimmed.contains(" • ")) {
            return trimmed.substringBefore(" • ").trim()
        }
        return trimmed
    }

    fun formatOverflowFooter(overflowCount: Int): String? = when {
        overflowCount <= 0 -> null
        overflowCount == 1 -> "+1 more task"
        else -> "+$overflowCount more tasks"
    }

    /**
     * Computes the exact display plan for a single concrete [size] (in dp).
     */
    fun planForSize(
        snapshot: TaskWidgetSnapshot,
        size: WidgetSizeDp
    ): WidgetRenderPlan {
        val safeWidthDp = if (size.widthDp > 0) size.widthDp else DEFAULT_WIDTH_DP
        val safeHeightDp = if (size.heightDp > 0) size.heightDp else DEFAULT_HEIGHT_DP
        val isCompactWidth = safeWidthDp < COMPACT_WIDTH_THRESHOLD_DP
        val metrics = metricsForHeight(safeHeightDp)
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
                overflowFooterText = null,
                layoutMode = metrics.mode,
                isCompactWidth = isCompactWidth
            )
        }

        val listBudgetDp = (safeHeightDp - metrics.paddingVerticalDp - metrics.headerTotalDp)
            .coerceAtLeast(0)
        val capacityNoFooter = maxCompleteRowsForHeight(listBudgetDp, metrics.rowPitchDp)

        val fitsAllWithoutFooter = snapshot.remainingCount == 0 && totalPending <= capacityNoFooter
        val selectedRows: List<TaskWidgetRow>
        val overflowCount: Int
        val overflowFooterText: String?

        if (fitsAllWithoutFooter) {
            selectedRows = validRows.take(capacityNoFooter)
            overflowCount = 0
            overflowFooterText = null
        } else {
            val budgetWithFooter = (listBudgetDp - metrics.footerTotalDp).coerceAtLeast(0)
            val capacityWithFooter = maxCompleteRowsForHeight(budgetWithFooter, metrics.rowPitchDp)
            if (capacityWithFooter >= 1) {
                selectedRows = validRows.take(capacityWithFooter)
                overflowCount = (totalPending - selectedRows.size).coerceAtLeast(0)
                overflowFooterText = formatOverflowFooter(overflowCount)
            } else if (capacityNoFooter >= 1) {
                // Compact-height safeguard: when a full task row fits without a footer, never drop
                // to 0 rows just to show the footer. Total pending count stays visible in the header.
                selectedRows = validRows.take(capacityNoFooter)
                overflowCount = (totalPending - selectedRows.size).coerceAtLeast(0)
                overflowFooterText = null
            } else {
                // Ultra-small height where even one full row would clip: never force a partial row.
                selectedRows = emptyList()
                overflowCount = totalPending
                overflowFooterText = if (listBudgetDp >= metrics.footerTotalDp) {
                    formatOverflowFooter(overflowCount)
                } else {
                    null
                }
            }
        }

        val displayedRows = if (isCompactWidth) {
            selectedRows.map { row ->
                val adjustedDue = formatDueBadgeForWidth(
                    dueBadgeText = row.dueBadgeText,
                    dueDateBucket = row.dueDateBucket,
                    isCompactWidth = true
                )
                if (adjustedDue == row.dueBadgeText) row else row.copy(dueBadgeText = adjustedDue)
            }
        } else {
            selectedRows
        }

        return WidgetRenderPlan(
            summaryText = summary,
            isUrgentSummary = isUrgentSummary,
            displayedRows = displayedRows,
            showEmptyState = false,
            overflowCount = overflowCount,
            overflowFooterText = overflowFooterText,
            layoutMode = metrics.mode,
            isCompactWidth = isCompactWidth
        )
    }

    /**
     * Computes the exact display plan for a single widget instance's [bounds] (portrait/primary).
     */
    fun plan(
        snapshot: TaskWidgetSnapshot,
        bounds: WidgetBoundsDp
    ): WidgetRenderPlan = planForSize(snapshot, resolvePortraitSizeDp(bounds))
}
