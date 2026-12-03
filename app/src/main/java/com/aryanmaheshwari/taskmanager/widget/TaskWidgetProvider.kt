package com.aryanmaheshwari.taskmanager.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.RemoteViews
import androidx.core.content.ContextCompat
import com.aryanmaheshwari.taskmanager.R
import com.aryanmaheshwari.taskmanager.data.local.TaskDatabase
import com.aryanmaheshwari.taskmanager.data.local.TaskPriority
import com.aryanmaheshwari.taskmanager.utils.DueDateBucket
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Home screen task widget provider supporting API 24–36.
 *
 * Rendering uses a vertical [android.widget.LinearLayout] container populated dynamically with
 * [RemoteViews.addView] so each task row has independent explicit immutable PendingIntents:
 * - Checkbox tap -> [TaskWidgetActionReceiver] (background completion, no Activity launch).
 * - Task body tap -> [com.aryanmaheshwari.taskmanager.MainActivity] -> Add/Edit screen (BAL-safe).
 */
class TaskWidgetProvider : AppWidgetProvider() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action == TaskWidgetScheduleHelper.ACTION_MIDNIGHT_REFRESH ||
            action == Intent.ACTION_TIME_CHANGED ||
            action == Intent.ACTION_TIMEZONE_CHANGED ||
            action == Intent.ACTION_DATE_CHANGED ||
            action == Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            val appContext = context.applicationContext
            if (!hasActiveWidgets(appContext)) {
                TaskWidgetScheduleHelper.cancelMidnightRefresh(appContext)
                return
            }

            val pendingResult = goAsync()
            widgetScope.launch {
                try {
                    refreshAllWidgetsNowAndAwait(appContext)
                    TaskWidgetScheduleHelper.scheduleNextMidnightRefresh(appContext)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to refresh widgets on action $action", e)
                } finally {
                    pendingResult.finish()
                }
            }
            return
        }

        super.onReceive(context, intent)
    }

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        val appContext = context.applicationContext
        TaskWidgetScheduleHelper.scheduleNextMidnightRefresh(appContext)
    }

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        if (appWidgetIds.isEmpty()) return
        val appContext = context.applicationContext
        TaskWidgetScheduleHelper.scheduleNextMidnightRefresh(appContext)

        val pendingResult = goAsync()
        widgetScope.launch {
            try {
                refreshAllWidgetsNowAndAwait(appContext)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed to update widgets", e)
            } finally {
                pendingResult.finish()
            }
        }
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle
    ) {
        val appContext = context.applicationContext
        val pendingResult = goAsync()

        widgetScope.launch {
            try {
                getCoordinator(appContext).runSerialized {
                    val snapshot = loadSnapshot(appContext)
                    val bounds = extractBounds(newOptions)
                    val views = buildWidgetRemoteViews(appContext, appWidgetId, snapshot, bounds)
                    appWidgetManager.updateAppWidget(appWidgetId, views)
                    lastRenderedDateStamp = TaskWidgetScheduleHelper.currentDateTimezoneStamp()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed to re-render widget $appWidgetId on resize", e)
            } finally {
                pendingResult.finish()
            }
        }
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        super.onDeleted(context, appWidgetIds)
        // Stateless per-instance rendering: no persisted per-widget preferences to clean up.
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        val appContext = context.applicationContext
        coordinator?.cancelPending()
        TaskWidgetScheduleHelper.cancelMidnightRefresh(appContext)
        lastRenderedDateStamp = null
    }

    companion object {
        private const val TAG = "TaskWidgetProvider"
        private val widgetScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        @Volatile
        private var coordinator: TaskWidgetRefreshCoordinator? = null

        @Volatile
        private var lastRenderedDateStamp: LocalDateTimezoneStamp? = null

        private fun getCoordinator(context: Context): TaskWidgetRefreshCoordinator {
            val appContext = context.applicationContext
            return coordinator ?: synchronized(this) {
                coordinator ?: TaskWidgetRefreshCoordinator(
                    scope = widgetScope,
                    debounceMillis = TaskWidgetRefreshCoordinator.DEFAULT_DEBOUNCE_MILLIS,
                    hasActiveWidgets = { hasActiveWidgets(appContext) },
                    performRefresh = { renderAllActiveWidgets(appContext) }
                ).also { coordinator = it }
            }
        }

        internal fun hasActiveWidgets(context: Context): Boolean {
            val appContext = context.applicationContext
            val manager = AppWidgetManager.getInstance(appContext)
            val component = ComponentName(appContext, TaskWidgetProvider::class.java)
            return manager.getAppWidgetIds(component).isNotEmpty()
        }

        /**
         * Requests a debounced, single-flight refresh across all active widget instances.
         * Short-circuits immediately with zero database queries when no widgets are placed.
         */
        fun requestDebouncedRefresh(context: Context) {
            val appContext = context.applicationContext
            if (!hasActiveWidgets(appContext)) return
            getCoordinator(appContext).requestDebouncedRefresh()
        }

        /**
         * Cancels any pending debounce delay and runs a serialized refresh across all active
         * widget instances, suspending until `AppWidgetManager.updateAppWidget()` completes.
         * Ideal for `BroadcastReceiver.goAsync()` paths so the process stays alive until rendered.
         */
        suspend fun refreshAllWidgetsNowAndAwait(context: Context) {
            val appContext = context.applicationContext
            if (!hasActiveWidgets(appContext)) {
                coordinator?.cancelPending()
                return
            }
            getCoordinator(appContext).refreshNowAndAwait()
        }

        /**
         * Lightweight foreground safety check called from [com.aryanmaheshwari.taskmanager.MainActivity.onResume]:
         * refreshes widgets ONLY if the local calendar date or timezone changed since the last render.
         */
        fun refreshIfDateOrTimezoneChanged(context: Context) {
            val appContext = context.applicationContext
            if (!hasActiveWidgets(appContext)) return
            if (TaskWidgetScheduleHelper.shouldRefreshForDateOrTimezoneChange(lastRenderedDateStamp)) {
                TaskWidgetScheduleHelper.scheduleNextMidnightRefresh(appContext)
                getCoordinator(appContext).requestDebouncedRefresh()
            }
        }

        /**
         * Backward-compatible entry point delegating to [requestDebouncedRefresh].
         */
        fun updateAllWidgets(context: Context) = requestDebouncedRefresh(context)

        private suspend fun renderAllActiveWidgets(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val component = ComponentName(context, TaskWidgetProvider::class.java)
            val appWidgetIds = manager.getAppWidgetIds(component)
            if (appWidgetIds.isEmpty()) return

            // One Room query pair + one mapper pass shared across all widget instances
            val snapshot = loadSnapshot(context)
            for (appWidgetId in appWidgetIds) {
                val options = manager.getAppWidgetOptions(appWidgetId)
                val bounds = extractBounds(options)
                val views = buildWidgetRemoteViews(context, appWidgetId, snapshot, bounds)
                manager.updateAppWidget(appWidgetId, views)
            }
            lastRenderedDateStamp = TaskWidgetScheduleHelper.currentDateTimezoneStamp()
        }

        private suspend fun loadSnapshot(context: Context): TaskWidgetSnapshot {
            val database = TaskDatabase.getDatabase(context)
            val activeTasks = database.taskDao().getActiveTasksSync()
            val progressList = database.checklistItemDao().getSubtaskProgressForAllTasksSync()
            return TaskWidgetDataMapper.map(
                tasks = activeTasks,
                subtaskProgressList = progressList
            )
        }

        internal fun extractBounds(options: Bundle?): WidgetBoundsDp {
            if (options == null) return WidgetBoundsDp()
            return WidgetBoundsDp(
                minWidthDp = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0),
                maxWidthDp = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 0),
                minHeightDp = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0),
                maxHeightDp = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0)
            )
        }

        internal fun buildWidgetRemoteViews(
            context: Context,
            appWidgetId: Int,
            snapshot: TaskWidgetSnapshot,
            bounds: WidgetBoundsDp
        ): RemoteViews {
            val plan = TaskWidgetRenderPlanner.plan(snapshot, bounds)
            val views = RemoteViews(context.packageName, R.layout.widget_task_list)

            // Header brand & summary
            views.setTextViewText(R.id.tvWidgetSummary, plan.summaryText)
            val summaryColor = ContextCompat.getColor(
                context,
                if (plan.isUrgentSummary) R.color.error else R.color.text_secondary
            )
            views.setTextColor(R.id.tvWidgetSummary, summaryColor)

            // Header title area -> open MainActivity
            views.setOnClickPendingIntent(
                R.id.widgetHeaderTitleArea,
                WidgetNavigation.createOpenAppPendingIntent(
                    context = context,
                    appWidgetId = appWidgetId,
                    actionCode = WidgetNavigation.ACTION_CODE_OPEN_APP,
                    actionKey = "open_app"
                )
            )

            // Quick Add button -> MainActivity -> AddEditTaskActivity
            views.setOnClickPendingIntent(
                R.id.btnWidgetQuickAdd,
                WidgetNavigation.createQuickAddPendingIntent(
                    context = context,
                    requestCode = WidgetNavigation.requestCodeForWidgetAction(
                        appWidgetId = appWidgetId,
                        actionCode = WidgetNavigation.ACTION_CODE_QUICK_ADD
                    ),
                    appWidgetId = appWidgetId
                )
            )

            // Rebuild dynamic rows inside vertical LinearLayout
            views.removeAllViews(R.id.widgetTaskContainer)

            if (plan.showEmptyState) {
                views.setViewVisibility(R.id.widgetTaskContainer, View.GONE)
                views.setViewVisibility(R.id.layoutWidgetEmpty, View.VISIBLE)
                views.setViewVisibility(R.id.tvWidgetMoreFooter, View.GONE)
                views.setOnClickPendingIntent(
                    R.id.layoutWidgetEmpty,
                    WidgetNavigation.createQuickAddPendingIntent(
                        context = context,
                        requestCode = WidgetNavigation.requestCodeForWidgetAction(
                            appWidgetId = appWidgetId,
                            actionCode = WidgetNavigation.ACTION_CODE_QUICK_ADD
                        ),
                        appWidgetId = appWidgetId
                    )
                )
                return views
            }

            views.setViewVisibility(R.id.layoutWidgetEmpty, View.GONE)
            views.setViewVisibility(
                R.id.widgetTaskContainer,
                if (plan.displayedRows.isNotEmpty()) View.VISIBLE else View.GONE
            )

            for (row in plan.displayedRows) {
                val rowViews = buildTaskRowRemoteViews(context, appWidgetId, row)
                views.addView(R.id.widgetTaskContainer, rowViews)
            }

            // Overflow footer when more pending tasks exist than fit cleanly
            if (plan.overflowFooterText != null) {
                views.setViewVisibility(R.id.tvWidgetMoreFooter, View.VISIBLE)
                views.setTextViewText(R.id.tvWidgetMoreFooter, plan.overflowFooterText)
                views.setOnClickPendingIntent(
                    R.id.tvWidgetMoreFooter,
                    WidgetNavigation.createOpenAppPendingIntent(
                        context = context,
                        appWidgetId = appWidgetId,
                        actionCode = WidgetNavigation.ACTION_CODE_MORE_FOOTER,
                        actionKey = "more_footer"
                    )
                )
            } else {
                views.setViewVisibility(R.id.tvWidgetMoreFooter, View.GONE)
            }

            return views
        }

        private fun buildTaskRowRemoteViews(
            context: Context,
            appWidgetId: Int,
            row: TaskWidgetRow
        ): RemoteViews {
            val rowViews = RemoteViews(context.packageName, R.layout.widget_task_row)

            // Priority bar color
            val priorityDrawable = when (row.priority) {
                TaskPriority.URGENT, TaskPriority.HIGH -> R.drawable.bg_widget_priority_high
                TaskPriority.MEDIUM -> R.drawable.bg_widget_priority_medium
                else -> R.drawable.bg_widget_priority_low
            }
            rowViews.setImageViewResource(R.id.ivWidgetPriorityBar, priorityDrawable)

            // Task title
            rowViews.setTextViewText(R.id.tvWidgetTaskTitle, row.title)

            // Optional due-date & subtask progress metadata row
            val hasDue = !row.dueBadgeText.isNullOrBlank()
            val hasSubtasks = !row.subtaskProgressText.isNullOrBlank()
            if (hasDue || hasSubtasks) {
                rowViews.setViewVisibility(R.id.layoutWidgetTaskMeta, View.VISIBLE)

                if (hasDue) {
                    rowViews.setViewVisibility(R.id.tvWidgetDueBadge, View.VISIBLE)
                    rowViews.setTextViewText(R.id.tvWidgetDueBadge, row.dueBadgeText)
                    val dueColorRes = when (row.dueDateBucket) {
                        DueDateBucket.OVERDUE -> R.color.error
                        DueDateBucket.TODAY -> R.color.primary
                        else -> R.color.warning
                    }
                    rowViews.setTextColor(
                        R.id.tvWidgetDueBadge,
                        ContextCompat.getColor(context, dueColorRes)
                    )
                } else {
                    rowViews.setViewVisibility(R.id.tvWidgetDueBadge, View.GONE)
                }

                if (hasSubtasks) {
                    rowViews.setViewVisibility(R.id.tvWidgetSubtaskBadge, View.VISIBLE)
                    rowViews.setTextViewText(
                        R.id.tvWidgetSubtaskBadge,
                        "✓ ${row.subtaskProgressText}"
                    )
                    val subtaskColorRes = if (row.isAllSubtasksCompleted) {
                        R.color.success
                    } else {
                        R.color.text_secondary
                    }
                    rowViews.setTextColor(
                        R.id.tvWidgetSubtaskBadge,
                        ContextCompat.getColor(context, subtaskColorRes)
                    )
                } else {
                    rowViews.setViewVisibility(R.id.tvWidgetSubtaskBadge, View.GONE)
                }
            } else {
                rowViews.setViewVisibility(R.id.layoutWidgetTaskMeta, View.GONE)
            }

            // Checkbox click -> explicit Broadcast PendingIntent to TaskWidgetActionReceiver
            val completeRequestCode = WidgetNavigation.requestCodeForWidgetAction(
                appWidgetId = appWidgetId,
                actionCode = WidgetNavigation.ACTION_CODE_COMPLETE_TASK,
                taskId = row.taskId
            )
            rowViews.setOnClickPendingIntent(
                R.id.btnWidgetCheck,
                WidgetNavigation.createCompleteTaskPendingIntent(
                    context = context,
                    requestCode = completeRequestCode,
                    taskId = row.taskId,
                    appWidgetId = appWidgetId
                )
            )

            // Task body click -> explicit Activity PendingIntent to MainActivity -> AddEditTaskActivity
            val openRequestCode = WidgetNavigation.requestCodeForWidgetAction(
                appWidgetId = appWidgetId,
                actionCode = WidgetNavigation.ACTION_CODE_OPEN_TASK,
                taskId = row.taskId
            )
            rowViews.setOnClickPendingIntent(
                R.id.layoutWidgetTaskBody,
                WidgetNavigation.createOpenTaskPendingIntent(
                    context = context,
                    requestCode = openRequestCode,
                    taskId = row.taskId,
                    appWidgetId = appWidgetId
                )
            )

            return rowViews
        }
    }
}
