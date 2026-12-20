package com.shieldhero.app.engine

import com.shieldhero.app.data.db.PartnerDao
import com.shieldhero.app.data.db.PartnerEntity
import com.shieldhero.app.data.prefs.AppSettings
import com.shieldhero.app.data.prefs.SettingsRepository
import com.shieldhero.app.data.security.PinStore
import com.shieldhero.app.domain.PartnerCodes
import com.shieldhero.app.domain.ProtectionState
import com.shieldhero.app.domain.StrictModePolicy
import com.shieldhero.app.domain.UnlockDecision

/**
 * Gatekeeper for "protected" changes (turning protection off, deleting rules, weakening strict
 * mode...). Wraps the pure [StrictModePolicy] with persisted state.
 */
class ProtectionGuard(
    private val settings: SettingsRepository,
    private val engine: BlockingEngine,
    private val pinStore: () -> PinStore,
    private val partnerDao: PartnerDao,
) {
    fun state(s: AppSettings, now: Long): ProtectionState = ProtectionState(
        strictActive = engine.isStrictActive(now) || s.strictEnabled,
        unlockMode = s.unlockMode,
        cooldownMs = StrictModePolicy.clampCooldownMinutes(s.cooldownMinutes) * 60_000L,
        commitmentUntil = s.commitmentUntil,
        unlockRequestedAt = s.unlockRequestedAt,
        unlockedUntil = s.unlockedUntil,
        partnerLock = s.partnerLock,
        partnerEmergencyMs = s.partnerEmergencyMinutes * 60_000L,
        partnerRequestedAt = s.partnerRequestedAt,
    )

    suspend fun decision(now: Long = System.currentTimeMillis()): UnlockDecision =
        StrictModePolicy.evaluate(state(settings.current(), now), now)

    suspend fun isStrictActive(now: Long = System.currentTimeMillis()): Boolean = state(settings.current(), now).strictActive

    suspend fun startCooldown(now: Long = System.currentTimeMillis()) = settings.setUnlockRequestedAt(now)

    suspend fun cancelCooldown() = settings.setUnlockRequestedAt(0)

    suspend fun startPartnerEmergency(now: Long = System.currentTimeMillis()) = settings.setPartnerRequestedAt(now)

    suspend fun cancelPartnerEmergency() = settings.setPartnerRequestedAt(0)

    /** Opens the short unlock window after a satisfied challenge / PIN / partner code / cooldown. */
    suspend fun grant(now: Long = System.currentTimeMillis()) = settings.grantUnlock(now + StrictModePolicy.UNLOCK_WINDOW_MS)

    suspend fun tryPin(pin: String): Boolean {
        val ok = pinStore().verify(pin)
        if (ok) grant()
        return ok
    }

    suspend fun tryChallenge(expected: String, typed: String): Boolean {
        val ok = StrictModePolicy.isChallengeSatisfied(expected, typed)
        if (ok) grant()
        return ok
    }

    /** Checks a partner code without opening an unlock window (used for one-off approvals). */
    suspend fun verifyPartnerCode(code: String): Boolean =
        partnerDao.getAll().any { PartnerCodes.verify(code, it.salt, it.codeHash) }

    suspend fun hasPartners(): Boolean = partnerDao.getAll().isNotEmpty()

    suspend fun tryPartnerCode(code: String): Boolean {
        val ok = partnerDao.getAll().any { PartnerCodes.verify(code, it.salt, it.codeHash) }
        if (ok) grant()
        return ok
    }

    suspend fun challengeText(): String {
        val s = settings.current()
        return StrictModePolicy.generateChallenge(s.challengeSentences, s.customChallenge)
    }

    /** Creates a partner and returns the plain approval code (shown/shared once, never stored). */
    suspend fun addPartner(name: String, email: String): String {
        val code = PartnerCodes.generate()
        val salt = PartnerCodes.newSalt()
        partnerDao.insert(PartnerEntity(name = name.trim(), email = email.trim(), salt = salt, codeHash = PartnerCodes.hash(code, salt)))
        return code
    }

    suspend fun rotatePartnerCode(partner: PartnerEntity): String {
        val code = PartnerCodes.generate()
        val salt = PartnerCodes.newSalt()
        partnerDao.update(partner.copy(salt = salt, codeHash = PartnerCodes.hash(code, salt), rotatedAt = System.currentTimeMillis()))
        return code
    }
}
