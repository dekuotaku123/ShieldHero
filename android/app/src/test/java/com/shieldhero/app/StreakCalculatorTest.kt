package com.shieldhero.app

import com.shieldhero.app.domain.StreakCalculator
import com.shieldhero.app.domain.StreakPeriod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StreakCalculatorTest {
    private val day = 86_400_000L
    private val hour = 3_600_000L

    @Test fun elapsedAndBreakdown() {
        val ms = 2 * day + 3 * hour + 4 * 60_000 + 5_000
        val b = StreakCalculator.breakdown(StreakCalculator.elapsed(1_000, 1_000 + ms))
        assertEquals(2, b.days); assertEquals(3, b.hours); assertEquals(4, b.minutes); assertEquals(5, b.seconds)
        assertEquals(0, StreakCalculator.elapsed(10_000, 5_000)) // clock went backwards
    }

    @Test fun milestones() {
        assertEquals(emptyList<Int>(), StreakCalculator.reachedMilestones(23 * hour))
        assertEquals(listOf(1, 3, 7), StreakCalculator.reachedMilestones(8 * day))
        assertEquals(14, StreakCalculator.nextMilestone(8 * day))
        assertNull(StreakCalculator.nextMilestone(400 * day))
        assertEquals(listOf(7), StreakCalculator.newlyReached(7 * day - 1, 7 * day))
        assertEquals(0.5f, StreakCalculator.progressToNext(5 * day), 0.001f) // 3 -> 7
    }

    @Test fun relapsePreservesLongest() {
        val periods = listOf(
            StreakPeriod(1, 0, 10 * day),           // 10 days
            StreakPeriod(2, 10 * day, null),        // running
        )
        val now = 13 * day
        assertEquals(10 * day, StreakCalculator.longest(periods, now))
        val after = StreakCalculator.relapse(periods, now)
        assertEquals(3, after.size)
        assertEquals(now, after[1].endedAt)
        assertEquals(now, StreakCalculator.current(after)!!.startedAt)
        assertEquals(10 * day, StreakCalculator.longest(after, now + hour))
        // A new long streak eventually beats the old record.
        assertTrue(StreakCalculator.longest(after, now + 11 * day) > 10 * day)
    }
}
