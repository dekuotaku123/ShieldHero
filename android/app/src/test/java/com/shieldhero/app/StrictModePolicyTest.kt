package com.shieldhero.app

import com.shieldhero.app.domain.PartnerCodes
import com.shieldhero.app.domain.ProtectionState
import com.shieldhero.app.domain.StrictModePolicy
import com.shieldhero.app.domain.UnlockDecision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class StrictModePolicyTest {
    private val min = 60_000L
    private val day = StrictModePolicy.COOLDOWN_MS
    private fun state(
        protectionOn: Boolean = true,
        strictUntil: Long = 0,
        requestedAt: Long = 0,
        unlockedUntil: Long = 0,
    ) = ProtectionState(protectionOn, strictUntil, requestedAt, unlockedUntil)

    @Test fun protectionOffNeedsNothing() {
        assertEquals(UnlockDecision.Allowed, StrictModePolicy.evaluate(state(protectionOn = false), 0))
    }

    @Test fun normalModeNeedsLinesThenOneDay() {
        val now = 100 * day
        assertEquals("one day exactly", 24 * 60 * min, day)
        assertEquals(UnlockDecision.ChallengeRequired, StrictModePolicy.evaluate(state(), now))
        assertEquals(UnlockDecision.CooldownRunning(day - 4 * min), StrictModePolicy.evaluate(state(requestedAt = now - 4 * min), now))
        assertEquals(UnlockDecision.CooldownRunning(1), StrictModePolicy.evaluate(state(requestedAt = now - day + 1), now))
        assertEquals(UnlockDecision.Allowed, StrictModePolicy.evaluate(state(requestedAt = now - day), now))
        // Unused for longer than the grace window: type the lines again.
        val stale = now - day - StrictModePolicy.COOLDOWN_GRACE_MS - 1
        assertEquals(UnlockDecision.ChallengeRequired, StrictModePolicy.evaluate(state(requestedAt = stale), now))
    }

    @Test fun strictModeLocksTwoDaysWithNoWayAround() {
        val now = 100 * day
        assertEquals(48 * 60 * min, StrictModePolicy.STRICT_LOCK_MS)
        val until = now + StrictModePolicy.STRICT_LOCK_MS
        assertEquals(UnlockDecision.LockedUntil(until), StrictModePolicy.evaluate(state(strictUntil = until), now))
        // A finished cooldown doesn't help, and neither does protection being off.
        assertEquals(UnlockDecision.LockedUntil(until), StrictModePolicy.evaluate(state(strictUntil = until, requestedAt = now - day), now))
        assertEquals(UnlockDecision.LockedUntil(until), StrictModePolicy.evaluate(state(protectionOn = false, strictUntil = until), now))
        // After two days, normal-mode rules apply again.
        assertEquals(UnlockDecision.ChallengeRequired, StrictModePolicy.evaluate(state(strictUntil = until), until))
    }

    @Test fun windowAfterTheWaitIsOneDay() {
        val now = 100 * day
        assertEquals(24 * 60 * min, StrictModePolicy.COOLDOWN_GRACE_MS)
        // 23 hours after the wait ended: still allowed. A day and a minute after: type again.
        assertEquals(UnlockDecision.Allowed, StrictModePolicy.evaluate(state(requestedAt = now - day - 23 * 60 * min), now))
        assertEquals(UnlockDecision.ChallengeRequired, StrictModePolicy.evaluate(state(requestedAt = now - 2 * day - min), now))
    }

    @Test fun strictModeSurvivesTheUpdate() {
        val now = 100 * day
        // Was off: nothing to carry over.
        assertEquals(null, StrictModePolicy.migratedStrictUntil(false, 0, now))
        // Had an end date: it keeps that date.
        assertEquals(now + 5 * 60 * min, StrictModePolicy.migratedStrictUntil(true, now + 5 * 60 * min, now))
        // Was on with no end date: the two days start now, so it doesn't switch off.
        assertEquals(now + StrictModePolicy.STRICT_LOCK_MS, StrictModePolicy.migratedStrictUntil(true, 0, now))
    }

    @Test fun unlockWindowAllows() {
        assertEquals(UnlockDecision.Allowed, StrictModePolicy.evaluate(state(unlockedUntil = 100), 99))
        assertEquals(UnlockDecision.ChallengeRequired, StrictModePolicy.evaluate(state(unlockedUntil = 100), 100))
    }

    @Test fun strictModeBeatsAnOpenWindow() {
        val now = 100 * day
        val until = now + StrictModePolicy.STRICT_LOCK_MS
        assertEquals(UnlockDecision.LockedUntil(until), StrictModePolicy.evaluate(state(strictUntil = until, unlockedUntil = now + 5 * min), now))
    }

    @Test fun challengeIsAtLeast200Words() {
        repeat(20) { seed ->
            val text = StrictModePolicy.generateChallenge(random = Random(seed))
            assertTrue("seed $seed", StrictModePolicy.wordCount(text) >= 200)
        }
        assertTrue(StrictModePolicy.wordCount(StrictModePolicy.generateChallenge(800, Random(1))) >= 800) // more than the pool: repeats
        val text = StrictModePolicy.generateChallenge(random = Random(42))
        assertTrue(StrictModePolicy.isChallengeSatisfied(text, "  " + text.replace(" ", "  \n") + " "))
        assertFalse(StrictModePolicy.isChallengeSatisfied(text, text.lowercase()))
        assertFalse(StrictModePolicy.isChallengeSatisfied(text, text.dropLast(1)))
        assertFalse(StrictModePolicy.isChallengeSatisfied("", ""))
    }

    @Test fun pastingIsRefused() {
        val text = StrictModePolicy.generateChallenge(random = Random(7))
        assertEquals("a paste of the whole text is dropped", "", StrictModePolicy.acceptChallengeEdit("", text))
        assertEquals("I am", StrictModePolicy.acceptChallengeEdit("I am", "I am" + " choosing to turn off my protection"))
        assertEquals("typing a letter is fine", "I a", StrictModePolicy.acceptChallengeEdit("I ", "I a"))
        assertEquals("a swiped word is fine", "I responsibility", StrictModePolicy.acceptChallengeEdit("I ", "I responsibility"))
        assertEquals("deleting is fine", "", StrictModePolicy.acceptChallengeEdit(text, ""))
    }

    @Test fun readerFollowsTheTyping() {
        val e = "I can feel the urge.\nThis will pass."
        assertEquals(0, StrictModePolicy.matchedWords(e, ""))
        assertEquals(1, StrictModePolicy.matchedWords(e, "I ca")) // "ca" is still being typed
        assertEquals(2, StrictModePolicy.matchedWords(e, "I can "))
        assertEquals(2, StrictModePolicy.matchedWords(e, "I can fele the ")) // stops at the mistake
        assertEquals(listOf(0..0, 2..4), StrictModePolicy.wordRanges("I can").toList())
    }

    @Test fun progressCountsCorrectWords() {
        val e = "I can feel the urge.\nThis will pass."
        assertEquals(0, StrictModePolicy.correctWordsSoFar(e, ""))
        assertEquals(2, StrictModePolicy.correctWordsSoFar(e, "I ca"))
        assertEquals(5, StrictModePolicy.correctWordsSoFar(e, "I can feel the urge. "))
        assertEquals(-1, StrictModePolicy.correctWordsSoFar(e, "I cna "))
        assertEquals(8, StrictModePolicy.correctWordsSoFar(e, "I can feel the urge. This will pass."))
    }

    @Test fun partnerApprovalHash() {
        val code = PartnerCodes.generate()
        assertTrue(code.matches(Regex("^[A-Z2-9]{4}-[A-Z2-9]{4}$")))
        val salt = PartnerCodes.newSalt()
        val hash = PartnerCodes.hash(code, salt)
        assertEquals(64, hash.length)
        assertTrue(PartnerCodes.verify(code, salt, hash))
        assertTrue(PartnerCodes.verify(code.lowercase().replace("-", " "), salt, hash))
        assertFalse(PartnerCodes.verify("AAAA-AAAA", salt, hash))
        assertFalse(PartnerCodes.verify("", salt, hash))
        assertNotEquals(hash, PartnerCodes.hash(code, PartnerCodes.newSalt())) // salted
    }

    @Test fun locksAreCappedAtTwoDays() {
        val now = 1_000_000L
        val twoDays = 48 * 3_600_000L
        assertEquals(now + twoDays, StrictModePolicy.clampLockUntil(now + 30L * 24 * 3_600_000L, now))
        assertEquals(now + 3_600_000L, StrictModePolicy.clampLockUntil(now + 3_600_000L, now))
        assertEquals(48 * 60, StrictModePolicy.clampPartnerEmergencyMinutes(72 * 60))
        assertEquals(60, StrictModePolicy.clampPartnerEmergencyMinutes(5))
    }
}
