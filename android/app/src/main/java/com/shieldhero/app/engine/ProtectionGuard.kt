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
        protectionOn = s.protectionEnabled,
        strictUntil = if (s.strictActive(now)) s.commitmentUntil else 0L,
        unlockRequestedAt = s.unlockRequestedAt,
        unlockedUntil = s.unlockedUntil,
    )

    suspend fun decision(now: Long = System.currentTimeMillis()): UnlockDecision =
        StrictModePolicy.evaluate(state(settings.current(), now), now)

    suspend fun isStrictActive(now: Long = System.currentTimeMillis()): Boolean = engine.isStrictActive(now) || settings.current().strictActive(now)

    /** True while a protected change can be made without asking (protection off, or an unlock window open). */
    suspend fun needsGrant(now: Long = System.currentTimeMillis()): Boolean {
        val s = settings.current()
        return s.protectionEnabled && now >= s.unlockedUntil
    }

    suspend fun startCooldown(now: Long = System.currentTimeMillis()) = settings.setUnlockRequestedAt(now)

    suspend fun cancelCooldown() = settings.setUnlockRequestedAt(0)

    /** Opens the short unlock window after a satisfied challenge / PIN / partner code / cooldown. */
    suspend fun grant(now: Long = System.currentTimeMillis()) = settings.grantUnlock(now + StrictModePolicy.UNLOCK_WINDOW_MS)

    /** Typing the lines exactly starts the one-day cooldown (it does not unlock anything by itself). */
    suspend fun tryChallenge(expected: String, typed: String): Boolean {
        val ok = StrictModePolicy.isChallengeSatisfied(expected, typed)
        if (ok && decision() == UnlockDecision.ChallengeRequired) startCooldown()
        return ok
    }

    /** Checks a partner code without opening an unlock window (used for one-off approvals). */
    suspend fun verifyPartnerCode(code: String): Boolean =
        partnerDao.getAll().any { PartnerCodes.verify(code, it.salt, it.codeHash) }

    suspend fun hasPartners(): Boolean = partnerDao.getAll().isNotEmpty()

    /**
     * True when the protected change described by [undo] only undoes a change made in the last
     * [com.shieldhero.app.domain.UndoWindow.WINDOW_MS] (a rule just added, a switch just turned on...),
     * so it can run without the unlock. Never while Strict Mode (or a strict profile) is on.
     * A recorded change that is used is consumed.
     */
    suspend fun undoOpen(undo: com.shieldhero.app.domain.Undo, now: Long = System.currentTimeMillis()): Boolean {
        if (isStrictActive(now)) return false
        if (com.shieldhero.app.domain.UndoWindow.isOpen(undo.createdAt, now)) return true
        if (undo.legacyMinutes > 0 && com.shieldhero.app.domain.UndoWindow.legacyLimitAllowed(undo.createdAt, undo.legacyMinutes, settings.current().legacyLimitGraceUntil, now)) return true
        val raw = settings.current().recentChanges
        val hit = undo.keys.firstNotNullOfOrNull { k -> com.shieldhero.app.domain.UndoWindow.find(raw, k, now)?.takeIf { undo.allows(it.value) } }
            ?: return false
        settings.consumeChange(hit.key, now)
        return true
    }

    /** Notes a change that made protection stronger, so it can be undone for a few minutes without the unlock. */
    suspend fun recordChange(key: String, value: String = "", now: Long = System.currentTimeMillis()) = settings.recordChange(key, value, now)

    /** Always built-in sentences: a custom text could be made trivially short. */
    fun challengeText(): String = StrictModePolicy.generateChallenge()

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
