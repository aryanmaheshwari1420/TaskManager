package com.aryanmaheshwari.taskmanager.utils

import java.text.ParsePosition
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Classification of a task's due date relative to the device's current local calendar day.
 */
enum class DueDateBucket {
    NONE,
    OVERDUE,
    TODAY,
    UPCOMING
}

/**
 * Timezone- and DST-safe local calendar date classifier and formatter.
 *
 * Uses [Calendar] calendar-field arithmetic (`add(Calendar.DAY_OF_YEAR, 1)`) instead of
 * adding fixed 24-hour intervals so 23-hour spring-forward and 25-hour fall-back DST
 * transitions and timezone changes are handled accurately down to API 24.
 */
object TaskDateClassifier {

    /**
     * Returns epoch milliseconds for 00:00:00.000 of the local calendar date containing [epochMillis].
     */
    fun startOfLocalDay(
        epochMillis: Long,
        timeZone: TimeZone = TimeZone.getDefault()
    ): Long {
        val cal = Calendar.getInstance(timeZone).apply {
            timeInMillis = epochMillis
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        return cal.timeInMillis
    }

    /**
     * Returns epoch milliseconds for 00:00:00.000 of the calendar day [offsetDays] from [epochMillis]
     * in [timeZone] using true calendar-day arithmetic (DST-safe).
     */
    fun startOfLocalDayOffset(
        epochMillis: Long,
        offsetDays: Int,
        timeZone: TimeZone = TimeZone.getDefault()
    ): Long {
        val cal = Calendar.getInstance(timeZone).apply {
            timeInMillis = epochMillis
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            if (offsetDays != 0) {
                add(Calendar.DAY_OF_YEAR, offsetDays)
            }
        }
        return cal.timeInMillis
    }

    /**
     * Classifies [dueDateMillis] against [nowMillis] in [timeZone]:
     * - `null` -> [DueDateBucket.NONE]
     * - `< todayStart` -> [DueDateBucket.OVERDUE]
     * - `[todayStart, tomorrowStart)` -> [DueDateBucket.TODAY]
     * - `>= tomorrowStart` -> [DueDateBucket.UPCOMING]
     */
    fun classify(
        dueDateMillis: Long?,
        nowMillis: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): DueDateBucket {
        if (dueDateMillis == null) return DueDateBucket.NONE
        val todayStart = startOfLocalDay(nowMillis, timeZone)
        val tomorrowStart = startOfLocalDayOffset(nowMillis, 1, timeZone)
        return when {
            dueDateMillis < todayStart -> DueDateBucket.OVERDUE
            dueDateMillis < tomorrowStart -> DueDateBucket.TODAY
            else -> DueDateBucket.UPCOMING
        }
    }

    /**
     * Converts [epochMillis] in [timeZone] into a timezone- and DST-invariant local epoch day index
     * (`days since 1970-01-01` for that local calendar date).
     */
    fun localEpochDay(
        epochMillis: Long,
        timeZone: TimeZone = TimeZone.getDefault()
    ): Long {
        val localCal = Calendar.getInstance(timeZone).apply {
            timeInMillis = epochMillis
        }
        val utcCal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            clear()
            set(
                localCal.get(Calendar.YEAR),
                localCal.get(Calendar.MONTH),
                localCal.get(Calendar.DAY_OF_MONTH)
            )
        }
        return utcCal.timeInMillis / 86_400_000L
    }

    /**
     * Computes exact local calendar-day difference (`targetDay - baseDay`) in [timeZone].
     * Positive = future days, 0 = same local day, negative = overdue days.
     */
    fun localCalendarDaysBetween(
        baseMillis: Long,
        targetMillis: Long,
        timeZone: TimeZone = TimeZone.getDefault()
    ): Int = (localEpochDay(targetMillis, timeZone) - localEpochDay(baseMillis, timeZone)).toInt()

    /**
     * Formats a clear date group header for the Upcoming view
     * (e.g., `"Tomorrow"`, `"Monday, 5 December"`, `"Friday, 1 January 2027"`).
     */
    fun formatUpcomingDateHeader(
        dueDateMillis: Long,
        nowMillis: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault(),
        locale: Locale = Locale.getDefault()
    ): String {
        val daysDiff = localCalendarDaysBetween(nowMillis, dueDateMillis, timeZone)
        if (daysDiff == 1) return "Tomorrow"

        val nowYear = Calendar.getInstance(timeZone).apply { timeInMillis = nowMillis }.get(Calendar.YEAR)
        val dueYear = Calendar.getInstance(timeZone).apply { timeInMillis = dueDateMillis }.get(Calendar.YEAR)
        val pattern = if (dueYear == nowYear) "EEEE, d MMMM" else "EEEE, d MMMM yyyy"
        return SimpleDateFormat(pattern, locale).apply {
            this.timeZone = timeZone
        }.format(Date(dueDateMillis))
    }

