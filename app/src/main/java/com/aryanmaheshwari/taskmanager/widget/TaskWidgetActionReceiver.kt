package com.aryanmaheshwari.taskmanager.widget

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.aryanmaheshwari.taskmanager.data.local.TaskDatabase
import com.aryanmaheshwari.taskmanager.data.repository.TaskRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Outcome of processing a widget checkbox completion tap.
 */
enum class WidgetCompletionOutcome {
    COMPLETED,
    IGNORED_INVALID_ID,
    IGNORED_DUPLICATE_IN_FLIGHT,
    NOT_FOUND_OR_UNCHANGED,
    FAILED
}

/**
 * Testable background completion coordinator with per-task in-flight deduplication so rapid
 * double-taps on a widget checkbox never execute concurrent writes or redundant refreshes.
 */
class TaskWidgetCompletionHandler(
    private val completeTask: suspend (taskId: Int, completedAt: Long) -> Boolean,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val inFlightTaskIds: MutableSet<Int> = ConcurrentHashMap.newKeySet()
) {
    suspend fun handleCompleteTap(taskId: Int): WidgetCompletionOutcome {
        if (taskId <= 0) return WidgetCompletionOutcome.IGNORED_INVALID_ID
        if (!inFlightTaskIds.add(taskId)) return WidgetCompletionOutcome.IGNORED_DUPLICATE_IN_FLIGHT

        return try {
            val updated = completeTask(taskId, clock())
            if (updated) WidgetCompletionOutcome.COMPLETED
            else WidgetCompletionOutcome.NOT_FOUND_OR_UNCHANGED
        } catch (e: Exception) {
            WidgetCompletionOutcome.FAILED
        } finally {
            inFlightTaskIds.remove(taskId)
        }
    }

    internal fun inFlightCount(): Int = inFlightTaskIds.size
}

/**
 * Explicit, non-exported [BroadcastReceiver] that completes tasks tapped from the home screen
 * widget without launching any Activity.
 *
 * Uses [goAsync] + [Dispatchers.IO] and always finishes its [PendingResult] in a `finally` block.
 * Widget refreshes are triggered centrally by [TaskRepository] after a successful DB commit,
 * preventing duplicate refresh dispatches.
 */
class TaskWidgetActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != WidgetNavigation.ACTION_COMPLETE_TASK) return

        val taskId = intent.getIntExtra(
            WidgetNavigation.EXTRA_TASK_ID,
            WidgetNavigation.INVALID_TASK_ID
        )
        if (taskId <= 0) return

        val appContext = context.applicationContext
        val pendingResult = goAsync()

        receiverScope.launch {
            try {
                val repository = TaskRepository(TaskDatabase.getDatabase(appContext))
                val handler = TaskWidgetCompletionHandler(
                    completeTask = { id, now -> repository.completeTask(id, now) },
                    inFlightTaskIds = sharedInFlightTaskIds
                )
                val outcome = handler.handleCompleteTap(taskId)
                if (outcome == WidgetCompletionOutcome.COMPLETED) {
                    // Cancels the debounced timer queued by TaskRepository and awaits the single
                    // serialized widget render before finishing PendingResult (prevents process freeze).
                    TaskWidgetProvider.refreshAllWidgetsNowAndAwait(appContext)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed to complete task $taskId from widget", e)
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        private const val TAG = "TaskWidgetActionRecv"
        private val receiverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val sharedInFlightTaskIds: MutableSet<Int> = ConcurrentHashMap.newKeySet()
    }
}
