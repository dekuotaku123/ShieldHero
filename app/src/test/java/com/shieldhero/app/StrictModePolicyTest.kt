package com.shieldhero.app

import com.shieldhero.app.domain.PartnerCodes
import com.shieldhero.app.domain.ProtectionState
import com.shieldhero.app.domain.StrictModePolicy
import com.shieldhero.app.domain.UnlockDecision
import com.shieldhero.app.domain.model.UnlockMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class StrictModePolicyTest {
    private val min = 60_000L
    private fun state(
        mode: UnlockMode,
        strict: Boolean = true,
        cooldownMs: Long = 10 * min,
        commitmentUntil: Long = 0,
        requestedAt: Long = 0,
        unlockedUntil: Long = 0,
        partner: Boolean = false,
        partnerRequestedAt: Long = 0,
    ) = ProtectionState(strict, mode, cooldownMs, commitmentUntil, requestedAt, unlockedUntil, partner, 60 * min, partnerRequestedAt)

    @Test fun nonStrictAlwaysAllowed() {
        UnlockMode.entries.forEach { assertEquals(UnlockDecision.Allowed, StrictModePolicy.evaluate(state(it, strict = false), 0)) }
    }

    @Test fun cooldownLifecycle() {
        val now = 1_000_000L
        assertEquals(UnlockDecision.CooldownRequired(10 * min), StrictModePolicy.evaluate(state(UnlockMode.COOLDOWN), now))
        assertEquals(UnlockDecision.CooldownRunning(6 * min), StrictModePolicy.evaluate(state(UnlockMode.COOLDOWN, requestedAt = now - 4 * min), now))
        assertEquals(UnlockDecision.Allowed, StrictModePolicy.evaluate(state(UnlockMode.COOLDOWN, requestedAt = now - 10 * min), now))
        // Expired grace window: must request again.
        val stale = now - 10 * min - StrictModePolicy.COOLDOWN_GRACE_MS - 1
        assertTrue(StrictModePolicy.evaluate(state(UnlockMode.COOLDOWN, requestedAt = stale), now) is UnlockDecision.CooldownRequired)
        assertEquals(1, StrictModePolicy.clampCooldownMinutes(0))
        assertEquals(1440, StrictModePolicy.clampCooldownMinutes(5000))
    }

    @Test fun commitmentRefusesBeforeDeadline() {
        val now = 5_000_000L
        assertEquals(UnlockDecision.LockedUntil(now + 1), StrictModePolicy.evaluate(state(UnlockMode.COMMITMENT, commitmentUntil = now + 1), now))
        assertEquals(UnlockDecision.Allowed, StrictModePolicy.evaluate(state(UnlockMode.COMMITMENT, commitmentUntil = now), now))
        // Even a partner cannot break a commitment.
        assertTrue(StrictModePolicy.evaluate(state(UnlockMode.COMMITMENT, commitmentUntil = now + min, partner = true), now) is UnlockDecision.LockedUntil)
    }

    @Test fun unlockWindowAllows() {
        assertEquals(UnlockDecision.Allowed, StrictModePolicy.evaluate(state(UnlockMode.CHALLENGE, unlockedUntil = 100), 99))
        assertEquals(UnlockDecision.ChallengeRequired, StrictModePolicy.evaluate(state(UnlockMode.CHALLENGE, unlockedUntil = 100), 100))
        assertEquals(UnlockDecision.PinRequired, StrictModePolicy.evaluate(state(UnlockMode.PIN), 0))
    }

    @Test fun challengeValidation() {
        val text = StrictModePolicy.generateChallenge(3, null, Random(42))
        assertEquals("asking for 3 still gives the 5-line minimum", 5, text.lines().size)
        assertEquals(8, StrictModePolicy.generateChallenge(20, null, Random(1)).lines().size)
        assertEquals(6, StrictModePolicy.generateChallenge(6, null, Random(2)).lines().size)
        assertTrue(StrictModePolicy.isChallengeSatisfied(text, "  " + text.replace(" ", "  \n") + " "))
        assertFalse(StrictModePolicy.isChallengeSatisfied(text, text.lowercase()))
        assertFalse(StrictModePolicy.isChallengeSatisfied(text, text.dropLast(1)))
        assertFalse(StrictModePolicy.isChallengeSatisfied("", ""))
        val padded = StrictModePolicy.generateChallenge(5, " My own words. ", Random(3)).lines()
        assertEquals("short custom text is padded to 5 lines", 5, padded.size)
        assertEquals("My own words.", padded.first())
        val longCustom = "One. Two. Three. Four. Five. Six."
        assertEquals(6, StrictModePolicy.generateChallenge(5, longCustom).lines().size)
    }

    @Test fun partnerLockNeedsCodeOrEmergency() {
        val now = 10_000_000L
        assertEquals(UnlockDecision.PartnerRequired(60 * min, null), StrictModePolicy.evaluate(state(UnlockMode.INSTANT, partner = true), now))
        assertEquals(UnlockDecision.PartnerRequired(60 * min, 30 * min), StrictModePolicy.evaluate(state(UnlockMode.INSTANT, partner = true, partnerRequestedAt = now - 30 * min), now))
        assertEquals(UnlockDecision.Allowed, StrictModePolicy.evaluate(state(UnlockMode.INSTANT, partner = true, partnerRequestedAt = now - 60 * min), now))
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
