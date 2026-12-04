package com.aryanmaheshwari.taskmanager.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.aryanmaheshwari.taskmanager.utils.TaskDateClassifier
import java.util.TimeZone

/**
 * Lightweight local calendar-day + timezone fingerprint used to avoid redundant widget
 * refreshes on [com.aryanmaheshwari.taskmanager.MainActivity.onResume].
 */
data class LocalDateTimezoneStamp(
    val localEpochDay: Long,
    val timeZoneId: String
)

/**
 * Manages lifecycle-safe, permission-free midnight refresh scheduling for home screen widgets.
 *
 * Uses [AlarmManager.setWindow] with [AlarmManager.RTC] (non-waking, 15-minute inexact window)
 * so it works across API 24–36 without requiring `SCHEDULE_EXACT_ALARM` or waking sleeping devices.
 */
object TaskWidgetScheduleHelper {

    const val ACTION_MIDNIGHT_REFRESH = "com.aryanmaheshwari.taskmanager.widget.ACTION_MIDNIGHT_REFRESH"
    const val MIDNIGHT_WINDOW_MILLIS = 15L * 60L * 1000L // 15-minute battery-friendly window
    private const val REQUEST_CODE_MIDNIGHT_ALARM = 9_001

    /**
     * Computes epoch milliseconds for the next local calendar midnight (`00:00:00.000` tomorrow)
     * in [timeZone], safely handling 23-hour spring-forward and 25-hour fall-back DST days.
     */
    fun computeNextMidnightMillis(
        nowMillis: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): Long = TaskDateClassifier.startOfLocalDayOffset(
        epochMillis = nowMillis,
        offsetDays = 1,
        timeZone = timeZone
    )

    fun currentDateTimezoneStamp(
        nowMillis: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): LocalDateTimezoneStamp = LocalDateTimezoneStamp(
        localEpochDay = TaskDateClassifier.localEpochDay(nowMillis, timeZone),
        timeZoneId = timeZone.id
    )

    fun shouldRefreshForDateOrTimezoneChange(
        lastRenderedStamp: LocalDateTimezoneStamp?,
        nowMillis: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): Boolean {
        val current = currentDateTimezoneStamp(nowMillis, timeZone)
        return lastRenderedStamp == null || lastRenderedStamp != current
    }

    /**
     * Schedules an inexact non-waking midnight refresh alarm using [AlarmManager.setWindow].
     * Replaces any existing midnight alarm for this app.
     */
    fun scheduleNextMidnightRefresh(
        context: Context,
        nowMillis: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ) {
        val appContext = context.applicationContext
        val alarmManager = appContext.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val triggerAtMillis = computeNextMidnightMillis(nowMillis, timeZone)
        val pendingIntent = createMidnightPendingIntent(appContext)
        alarmManager.setWindow(
            AlarmManager.RTC,
            triggerAtMillis,
            MIDNIGHT_WINDOW_MILLIS,
            pendingIntent
        )
    }

    /**
     * Cancels any scheduled midnight refresh alarm (called when the last widget is removed).
     */
    fun cancelMidnightRefresh(context: Context) {
        val appContext = context.applicationContext
        val alarmManager = appContext.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val existing = PendingIntent.getBroadcast(
            appContext,
            REQUEST_CODE_MIDNIGHT_ALARM,
            createMidnightIntent(appContext),
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        ) ?: return
        alarmManager.cancel(existing)
        existing.cancel()
    }

    internal fun createMidnightIntent(context: Context): Intent =
        Intent(context, TaskWidgetProvider::class.java).apply {
            action = ACTION_MIDNIGHT_REFRESH
        }

    private fun createMidnightPendingIntent(context: Context): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            REQUEST_CODE_MIDNIGHT_ALARM,
            createMidnightIntent(context),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
}
