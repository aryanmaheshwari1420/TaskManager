package com.aryanmaheshwari.taskmanager.widget

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.aryanmaheshwari.taskmanager.MainActivity

/**
 * Resolved launch destination when [MainActivity] starts from a home screen widget intent.
 */
sealed interface WidgetLaunchDestination {
    data object None : WidgetLaunchDestination
    data class OpenTask(val taskId: Int) : WidgetLaunchDestination
    data object QuickAdd : WidgetLaunchDestination
    data object InvalidTask : WidgetLaunchDestination
}

/**
 * Canonical widget actions, extras, intent builders, and destination router shared across
 * widget clicks, [MainActivity], [com.aryanmaheshwari.taskmanager.ui.activity.AddEditTaskActivity],
 * and [TaskWidgetActionReceiver].
 *
 * All [PendingIntent]s are explicit and [PendingIntent.FLAG_IMMUTABLE] for full API 24–36
 * compatibility and Android 12–16 BAL compliance.
 */
object WidgetNavigation {

    const val EXTRA_TASK_ID = "com.aryanmaheshwari.taskmanager.extra.TASK_ID"
    const val INVALID_TASK_ID = -1

    const val ACTION_OPEN_TASK = "com.aryanmaheshwari.taskmanager.widget.ACTION_OPEN_TASK"
    const val ACTION_QUICK_ADD = "com.aryanmaheshwari.taskmanager.widget.ACTION_QUICK_ADD"
    const val ACTION_COMPLETE_TASK = "com.aryanmaheshwari.taskmanager.widget.ACTION_COMPLETE_TASK"

    const val ACTION_CODE_OPEN_APP = 1
    const val ACTION_CODE_QUICK_ADD = 2
    const val ACTION_CODE_MORE_FOOTER = 3
    const val ACTION_CODE_OPEN_TASK = 4
    const val ACTION_CODE_COMPLETE_TASK = 5

    private const val IMMUTABLE_FLAGS = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

    /**
     * Generates a deterministic PendingIntent request code scoped by widget instance, action type,
     * and task ID. Combined with [uriForWidgetAction], guarantees zero PendingIntent collisions
     * across multiple widget instances, tasks, and action types.
     */
    fun requestCodeForWidgetAction(
        appWidgetId: Int,
        actionCode: Int,
        taskId: Int = 0
    ): Int {
        var result = 17
        result = 31 * result + appWidgetId
        result = 31 * result + actionCode
        result = 31 * result + taskId
        return result
    }

    /**
     * Generates a unique URI identity for [Intent.filterEquals] matching in ActivityManagerService
     * so extras for different widget instances, rows, and actions can never overwrite one another.
     */
    fun uriForWidgetAction(
        appWidgetId: Int,
        actionKey: String,
        taskId: Int = 0
    ): String = "taskmanager://widget/$appWidgetId/$actionKey/$taskId"

    /**
     * Pure Kotlin destination resolver for unit-testable cold-start and warm-start routing.
     */
    fun resolveDestination(
        action: String?,
        hasTaskIdExtra: Boolean,
        taskId: Int
    ): WidgetLaunchDestination {
        return when {
            action == ACTION_QUICK_ADD -> WidgetLaunchDestination.QuickAdd
            action == ACTION_OPEN_TASK || hasTaskIdExtra -> {
                if (taskId > 0) {
                    WidgetLaunchDestination.OpenTask(taskId)
                } else {
                    WidgetLaunchDestination.InvalidTask
                }
            }
            else -> WidgetLaunchDestination.None
        }
    }

    fun resolveDestination(intent: Intent?): WidgetLaunchDestination {
        if (intent == null) return WidgetLaunchDestination.None
        return resolveDestination(
            action = intent.action,
            hasTaskIdExtra = intent.hasExtra(EXTRA_TASK_ID),
            taskId = intent.getIntExtra(EXTRA_TASK_ID, INVALID_TASK_ID)
        )
    }

    /**
     * Clears consumed widget routing action/extras from [intent] so configuration changes
     * (e.g., screen rotation) do not re-trigger navigation.
     */
    fun clearWidgetExtras(intent: Intent?) {
        if (intent == null) return
        if (intent.action == ACTION_OPEN_TASK || intent.action == ACTION_QUICK_ADD) {
            intent.action = null
        }
        if (intent.hasExtra(EXTRA_TASK_ID)) {
            intent.removeExtra(EXTRA_TASK_ID)
        }
    }

    fun createOpenAppIntent(
        context: Context,
        appWidgetId: Int,
        actionKey: String = "open_app"
    ): Intent = Intent(context, MainActivity::class.java).apply {
        data = Uri.parse(uriForWidgetAction(appWidgetId, actionKey))
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or
            Intent.FLAG_ACTIVITY_CLEAR_TOP or
            Intent.FLAG_ACTIVITY_SINGLE_TOP
    }

    fun createOpenAppPendingIntent(
        context: Context,
        appWidgetId: Int,
        actionCode: Int = ACTION_CODE_OPEN_APP,
        actionKey: String = "open_app"
    ): PendingIntent = PendingIntent.getActivity(
        context,
        requestCodeForWidgetAction(appWidgetId, actionCode),
        createOpenAppIntent(context, appWidgetId, actionKey),
        IMMUTABLE_FLAGS
    )

    fun createOpenTaskIntent(
        context: Context,
        taskId: Int,
        appWidgetId: Int = 0
    ): Intent = Intent(context, MainActivity::class.java).apply {
        action = ACTION_OPEN_TASK
        data = Uri.parse(uriForWidgetAction(appWidgetId, "open_task", taskId))
        putExtra(EXTRA_TASK_ID, taskId)
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or
            Intent.FLAG_ACTIVITY_CLEAR_TOP or
            Intent.FLAG_ACTIVITY_SINGLE_TOP
    }

    fun createOpenTaskPendingIntent(
        context: Context,
        requestCode: Int,
        taskId: Int,
        appWidgetId: Int = 0
    ): PendingIntent = PendingIntent.getActivity(
        context,
        requestCode,
        createOpenTaskIntent(context, taskId, appWidgetId),
        IMMUTABLE_FLAGS
    )

    fun createQuickAddIntent(
        context: Context,
        appWidgetId: Int = 0
    ): Intent = Intent(context, MainActivity::class.java).apply {
        action = ACTION_QUICK_ADD
        data = Uri.parse(uriForWidgetAction(appWidgetId, "quick_add"))
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or
            Intent.FLAG_ACTIVITY_CLEAR_TOP or
            Intent.FLAG_ACTIVITY_SINGLE_TOP
    }

    fun createQuickAddPendingIntent(
        context: Context,
        requestCode: Int,
        appWidgetId: Int = 0
    ): PendingIntent = PendingIntent.getActivity(
        context,
        requestCode,
        createQuickAddIntent(context, appWidgetId),
        IMMUTABLE_FLAGS
    )

    fun createCompleteTaskIntent(
        context: Context,
        taskId: Int,
        appWidgetId: Int = 0
    ): Intent = Intent(context, TaskWidgetActionReceiver::class.java).apply {
        action = ACTION_COMPLETE_TASK
        data = Uri.parse(uriForWidgetAction(appWidgetId, "complete_task", taskId))
        putExtra(EXTRA_TASK_ID, taskId)
    }

    fun createCompleteTaskPendingIntent(
        context: Context,
        requestCode: Int,
        taskId: Int,
        appWidgetId: Int = 0
    ): PendingIntent = PendingIntent.getBroadcast(
        context,
        requestCode,
        createCompleteTaskIntent(context, taskId, appWidgetId),
        IMMUTABLE_FLAGS
    )
}
