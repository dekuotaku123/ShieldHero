package com.shieldhero.app

import com.shieldhero.app.domain.ForegroundTime
import com.shieldhero.app.domain.ForegroundTime.Event
import com.shieldhero.app.domain.ForegroundTime.Type.*
import com.shieldhero.app.services.UsageTracker
import org.junit.Assert.assertEquals
import org.junit.Test

class ForegroundTimeTest {
    private val ig = "com.instagram.android"
    private fun total(now: Long, vararg e: Event) = ForegroundTime.totals(e.asSequence(), 0L, now)[ig] ?: 0L

    @Test fun lateStopOfThePreviousScreenDoesNotEndTheNewOne() = assertEquals(
        995L,
        total(2_000, Event(RESUMED, ig, "A", 0), Event(PAUSED, ig, "A", 100), Event(RESUMED, ig, "B", 105),
            Event(STOPPED, ig, "A", 110), Event(PAUSED, ig, "B", 1_000)),
    )

    @Test fun lateStopWithTheSameActivityClass() = assertEquals(
        995L,
        total(2_000, Event(RESUMED, ig, "A", 0), Event(PAUSED, ig, "A", 100), Event(RESUMED, ig, "A", 105),
            Event(STOPPED, ig, "A", 110), Event(PAUSED, ig, "A", 1_000)),
    )

    @Test fun runningSessionCounts() = assertEquals(1_500L, total(2_000, Event(RESUMED, ig, "A", 500)))

    @Test fun openSinceBeforeMidnightCountsFromMidnight() =
        assertEquals(300L, total(2_000, Event(PAUSED, ig, "A", 300), Event(STOPPED, ig, "A", 310)))

    @Test fun stopWithoutPauseEndsTheSession() =
        assertEquals(400L, total(2_000, Event(RESUMED, ig, "A", 100), Event(STOPPED, ig, "A", 500)))

    @Test fun phoneOffEndsTheSession() =
        assertEquals(400L, total(2_000, Event(RESUMED, ig, "A", 100), Event(DEVICE_OFF, "android", "", 500)))

    @Test fun chatsFreeCountsEverythingNotSeenAsChat() {
        // Nothing timed by ShieldHero (service off, or limit set later): all of Android's count is used.
        assertEquals(169L, UsageTracker.feedMs(systemMs = 169, chatMs = 0, timedFeedMs = 0))
        assertEquals(129L, UsageTracker.feedMs(systemMs = 169, chatMs = 40, timedFeedMs = 120))
        // No usage access: ShieldHero's own feed timer still works.
        assertEquals(50L, UsageTracker.feedMs(systemMs = 0, chatMs = 40, timedFeedMs = 50))
    }
}
