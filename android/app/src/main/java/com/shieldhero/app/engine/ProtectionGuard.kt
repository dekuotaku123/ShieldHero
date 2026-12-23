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
import com.shieldhero.app.domain.UnlockRequests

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
    /** State for the change [key]: each weakening change has its own request (see [UnlockRequests]). */
    fun state(s: AppSettings, key: String, now: Long): ProtectionState = UnlockRequests.state(
        s.unlockRequests, key,
        protectionOn = s.protectionEnabled,
        strictUntil = if (s.strictActive(now)) s.commitmentUntil else 0L,
        now = now,
    )

    /** Whether the change [key] can be made right now. */
    suspend fun decision(key: String, now: Long = System.currentTimeMillis()): UnlockDecision =
        StrictModePolicy.evaluate(state(settings.current(), key, now), now)

    suspend fun isStrictActive(now: Long = System.currentTimeMillis()): Boolean = engine.isStrictActive(now) || settings.current().strictActive(now)

    /** True when making the change [key] now would use up a finished request (protection on, no window open for it). */
    suspend fun needsGrant(key: String, now: Long = System.currentTimeMillis()): Boolean {
        val s = settings.current()
        return s.protectionEnabled && UnlockRequests.windowUntil(s.unlockRequests, key) <= now
    }

    /** Starts the one-day wait for the change [key] only. */
    suspend fun startCooldown(key: String, label: String, now: Long = System.currentTimeMillis()) =
        settings.updateUnlockRequests(now) { UnlockRequests.start(it, key, label, now) }

    /** Cancels the request that decides the change [key]. */
    suspend fun cancelCooldown(key: String, now: Long = System.currentTimeMillis()) =
        settings.updateUnlockRequests(now) { UnlockRequests.cancel(it, key, now) }

    /** Removes the request with exactly this key (the request status card). */
    suspend fun removeRequest(key: String, now: Long = System.currentTimeMillis()) =
        settings.updateUnlockRequests(now) { UnlockRequests.remove(it, key) }

    /**
     * Uses the finished request for the change [key] and opens a short window for that change only
     * (so a background service can finish it, or it can be repeated). Nothing else is unlocked.
     */
    suspend fun grant(key: String, now: Long = System.currentTimeMillis()) = settings.grantUnlock(key, now + StrictModePolicy.UNLOCK_WINDOW_MS, now)

    /**
     * For changes made outside the app's dialog (Emergency pause, notification buttons): true when
     * the change [key] is allowed now, and a finished request for it is used up.
     */
    suspend fun useIfAllowed(key: String, now: Long = System.currentTimeMillis()): Boolean {
        if (decision(key, now) != UnlockDecision.Allowed) return false
        if (needsGrant(key, now)) grant(key, now)
        return true
    }

    /** Typing the lines exactly starts the one-day cooldown for [key] (it does not unlock anything by itself). */
    suspend fun tryChallenge(key: String, label: String, expected: String, typed: String): Boolean {
        val ok = StrictModePolicy.isChallengeSatisfied(expected, typed)
        if (ok && decision(key) == UnlockDecision.ChallengeRequired) startCooldown(key, label)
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

    /**
     * [undoOpen] for the change [key]: when it is open, that change's short window is opened too,
     * so a background service that checks [decision] (focus pause/stop) accepts it.
     */
    suspend fun undoOpen(undo: com.shieldhero.app.domain.Undo, key: String, label: String = key, now: Long = System.currentTimeMillis()): Boolean {
        if (!undoOpen(undo, now)) return false
        settings.updateUnlockRequests(now) { UnlockRequests.openWindow(it, key, now + StrictModePolicy.UNLOCK_WINDOW_MS, label) }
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
