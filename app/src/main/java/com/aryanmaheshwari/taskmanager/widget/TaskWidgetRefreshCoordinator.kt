package com.aryanmaheshwari.taskmanager.widget

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.coroutineContext

/**
 * Thread-safe, debounced, single-flight refresh coordinator for home screen widgets.
 *
 * Guarantees:
 * - Rapid consecutive mutations coalesce within [debounceMillis] into a single refresh pass.
 * - [refreshMutex] prevents overlapping Room reads and out-of-order `RemoteViews` updates.
 * - Any mutation arriving while a render is in flight sets [dirty] = true and triggers a
 *   guaranteed trailing pass so the latest database state is always rendered.
 * - [refreshNowAndAwait] cancels any pending debounce timer (preventing duplicate refreshes)
 *   and suspends until the latest refresh pass finishes (safe for `BroadcastReceiver.goAsync()`).
 * - Short-circuits immediately when [hasActiveWidgets] returns `false`.
 */
class TaskWidgetRefreshCoordinator(
    private val scope: CoroutineScope,
    private val debounceMillis: Long = DEFAULT_DEBOUNCE_MILLIS,
    private val hasActiveWidgets: () -> Boolean,
    private val performRefresh: suspend () -> Unit
) {
    private val stateLock = Any()
    private val refreshMutex = Mutex()

    private var dirty: Boolean = false
    private var debounceJob: Job? = null

    /**
     * Requests a debounced widget refresh. Safe to call from any thread.
     */
    fun requestDebouncedRefresh() {
        if (!hasActiveWidgets()) return

        synchronized(stateLock) {
            dirty = true
            debounceJob?.cancel()
            debounceJob = scope.launch {
                if (debounceMillis > 0L) {
                    delay(debounceMillis)
                }
                drainRefreshLoop()
            }
        }
    }

    /**
     * Cancels any pending debounce delay and executes (or joins/chains after) a serialized
     * refresh immediately, suspending until the latest state has been rendered.
     */
    suspend fun refreshNowAndAwait() {
        if (!hasActiveWidgets()) {
            cancelPending()
            return
        }

        synchronized(stateLock) {
            dirty = true
            debounceJob?.cancel()
            debounceJob = null
        }

        drainRefreshLoop()
    }

    /**
     * Runs an ad-hoc widget update block (e.g., single-instance resize) serialized against
     * full refresh passes so stale renders cannot overwrite newer dimensions.
     */
    suspend fun runSerialized(block: suspend () -> Unit) {
        refreshMutex.withLock {
            block()
        }
    }

    /**
     * Cancels any queued debounced refresh and clears pending dirty state (e.g., when the
     * last widget instance is removed in `onDisabled`).
     */
    fun cancelPending() {
        synchronized(stateLock) {
            dirty = false
            debounceJob?.cancel()
            debounceJob = null
        }
    }

    internal fun hasPendingRefresh(): Boolean = synchronized(stateLock) {
        dirty || (debounceJob?.isActive == true)
    }

    private suspend fun drainRefreshLoop() {
        val currentJob = coroutineContext[Job]
        refreshMutex.withLock {
            while (true) {
                val shouldRun = synchronized(stateLock) {
                    if (!dirty) {
                        false
                    } else {
                        dirty = false
                        // Cancel any superseded debounce timer without cancelling ourselves
                        if (debounceJob !== currentJob) {
                            debounceJob?.cancel()
                        }
                        debounceJob = null
                        true
                    }
                }

                if (!shouldRun) break
                if (!hasActiveWidgets()) {
                    synchronized(stateLock) {
                        dirty = false
                    }
                    break
                }

                try {
                    performRefresh()
                } catch (e: CancellationException) {
                    throw e
                }
            }
        }
    }

    companion object {
        const val DEFAULT_DEBOUNCE_MILLIS = 150L
    }
}
