package com.shieldhero.app

import com.shieldhero.app.domain.StrictModePolicy
import com.shieldhero.app.domain.UnlockDecision
import com.shieldhero.app.domain.UnlockRequest
import com.shieldhero.app.domain.UnlockRequests
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UnlockRequestsTest {
    private val min = 60_000L
    private val day = StrictModePolicy.COOLDOWN_MS
    private val window = StrictModePolicy.UNLOCK_WINDOW_MS
    private val now = 100 * day

    private fun decide(list: List<UnlockRequest>, key: String, at: Long = now, protectionOn: Boolean = true, strictUntil: Long = 0) =
        StrictModePolicy.evaluate(UnlockRequests.state(list, key, protectionOn, strictUntil, at), at)

    @Test fun serializeRoundTrips() {
        val list = listOf(
            UnlockRequest("Turn off protection", "Turn off protection", now, 0),
            UnlockRequest("pause", "Pause protection", 0, now + window),
        )
        assertEquals(list, UnlockRequests.parse(UnlockRequests.serialize(list)))
        assertEquals(emptyList<UnlockRequest>(), UnlockRequests.parse(""))
        assertEquals(emptyList<UnlockRequest>(), UnlockRequests.parse(null))
    }

    @Test fun tabsAndLineBreaksInFieldsCannotBreakTheFormat() {
        val list = listOf(UnlockRequest("a\tb", "Remove\nthe limit\tfor X", now))
        val back = UnlockRequests.parse(UnlockRequests.serialize(list))
        assertEquals(1, back.size)
        assertEquals("a b", back[0].key)
        assertEquals("Remove the limit for X", back[0].label)
    }

    @Test fun brokenLinesAreSkipped() {
        val raw = "x\t0\tk\tl\n5\t0\t\tlabel\n7\tnope\tk\tl\n1\t2\tgood\tGood"
        assertEquals(listOf(UnlockRequest("good", "Good", 1, 2)), UnlockRequests.parse(raw))
    }

    @Test fun aRequestUnlocksOnlyItsOwnChange() {
        val list = UnlockRequests.start(emptyList(), "Loosen Instagram", "Loosen the limit for Instagram", now - day)
        assertEquals(UnlockDecision.Allowed, decide(list, "Loosen Instagram"))
        assertEquals(UnlockDecision.ChallengeRequired, decide(list, "Turn off protection"))
        assertEquals(UnlockDecision.ChallengeRequired, decide(list, UnlockRequests.PAUSE_KEY))
    }

    @Test fun waitingThenReadyThenExpired() {
        val list = UnlockRequests.start(emptyList(), "k", "K", now)
        assertEquals(UnlockDecision.CooldownRunning(day), decide(list, "k"))
        assertEquals(UnlockDecision.Allowed, decide(list, "k", now + day))
        assertEquals(UnlockDecision.Allowed, decide(list, "k", now + day + StrictModePolicy.COOLDOWN_GRACE_MS))
        assertEquals(UnlockDecision.ChallengeRequired, decide(list, "k", now + day + StrictModePolicy.COOLDOWN_GRACE_MS + 1))
    }

    @Test fun protectionOffAllowsEverything() {
        assertEquals(UnlockDecision.Allowed, decide(emptyList(), "anything", protectionOn = false))
    }

    @Test fun strictModeBeatsRequestsAndWindows() {
        val until = now + StrictModePolicy.STRICT_LOCK_MS
        val ready = UnlockRequests.start(emptyList(), "k", "K", now - day)
        val open = UnlockRequests.openWindow(emptyList(), "k", now + window)
        assertEquals(UnlockDecision.LockedUntil(until), decide(ready, "k", strictUntil = until))
        assertEquals(UnlockDecision.LockedUntil(until), decide(open, "k", strictUntil = until))
        assertEquals(UnlockDecision.LockedUntil(until), decide(emptyList(), "k", protectionOn = false, strictUntil = until))
    }

    @Test fun grantUsesTheRequestAndOpensAWindowForThatChangeOnly() {
        val list = UnlockRequests.start(emptyList(), "k", "K", now - day)
        val granted = UnlockRequests.grant(list, "k", now, now + window)
        assertEquals(UnlockDecision.Allowed, decide(granted, "k"))
        assertEquals(UnlockDecision.ChallengeRequired, decide(granted, "other"))
        // Window over: the request is gone, so the next time needs a new one.
        assertEquals(UnlockDecision.ChallengeRequired, decide(granted, "k", now + window))
        assertEquals(emptyList<UnlockRequest>(), UnlockRequests.prune(granted, now + window))
        assertEquals(emptyList<UnlockRequest>(), UnlockRequests.visible(granted, now))
    }

    @Test fun grantWithoutAReadyRequestUsesNothing() {
        val waiting = UnlockRequests.start(emptyList(), "k", "K", now)
        val granted = UnlockRequests.grant(waiting, "other", now, now + window)
        assertEquals(now, granted.first { it.key == "k" }.requestedAt)
    }

    @Test fun cancelEndsOnlyThatRequest() {
        var list = UnlockRequests.start(emptyList(), "a", "A", now)
        list = UnlockRequests.start(list, "b", "B", now)
        list = UnlockRequests.cancel(list, "a", now)
        assertEquals(listOf("b"), list.map { it.key })
        assertEquals(listOf("b"), UnlockRequests.remove(UnlockRequests.start(list, "c", "C", now), "c").map { it.key })
    }

    @Test fun restartingKeepsOneEntryPerChange() {
        var list = UnlockRequests.start(emptyList(), "a", "A", now - 5 * min)
        list = UnlockRequests.start(list, "a", "A again", now)
        assertEquals(1, list.size)
        assertEquals(now, list[0].requestedAt)
        assertEquals("A again", list[0].label)
    }

    @Test fun oldRequestBecomesAnyOneChangeUsableOnce() {
        val list = UnlockRequests.withLegacy(emptyList(), now - day)
        assertEquals(UnlockRequests.ANY_KEY, list.single().key)
        assertEquals(UnlockRequests.ANY_LABEL, list.single().label)
        // Not added twice, and nothing when there was no old request.
        assertEquals(list, UnlockRequests.withLegacy(list, now - day))
        assertEquals(emptyList<UnlockRequest>(), UnlockRequests.withLegacy(emptyList(), 0))
        // Ready: any change may use it, but only one.
        assertEquals(UnlockDecision.Allowed, decide(list, "x"))
        assertEquals(UnlockDecision.Allowed, decide(list, "y"))
        val used = UnlockRequests.grant(list, "x", now, now + window)
        assertEquals(UnlockDecision.Allowed, decide(used, "x"))
        assertEquals(UnlockDecision.ChallengeRequired, decide(used, "y"))
        assertTrue(used.none { it.key == UnlockRequests.ANY_KEY })
    }

    @Test fun waitingOldRequestDoesNotBlockAChangeFromGettingItsOwn() {
        val list = UnlockRequests.withLegacy(emptyList(), now - 2 * min)
        // It still decides (and can be cancelled from) a change that has no request of its own.
        assertEquals(UnlockDecision.CooldownRunning(day - 2 * min), decide(list, "x"))
        assertEquals(emptyList<UnlockRequest>(), UnlockRequests.cancel(list, "x", now))
        // A change's own ready request is used before the "any" one.
        val both = UnlockRequests.start(UnlockRequests.withLegacy(emptyList(), now - day), "x", "X", now - day)
        val used = UnlockRequests.grant(both, "x", now, now + window)
        assertTrue(used.any { it.key == UnlockRequests.ANY_KEY && it.pending })
    }

    @Test fun undoWindowOpensWithoutUsingARequest() {
        val waiting = UnlockRequests.start(emptyList(), "focus:stop", "Stop focus session", now)
        val opened = UnlockRequests.openWindow(waiting, "focus:stop", now + window)
        assertEquals(UnlockDecision.Allowed, decide(opened, "focus:stop"))
        assertEquals(now, opened.single().requestedAt)
        assertEquals(UnlockDecision.CooldownRunning(day - window), decide(opened, "focus:stop", now + window))
    }

    @Test fun pruneDropsExpiredAndKeepsWaiting() {
        val old = UnlockRequest("old", "Old", now - 2 * day - 1)
        val waiting = UnlockRequest("w", "W", now)
        assertEquals(listOf(waiting), UnlockRequests.prune(listOf(old, waiting), now))
        assertNull(UnlockRequests.applicable(emptyList(), "k", now))
    }
}
