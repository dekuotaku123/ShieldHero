package com.shieldhero.app

import com.shieldhero.app.domain.ScheduleEvaluator
import com.shieldhero.app.domain.model.WeeklySchedule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

class ScheduleEvaluatorTest {
    // 2026-12-21 is a Monday.
    private fun at(day: Int, h: Int, m: Int) = LocalDateTime.of(2026, 12, 21 + day, h, m)
    private fun sched(start: String, end: String, mask: Int = ScheduleEvaluator.ALL_DAYS, profile: Long = 1, enabled: Boolean = true) =
        WeeklySchedule(0, profile, toMin(start), toMin(end), mask, enabled)
    private fun toMin(s: String) = s.substringBefore(':').toInt() * 60 + s.substringAfter(':').toInt()

    @Test fun sameDayRange() {
        val s = sched("09:00", "17:00")
        assertTrue(ScheduleEvaluator.isActive(s, at(0, 9, 0)))   // start inclusive
        assertTrue(ScheduleEvaluator.isActive(s, at(0, 16, 59)))
        assertFalse(ScheduleEvaluator.isActive(s, at(0, 17, 0))) // end exclusive
        assertFalse(ScheduleEvaluator.isActive(s, at(0, 8, 59)))
    }

    @Test fun overnightWrapAround() {
        val s = sched("22:00", "06:00", mask = ScheduleEvaluator.bit(DayOfWeek.MONDAY))
        assertTrue(ScheduleEvaluator.isActive(s, at(0, 23, 30)))  // Monday night
        assertTrue(ScheduleEvaluator.isActive(s, at(1, 5, 59)))   // early Tuesday belongs to Monday's run
        assertFalse(ScheduleEvaluator.isActive(s, at(1, 6, 0)))
        assertFalse(ScheduleEvaluator.isActive(s, at(1, 23, 0)))  // Tuesday not selected
        assertFalse(ScheduleEvaluator.isActive(s, at(0, 3, 0)))   // Monday early morning belongs to Sunday
    }

    @Test fun weekdayBitmask() {
        val s = sched("08:00", "18:00", mask = ScheduleEvaluator.WEEKDAYS)
        assertTrue(ScheduleEvaluator.isActive(s, at(4, 12, 0)))   // Friday
        assertFalse(ScheduleEvaluator.isActive(s, at(5, 12, 0)))  // Saturday
        assertEquals("Weekdays", ScheduleEvaluator.describeDays(ScheduleEvaluator.WEEKDAYS))
        assertEquals(0b1, ScheduleEvaluator.bit(DayOfWeek.MONDAY))
        assertEquals(0b1000000, ScheduleEvaluator.bit(DayOfWeek.SUNDAY))
    }

    @Test fun equalStartEndMeansAllDay() {
        val s = sched("00:00", "00:00", mask = ScheduleEvaluator.bit(DayOfWeek.WEDNESDAY))
        assertTrue(ScheduleEvaluator.isActive(s, at(2, 0, 0)))
        assertTrue(ScheduleEvaluator.isActive(s, at(2, 23, 59)))
        assertFalse(ScheduleEvaluator.isActive(s, at(3, 0, 0)))
    }

    @Test fun disabledOrEmptyNeverActive() {
        assertFalse(ScheduleEvaluator.isActive(sched("00:00", "23:59", enabled = false), at(0, 12, 0)))
        assertFalse(ScheduleEvaluator.isActive(sched("00:00", "23:59", mask = 0), at(0, 12, 0)))
    }

    @Test fun overlappingProfiles() {
        val list = listOf(sched("09:00", "12:00", profile = 1), sched("11:00", "14:00", profile = 2), sched("20:00", "21:00", profile = 3))
        assertEquals(setOf(1L, 2L), ScheduleEvaluator.activeProfileIds(list, at(0, 11, 30)))
        assertEquals(setOf(2L), ScheduleEvaluator.activeProfileIds(list, at(0, 12, 0)))
        assertEquals(emptySet<Long>(), ScheduleEvaluator.activeProfileIds(list, at(0, 15, 0)))
    }

    @Test fun timezoneSafe() {
        val s = sched("09:00", "10:00")
        val instant = Instant.parse("2026-12-21T03:45:00Z") // 09:15 in Asia/Kolkata, 03:45 in UTC
        assertTrue(ScheduleEvaluator.isActive(s, instant, ZoneId.of("Asia/Kolkata")))
        assertFalse(ScheduleEvaluator.isActive(s, instant, ZoneId.of("UTC")))
    }
}