    /**
     * Formats a clear due-date badge label for task cards (highlighting Today, Tomorrow, and overdue age).
     */
    fun formatDueBadge(
        dueDateMillis: Long,
        nowMillis: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault(),
        locale: Locale = Locale.getDefault()
    ): String {
        val daysDiff = localCalendarDaysBetween(nowMillis, dueDateMillis, timeZone)
        val shortDate = SimpleDateFormat("MMM d", locale).apply {
            this.timeZone = timeZone
        }.format(Date(dueDateMillis))
        return when {
            daysDiff == 0 -> "Today"
            daysDiff == 1 -> "Tomorrow"
            daysDiff == -1 -> "Yesterday"
            daysDiff < -1 -> "${-daysDiff}d overdue • $shortDate"
            else -> shortDate
        }
    }

    /**
     * Strictly parses exact date strings (e.g., `"MMM dd, yyyy"`, `"yyyy-MM-dd"`, `"yyyy-MM-dd HH:mm"`)
     * into local epoch milliseconds. Does NOT resolve relative words like "tomorrow" because
     * stored legacy strings do not carry an anchor date.
     */
    fun parseAbsoluteDueDate(
        rawDue: String?,
        timeZone: TimeZone = TimeZone.getDefault(),
        locale: Locale = Locale.getDefault()
    ): Long? {
        val candidate = rawDue?.trim().orEmpty()
        if (candidate.isEmpty() || candidate.equals("null", ignoreCase = true)) return null

        val dateOnlyPatterns = listOf(
            "MMM dd, yyyy" to locale,
            "MMM dd, yyyy" to Locale.US,
            "MMM d, yyyy" to locale,
            "MMM d, yyyy" to Locale.US,
            "yyyy-MM-dd" to Locale.US
        )
        for ((pattern, loc) in dateOnlyPatterns) {
            val sdf = SimpleDateFormat(pattern, loc).apply {
                isLenient = false
                this.timeZone = timeZone
            }
            val pos = ParsePosition(0)
            val parsed = sdf.parse(candidate, pos)
            if (parsed != null && pos.index == candidate.length) {
                return startOfLocalDay(parsed.time, timeZone)
            }
        }

        val dateTimePatterns = listOf(
            "yyyy-MM-dd HH:mm" to Locale.US,
            "yyyy-MM-dd'T'HH:mm" to Locale.US
        )
        for ((pattern, loc) in dateTimePatterns) {
            val sdf = SimpleDateFormat(pattern, loc).apply {
                isLenient = false
                this.timeZone = timeZone
            }
            val pos = ParsePosition(0)
            val parsed = sdf.parse(candidate, pos)
            if (parsed != null && pos.index == candidate.length) {
                return parsed.time
            }
        }

        return null
    }

    /**
     * Parses newly entered or newly AI-generated due dates (absolute OR relative phrases like
     * `"today"`, `"aaj"`, `"tomorrow"`, `"kal"`, `"in 3 days"`, `"next monday"`) anchored to [nowMillis].
     */
    fun parseDueDateAtCreation(
        rawDue: String?,
        nowMillis: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault(),
        locale: Locale = Locale.getDefault()
    ): Long? {
        val candidate = rawDue?.trim().orEmpty()
        if (candidate.isEmpty() || candidate.equals("null", ignoreCase = true)) return null

        parseAbsoluteDueDate(candidate, timeZone, locale)?.let { return it }

        val lower = candidate.lowercase(Locale.US)
        return when {
            lower == "today" || lower.startsWith("today ") || lower == "aaj" || lower.startsWith("aaj ") ->
                startOfLocalDay(nowMillis, timeZone)

            lower == "tomorrow" || lower.startsWith("tomorrow ") || lower == "kal" || lower.startsWith("kal ") ->
                startOfLocalDayOffset(nowMillis, 1, timeZone)

            lower == "day after tomorrow" || lower == "parson" ->
                startOfLocalDayOffset(nowMillis, 2, timeZone)

            else -> {
                val inDaysMatch = Regex("""^in\s+(\d{1,3})\s+days?$""").matchEntire(lower)
                if (inDaysMatch != null) {
                    val days = inDaysMatch.groupValues[1].toIntOrNull()
                    if (days != null && days >= 0) {
                        return startOfLocalDayOffset(nowMillis, days, timeZone)
                    }
                }
                val nextWeekdayMatch = Regex("""^(?:next\s+)?(sunday|monday|tuesday|wednesday|thursday|friday|saturday)$""")
                    .matchEntire(lower)
                if (nextWeekdayMatch != null) {
                    val targetDow = when (nextWeekdayMatch.groupValues[1]) {
                        "sunday" -> Calendar.SUNDAY
                        "monday" -> Calendar.MONDAY
                        "tuesday" -> Calendar.TUESDAY
                        "wednesday" -> Calendar.WEDNESDAY
                        "thursday" -> Calendar.THURSDAY
                        "friday" -> Calendar.FRIDAY
                        "saturday" -> Calendar.SATURDAY
                        else -> return null
                    }
                    val cal = Calendar.getInstance(timeZone).apply {
                        timeInMillis = startOfLocalDay(nowMillis, timeZone)
                    }
                    val currentDow = cal.get(Calendar.DAY_OF_WEEK)
                    var delta = (targetDow - currentDow + 7) % 7
                    if (delta == 0) delta = 7
                    cal.add(Calendar.DAY_OF_YEAR, delta)
                    return cal.timeInMillis
                }
                null
            }
        }
    }
}
