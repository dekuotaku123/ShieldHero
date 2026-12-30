package com.shieldhero.app

import com.shieldhero.app.services.UsageTracker
import org.junit.Assert.assertEquals
import org.junit.Test

class UsageLedgerTest {
    private val min = 60_000L

    @Test fun reinstallDoesNotResetTodaysTime() {
        var total = UsageTracker.nextTotal(-1, 0, 10 * min) // first reading: 10 min used
        assertEquals(10 * min, total)
        total = UsageTracker.nextTotal(total, 10 * min, 25 * min) // kept using it
        assertEquals(25 * min, total)
        // App uninstalled and reinstalled: Android's count starts again from zero, then 3 more minutes.
        total = UsageTracker.nextTotal(total, 25 * min, 3 * min)
        assertEquals(28 * min, total)
        total = UsageTracker.nextTotal(total, 3 * min, 8 * min)
        assertEquals(33 * min, total)
    }

    @Test fun limitStillRunsOutWithoutUsageAccess() {
        assertEquals(180 * min, UsageTracker.appMs(systemMs = 0, timedMs = 180 * min))
        // Both counts cover the same time: never added together.
        assertEquals(100 * min, UsageTracker.appMs(systemMs = 100 * min, timedMs = 90 * min))
    }

    @Test fun sameReadingAddsNothing() {
        assertEquals(12 * min, UsageTracker.nextTotal(12 * min, 12 * min, 12 * min))
    }
}
