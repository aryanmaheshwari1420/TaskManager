package com.aryanmaheshwari.taskmanager.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews
import androidx.annotation.ColorRes
import androidx.core.content.ContextCompat
import androidx.core.os.BundleCompat
import com.aryanmaheshwari.taskmanager.R
import com.aryanmaheshwari.taskmanager.data.local.TaskDatabase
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
                    val views = buildResponsiveWidgetRemoteViews(
                        context = appContext,
                        appWidgetId = appWidgetId,
                        snapshot = snapshot,
                        options = newOptions
                    )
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
                val views = buildResponsiveWidgetRemoteViews(
                    context = context,
                    appWidgetId = appWidgetId,
                    snapshot = snapshot,
                    options = options
                )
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

        internal fun extractExplicitSizes(options: Bundle?): List<SizeF> {
            if (options == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return emptyList()
            val rawSizes = BundleCompat.getParcelableArrayList(
                options,
                AppWidgetManager.OPTION_APPWIDGET_SIZES,
                SizeF::class.java
            ) ?: return emptyList()
            return rawSizes.filter { it.width > 0f && it.height > 0f }
        }

        /**
         * Builds a responsive [RemoteViews] for a single widget instance:
         * - API 31+ with valid `OPTION_APPWIDGET_SIZES`: maps each exact launcher [SizeF] via
         *   `RemoteViews(Map<SizeF, RemoteViews>)`.
         * - Fallback (API 24–30 or launchers without `OPTION_APPWIDGET_SIZES`): builds paired
         *   landscape (`maxWidth` x `minHeight`) and portrait (`minWidth` x `maxHeight`) views via
         *   `RemoteViews(landscape, portrait)` so portrait home screens never waste vertical space
         *   and landscape views never clip rows.
         */
        internal fun buildResponsiveWidgetRemoteViews(
            context: Context,
            appWidgetId: Int,
            snapshot: TaskWidgetSnapshot,
            options: Bundle?
        ): RemoteViews {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val explicitSizes = extractExplicitSizes(options)
                if (explicitSizes.isNotEmpty()) {
                    val viewMapping = LinkedHashMap<SizeF, RemoteViews>(explicitSizes.size)
                    for (size in explicitSizes) {
                        val sizeDp = WidgetSizeDp(
                            widthDp = size.width.toInt(),
                            heightDp = size.height.toInt()
                        )
                        viewMapping[size] = buildWidgetRemoteViewsForSize(
                            context = context,
                            appWidgetId = appWidgetId,
                            snapshot = snapshot,
                            size = sizeDp
                        )
                    }
                    return RemoteViews(viewMapping)
                }
            }

            val bounds = extractBounds(options)
            val portraitSize = TaskWidgetRenderPlanner.resolvePortraitSizeDp(bounds)
            val landscapeSize = TaskWidgetRenderPlanner.resolveLandscapeSizeDp(bounds)

            if (portraitSize == landscapeSize) {
                return buildWidgetRemoteViewsForSize(context, appWidgetId, snapshot, portraitSize)
            }

            val landscapeViews = buildWidgetRemoteViewsForSize(
                context = context,
                appWidgetId = appWidgetId,
                snapshot = snapshot,
                size = landscapeSize
            )
            val portraitViews = buildWidgetRemoteViewsForSize(
                context = context,
                appWidgetId = appWidgetId,
                snapshot = snapshot,
                size = portraitSize
            )
            return RemoteViews(landscapeViews, portraitViews)
        }

        internal fun buildWidgetRemoteViews(
            context: Context,
            appWidgetId: Int,
            snapshot: TaskWidgetSnapshot,
            bounds: WidgetBoundsDp
        ): RemoteViews = buildWidgetRemoteViewsForSize(
            context = context,
            appWidgetId = appWidgetId,
            snapshot = snapshot,
            size = TaskWidgetRenderPlanner.resolvePortraitSizeDp(bounds)
        )

        internal fun buildWidgetRemoteViewsForSize(
            context: Context,
            appWidgetId: Int,
            snapshot: TaskWidgetSnapshot,
            size: WidgetSizeDp
        ): RemoteViews {
            val plan = TaskWidgetRenderPlanner.planForSize(snapshot, size)
            val containerLayout = if (plan.layoutMode == WidgetLayoutMode.COMPACT) {
                R.layout.widget_task_list_compact
            } else {
                R.layout.widget_task_list
            }
            val rowLayout = if (plan.layoutMode == WidgetLayoutMode.COMPACT) {
                R.layout.widget_task_row_compact
            } else {
                R.layout.widget_task_row
            }
            val views = RemoteViews(context.packageName, containerLayout)

            // Header brand & summary (night-aware color binding on API 31+, resolved fallback on API 24–30)
            views.setTextViewText(R.id.tvWidgetSummary, plan.summaryText)
            applyWidgetTextColor(
                context = context,
                views = views,
                viewId = R.id.tvWidgetSummary,
                colorRes = TaskWidgetStyleResolver.summaryTextColor(plan.isUrgentSummary)
            )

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
                val rowViews = buildTaskRowRemoteViews(
                    context = context,
                    appWidgetId = appWidgetId,
                    row = row,
                    rowLayout = rowLayout
                )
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
            row: TaskWidgetRow,
            rowLayout: Int
        ): RemoteViews {
            val rowViews = RemoteViews(context.packageName, rowLayout)

            // Priority bar color (LOW=Green, MEDIUM=Amber, HIGH=Red, URGENT=Purple)
            rowViews.setImageViewResource(
                R.id.ivWidgetPriorityBar,
                TaskWidgetStyleResolver.priorityBarDrawable(row.priority)
            )

            // Task title
            rowViews.setTextViewText(R.id.tvWidgetTaskTitle, row.title)

            // Optional due-date & subtask progress metadata pills
            val hasDue = !row.dueBadgeText.isNullOrBlank()
            val hasSubtasks = !row.subtaskProgressText.isNullOrBlank()
            if (hasDue || hasSubtasks) {
                rowViews.setViewVisibility(R.id.layoutWidgetTaskMeta, View.VISIBLE)

                if (hasDue) {
                    rowViews.setViewVisibility(R.id.layoutWidgetDueContainer, View.VISIBLE)
                    rowViews.setTextViewText(R.id.tvWidgetDueBadge, row.dueBadgeText)
                    val dueStyle = TaskWidgetStyleResolver.dueBadgeStyle(row.dueDateBucket)
                    applyWidgetTextColor(
                        context = context,
                        views = rowViews,
                        viewId = R.id.tvWidgetDueBadge,
                        colorRes = dueStyle.textColorRes
                    )
                    rowViews.setInt(
                        R.id.tvWidgetDueBadge,
                        "setBackgroundResource",
                        dueStyle.backgroundDrawableRes
                    )
                } else {
                    rowViews.setViewVisibility(R.id.layoutWidgetDueContainer, View.GONE)
                }

                if (hasSubtasks) {
                    rowViews.setViewVisibility(R.id.tvWidgetSubtaskBadge, View.VISIBLE)
                    rowViews.setTextViewText(
                        R.id.tvWidgetSubtaskBadge,
                        "✓ ${row.subtaskProgressText}"
                    )
                    val subtaskStyle = TaskWidgetStyleResolver.subtaskBadgeStyle(
                        isAllCompleted = row.isAllSubtasksCompleted
                    )
                    applyWidgetTextColor(
                        context = context,
                        views = rowViews,
                        viewId = R.id.tvWidgetSubtaskBadge,
                        colorRes = subtaskStyle.textColorRes
                    )
                    rowViews.setInt(
                        R.id.tvWidgetSubtaskBadge,
                        "setBackgroundResource",
                        subtaskStyle.backgroundDrawableRes
                    )
                } else {
                    rowViews.setViewVisibility(R.id.tvWidgetSubtaskBadge, View.GONE)
                }
            } else {
                rowViews.setViewVisibility(R.id.layoutWidgetTaskMeta, View.GONE)
            }

            // Per-task accessible content descriptions
            rowViews.setContentDescription(
                R.id.btnWidgetCheck,
                TaskWidgetStyleResolver.formatCompleteCheckboxDescription(row.title)
            )
            rowViews.setContentDescription(
                R.id.layoutWidgetTaskBody,
                TaskWidgetStyleResolver.formatTaskBodyDescription(row)
            )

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

        private fun applyWidgetTextColor(
            context: Context,
            views: RemoteViews,
            viewId: Int,
            @ColorRes colorRes: Int
        ) {
            TaskWidgetStyleResolver.applyDynamicTextColor(
                sdkInt = Build.VERSION.SDK_INT,
                viewId = viewId,
                colorRes = colorRes,
                applyNightAwareColorRes = { id, res ->
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        views.setColor(id, "setTextColor", res)
                    }
                },
                applyLegacyColorInt = { id, colorInt ->
                    views.setTextColor(id, colorInt)
                },
                resolveLegacyColorInt = { res ->
                    ContextCompat.getColor(context, res)
                }
            )
        }
    }
}
