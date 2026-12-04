package com.aryanmaheshwari.taskmanager.widget

import android.os.Build
import androidx.annotation.ColorRes
import androidx.annotation.DrawableRes
import com.aryanmaheshwari.taskmanager.R
import com.aryanmaheshwari.taskmanager.data.local.TaskPriority
import com.aryanmaheshwari.taskmanager.utils.DueDateBucket

/**
 * Paired text color and tinted pill background resource for a widget metadata badge.
 */
data class WidgetBadgeStyle(
    @ColorRes val textColorRes: Int,
    @DrawableRes val backgroundDrawableRes: Int
)

/**
 * Strategy used to apply dynamic text colors to `RemoteViews` across Android API levels.
 */
enum class DynamicTextColorMode {
    /** API 31+: binds @ColorRes via RemoteViews.setColor so launcher re-resolves on Light/Dark toggle. */
    NIGHT_AWARE_RESOURCE,

    /** API 24–30: resolves concrete @ColorInt via ContextCompat and applies via RemoteViews.setTextColor. */
    LEGACY_RESOLVED_INT
}

/**
 * Pure Kotlin resolver for widget priority indicators, high-contrast theme color tokens,
 * API-guarded dynamic text color selection, and accessible content descriptions.
 */
object TaskWidgetStyleResolver {

    @DrawableRes
    fun priorityBarDrawable(priority: Int): Int = when (priority) {
        TaskPriority.URGENT -> R.drawable.bg_widget_priority_urgent
        TaskPriority.HIGH -> R.drawable.bg_widget_priority_high
        TaskPriority.MEDIUM -> R.drawable.bg_widget_priority_medium
        else -> R.drawable.bg_widget_priority_low
    }

    @ColorRes
    fun summaryTextColor(isUrgentSummary: Boolean): Int =
        if (isUrgentSummary) R.color.widget_overdue_text else R.color.widget_text_secondary

    fun dueBadgeStyle(bucket: DueDateBucket): WidgetBadgeStyle = when (bucket) {
        DueDateBucket.OVERDUE -> WidgetBadgeStyle(
            textColorRes = R.color.widget_overdue_text,
            backgroundDrawableRes = R.drawable.bg_widget_badge_overdue
        )

        DueDateBucket.TODAY -> WidgetBadgeStyle(
            textColorRes = R.color.widget_due_today_text,
            backgroundDrawableRes = R.drawable.bg_widget_badge_today
        )

        DueDateBucket.UPCOMING, DueDateBucket.NONE -> WidgetBadgeStyle(
            textColorRes = R.color.widget_due_upcoming_text,
            backgroundDrawableRes = R.drawable.bg_widget_badge_upcoming
        )
    }

    fun subtaskBadgeStyle(isAllCompleted: Boolean): WidgetBadgeStyle = if (isAllCompleted) {
        WidgetBadgeStyle(
            textColorRes = R.color.widget_subtask_done_text,
            backgroundDrawableRes = R.drawable.bg_widget_badge_subtask_done
        )
    } else {
        WidgetBadgeStyle(
            textColorRes = R.color.widget_subtask_text,
            backgroundDrawableRes = R.drawable.bg_widget_badge_subtask
        )
    }

    fun resolveDynamicTextColorMode(sdkInt: Int): DynamicTextColorMode =
        if (sdkInt >= Build.VERSION_CODES.S) {
            DynamicTextColorMode.NIGHT_AWARE_RESOURCE
        } else {
            DynamicTextColorMode.LEGACY_RESOLVED_INT
        }

    fun applyDynamicTextColor(
        sdkInt: Int,
        viewId: Int,
        @ColorRes colorRes: Int,
        applyNightAwareColorRes: (viewId: Int, colorRes: Int) -> Unit,
        applyLegacyColorInt: (viewId: Int, colorInt: Int) -> Unit,
        resolveLegacyColorInt: (colorRes: Int) -> Int
    ): DynamicTextColorMode {
        val mode = resolveDynamicTextColorMode(sdkInt)
        when (mode) {
            DynamicTextColorMode.NIGHT_AWARE_RESOURCE ->
                applyNightAwareColorRes(viewId, colorRes)

            DynamicTextColorMode.LEGACY_RESOLVED_INT ->
                applyLegacyColorInt(viewId, resolveLegacyColorInt(colorRes))
        }
        return mode
    }

    fun formatCompleteCheckboxDescription(taskTitle: String): String {
        val trimmed = taskTitle.trim()
        return if (trimmed.isEmpty()) "Complete task" else "Complete $trimmed"
    }

    fun formatTaskBodyDescription(row: TaskWidgetRow): String {
        val parts = mutableListOf<String>()
        val title = row.title.trim()
        if (title.isNotEmpty()) parts.add(title)
        val priorityLabel = when (row.priority) {
            TaskPriority.URGENT -> "Urgent priority"
            TaskPriority.HIGH -> "High priority"
            TaskPriority.MEDIUM -> "Medium priority"
            else -> "Low priority"
        }
        parts.add(priorityLabel)
        row.dueBadgeText?.trim()?.takeIf { it.isNotEmpty() }?.let { parts.add("Due $it") }
        row.subtaskProgressText?.trim()?.takeIf { it.isNotEmpty() }?.let { parts.add("$it subtasks") }
        return parts.joinToString(", ")
    }
}
