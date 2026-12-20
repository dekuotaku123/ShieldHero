package com.shieldhero.app.domain

import com.shieldhero.app.domain.model.WeeklySchedule
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/** Pure evaluation of weekly recurring schedules (supports overnight wrap-around). */
object ScheduleEvaluator {
    const val ALL_DAYS = 0b1111111
    const val WEEKDAYS = 0b0011111
    const val WEEKEND = 0b1100000

    fun bit(day: DayOfWeek): Int = 1 shl (day.value - 1)

    fun hasDay(mask: Int, day: DayOfWeek): Boolean = mask and bit(day) != 0

    fun isActive(schedule: WeeklySchedule, at: LocalDateTime): Boolean {
        if (!schedule.enabled || schedule.daysMask and ALL_DAYS == 0) return false
        val minute = at.hour * 60 + at.minute
        val today = at.dayOfWeek
        val yesterday = today.minus(1)
        val start = schedule.startMinute
        val end = schedule.endMinute
        return when {
            start == end -> hasDay(schedule.daysMask, today) // whole day
            start < end -> hasDay(schedule.daysMask, today) && minute >= start && minute < end
            else -> (hasDay(schedule.daysMask, today) && minute >= start) ||
                (hasDay(schedule.daysMask, yesterday) && minute < end)
        }
    }

    fun isActive(schedule: WeeklySchedule, instant: Instant, zone: ZoneId): Boolean =
        isActive(schedule, LocalDateTime.ofInstant(instant, zone))

    fun activeProfileIds(schedules: Collection<WeeklySchedule>, at: LocalDateTime): Set<Long> =
        schedules.filter { isActive(it, at) }.mapTo(HashSet()) { it.profileId }

    fun formatMinute(minute: Int): String = "%02d:%02d".format(minute / 60, minute % 60)

    fun describeDays(mask: Int): String = when (mask and ALL_DAYS) {
        ALL_DAYS -> "Every day"
        WEEKDAYS -> "Weekdays"
        WEEKEND -> "Weekends"
        0 -> "No days"
        else -> DayOfWeek.entries.filter { hasDay(mask, it) }
            .joinToString(" ") { it.name.take(1) + it.name.substring(1, 3).lowercase() }
    }
}
