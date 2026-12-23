package com.shieldhero.app.data.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import com.shieldhero.app.domain.StrictModePolicy
import com.shieldhero.app.domain.model.AccentPreset
import com.shieldhero.app.domain.model.ContentSensitivity
import com.shieldhero.app.domain.model.ThemeMode
import com.shieldhero.app.domain.model.UnlockMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

data class AppSettings(
    val onboardingDone: Boolean = false,
    val protectionEnabled: Boolean = true,
    val pausedUntil: Long = 0,
    // Strict mode
    val strictEnabled: Boolean = false,
    val unlockMode: UnlockMode = UnlockMode.INSTANT,
    val cooldownMinutes: Int = 15,
    val commitmentUntil: Long = 0,
    val challengeSentences: Int = 7, // unused since the 200-word challenge; kept for old backups
    val customChallenge: String = "",
    /** Per-change unlock requests (see UnlockRequests); a request made before 1.5.3 shows as "any one change". */
    val unlockRequests: List<com.shieldhero.app.domain.UnlockRequest> = emptyList(),
    val tamperGuard: Boolean = true,
    /** Cover the Ultra / extreme battery saver switch (it kills ShieldHero and takes its permissions). */
    val blockUltraSaver: Boolean = true,
    val guardDateTime: Boolean = false,
    val allowEmergencyPause: Boolean = true,
    // Partner
    val partnerLock: Boolean = false,
    val partnerEmergencyMinutes: Int = 24 * 60,
    val partnerRequestedAt: Long = 0,
    // Blocking content
    val enabledCategories: Set<String> = setOf("adult"),
    val enabledFeeds: Set<String> = emptySet(),
    /** Kept for backup compatibility only: SafeSearch is always enforced. */
    val safeSearch: Boolean = true,
    /** Scan visible page text in browsers for explicit content (needs the adult category). */
    val contentScan: Boolean = true,
    val contentSensitivity: ContentSensitivity = ContentSensitivity.BALANCED,
    /** Block browsers whose URL bar ShieldHero can't read (they would bypass website filtering). */
    val blockUnsupportedBrowsers: Boolean = true,
    /** Skip NSFW-tagged posts/videos and 18+ gates in the Reddit app. */
    val redditNsfwGuard: Boolean = true,
    /** Safe apps as "package|activeAtMillis" (see SafeApps). */
    val safeApps: Set<String> = emptySet(),
    /** Scroll-limited apps (rule package) whose chats don't use up the limit; only feed time counts. */
    val messagesFreeLimits: Set<String> = emptySet(),
    /** Changes that made protection stronger in the last few minutes and can still be undone (see UndoWindow). */
    val recentChanges: Set<String> = emptySet(),
    /** End of the one-time window for turning pre-1.4.8 blocks into time limits (see UndoWindow.LIMITS_FEATURE_AT). */
    val legacyLimitGraceUntil: Long = 0,
    val vpnEnabled: Boolean = false,
    val upstreamDns: String = com.shieldhero.app.domain.FilteredDns.DEFAULT,
    // Appearance
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val dynamicColor: Boolean = false,
    val accent: AccentPreset = AccentPreset.VIOLET,
    // Security
    val appLock: Boolean = false,
    val biometric: Boolean = false,
    val disguiseNotifications: Boolean = false,
    val customMessage: String = "",
    // Focus session (persisted so it survives process death and reboot)
    val focusStartedAt: Long = 0,
    val focusEndsAt: Long = 0,
    val focusPlannedMinutes: Int = 0,
    val focusProfileId: Long = -1,
    val focusPausedRemainingMs: Long = 0,
    // Workers
    val lastScheduleProfiles: Set<String> = emptySet(),
) {
    fun isPaused(now: Long) = now < pausedUntil
    fun protectionActive(now: Long) = protectionEnabled && !isPaused(now)
    /** Strict Mode ends by itself two days after it was switched on. */
    fun strictActive(now: Long) = strictEnabled && now < commitmentUntil
    fun focusRunning(now: Long) = focusEndsAt > now && focusPausedRemainingMs == 0L
    fun focusPaused() = focusPausedRemainingMs > 0
    fun hasFocusSession(now: Long) = focusRunning(now) || focusPaused()
}

/** DataStore-backed settings. One instance per file name (DataStore requires a single owner). */
class SettingsRepository(private val dataStore: DataStore<Preferences>) {

    private object K {
        val onboardingDone = booleanPreferencesKey("onboarding_done")
        val protectionEnabled = booleanPreferencesKey("protection_enabled")
        val pausedUntil = longPreferencesKey("paused_until")
        val strictEnabled = booleanPreferencesKey("strict_enabled")
        val unlockMode = stringPreferencesKey("unlock_mode")
        val cooldownMinutes = intPreferencesKey("cooldown_minutes")
        val commitmentUntil = longPreferencesKey("commitment_until")
        val strictLockMigrated = booleanPreferencesKey("strict_lock_migrated")
        val challengeSentences = intPreferencesKey("challenge_sentences")
        val customChallenge = stringPreferencesKey("custom_challenge")
        /** Before per-change requests: one request for everything. Only read to carry it over. */
        val unlockRequestedAt = longPreferencesKey("unlock_requested_at")
        /** Before per-change requests: one unlock window for everything. No longer used. */
        val unlockedUntil = longPreferencesKey("unlocked_until")
        val unlockRequests = stringPreferencesKey("unlock_requests")
        val tamperGuard = booleanPreferencesKey("tamper_guard")
        val blockUltraSaver = booleanPreferencesKey("block_ultra_saver")
        val guardDateTime = booleanPreferencesKey("guard_date_time")
        val allowEmergencyPause = booleanPreferencesKey("allow_emergency_pause")
        val partnerLock = booleanPreferencesKey("partner_lock")
        val partnerEmergencyMinutes = intPreferencesKey("partner_emergency_minutes")
        val partnerRequestedAt = longPreferencesKey("partner_requested_at")
        val enabledCategories = stringSetPreferencesKey("enabled_categories")
        val enabledFeeds = stringSetPreferencesKey("enabled_feeds")
        val safeSearch = booleanPreferencesKey("safe_search")
        val contentScan = booleanPreferencesKey("content_scan")
        val contentSensitivity = stringPreferencesKey("content_sensitivity")
        val blockUnsupportedBrowsers = booleanPreferencesKey("block_unsupported_browsers")
        val redditNsfwGuard = booleanPreferencesKey("reddit_nsfw_guard")
        val safeApps = stringSetPreferencesKey("safe_apps")
        val messagesFreeLimits = stringSetPreferencesKey("messages_free_limits")
        val recentChanges = stringSetPreferencesKey("recent_changes")
        val legacyLimitGraceUntil = longPreferencesKey("legacy_limit_grace_until")
        val vpnEnabled = booleanPreferencesKey("vpn_enabled")
        val upstreamDns = stringPreferencesKey("upstream_dns")
        val themeMode = stringPreferencesKey("theme_mode")
        val dynamicColor = booleanPreferencesKey("dynamic_color")
        val accent = stringPreferencesKey("accent")
        val appLock = booleanPreferencesKey("app_lock")
        val biometric = booleanPreferencesKey("biometric")
        val disguise = booleanPreferencesKey("disguise_notifications")
        val customMessage = stringPreferencesKey("custom_message")
        val focusStartedAt = longPreferencesKey("focus_started_at")
        val focusEndsAt = longPreferencesKey("focus_ends_at")
        val focusPlanned = intPreferencesKey("focus_planned")
        val focusProfileId = longPreferencesKey("focus_profile_id")
        val focusPausedRemaining = longPreferencesKey("focus_paused_remaining")
        val lastScheduleProfiles = stringSetPreferencesKey("last_schedule_profiles")
    }

    val settings: Flow<AppSettings> = dataStore.data.map { it.toSettings() }

    suspend fun current(): AppSettings = settings.first()

    private fun Preferences.toSettings(): AppSettings {
        val d = AppSettings()
        return AppSettings(
            onboardingDone = this[K.onboardingDone] ?: d.onboardingDone,
            protectionEnabled = this[K.protectionEnabled] ?: d.protectionEnabled,
            pausedUntil = this[K.pausedUntil] ?: d.pausedUntil,
            strictEnabled = this[K.strictEnabled] ?: d.strictEnabled,
            unlockMode = enumOr(this[K.unlockMode], d.unlockMode),
            cooldownMinutes = this[K.cooldownMinutes] ?: d.cooldownMinutes,
            commitmentUntil = this[K.commitmentUntil] ?: d.commitmentUntil,
            challengeSentences = (this[K.challengeSentences] ?: d.challengeSentences).coerceIn(5, 8),
            customChallenge = this[K.customChallenge] ?: d.customChallenge,
            unlockRequests = unlockRequestList(),
            tamperGuard = this[K.tamperGuard] ?: d.tamperGuard,
            blockUltraSaver = this[K.blockUltraSaver] ?: d.blockUltraSaver,
            guardDateTime = this[K.guardDateTime] ?: d.guardDateTime,
            allowEmergencyPause = this[K.allowEmergencyPause] ?: d.allowEmergencyPause,
            partnerLock = this[K.partnerLock] ?: d.partnerLock,
            partnerEmergencyMinutes = StrictModePolicy.clampPartnerEmergencyMinutes(this[K.partnerEmergencyMinutes] ?: d.partnerEmergencyMinutes),
            partnerRequestedAt = this[K.partnerRequestedAt] ?: d.partnerRequestedAt,
            enabledCategories = this[K.enabledCategories] ?: d.enabledCategories,
            enabledFeeds = this[K.enabledFeeds] ?: d.enabledFeeds,
            safeSearch = this[K.safeSearch] ?: d.safeSearch,
            contentScan = this[K.contentScan] ?: d.contentScan,
            contentSensitivity = enumOr(this[K.contentSensitivity], d.contentSensitivity),
            blockUnsupportedBrowsers = this[K.blockUnsupportedBrowsers] ?: d.blockUnsupportedBrowsers,
            redditNsfwGuard = this[K.redditNsfwGuard] ?: d.redditNsfwGuard,
            safeApps = this[K.safeApps] ?: d.safeApps,
            messagesFreeLimits = this[K.messagesFreeLimits] ?: d.messagesFreeLimits,
            recentChanges = this[K.recentChanges] ?: d.recentChanges,
            legacyLimitGraceUntil = this[K.legacyLimitGraceUntil] ?: d.legacyLimitGraceUntil,
            vpnEnabled = this[K.vpnEnabled] ?: d.vpnEnabled,
            upstreamDns = com.shieldhero.app.domain.FilteredDns.sanitize(this[K.upstreamDns]),
            themeMode = enumOr(this[K.themeMode], d.themeMode),
            dynamicColor = this[K.dynamicColor] ?: d.dynamicColor,
            accent = enumOr(this[K.accent], d.accent),
            appLock = this[K.appLock] ?: d.appLock,
            biometric = this[K.biometric] ?: d.biometric,
            disguiseNotifications = this[K.disguise] ?: d.disguiseNotifications,
            customMessage = this[K.customMessage] ?: d.customMessage,
            focusStartedAt = this[K.focusStartedAt] ?: d.focusStartedAt,
            focusEndsAt = this[K.focusEndsAt] ?: d.focusEndsAt,
            focusPlannedMinutes = this[K.focusPlanned] ?: d.focusPlannedMinutes,
            focusProfileId = this[K.focusProfileId] ?: d.focusProfileId,
            focusPausedRemainingMs = this[K.focusPausedRemaining] ?: d.focusPausedRemainingMs,
            lastScheduleProfiles = this[K.lastScheduleProfiles] ?: d.lastScheduleProfiles,
        )
    }

    /** Stored requests, plus the old single request (if it was never carried over) as "any one change". */
    private fun Preferences.unlockRequestList(): List<com.shieldhero.app.domain.UnlockRequest> =
        com.shieldhero.app.domain.UnlockRequests.withLegacy(
            com.shieldhero.app.domain.UnlockRequests.parse(this[K.unlockRequests]),
            this[K.unlockRequestedAt] ?: 0L,
        )

    private inline fun <reified E : Enum<E>> enumOr(name: String?, default: E): E =
        name?.let { n -> enumValues<E>().firstOrNull { it.name == n } } ?: default

    private suspend fun edit(block: (MutablePreferences) -> Unit) {
        dataStore.edit { block(it) }
    }

    suspend fun setOnboardingDone(v: Boolean) = edit { it[K.onboardingDone] = v }
    suspend fun setProtectionEnabled(v: Boolean) = edit { it[K.protectionEnabled] = v; if (v) it[K.pausedUntil] = 0L }
    suspend fun setPausedUntil(v: Long) = edit { it[K.pausedUntil] = v }
    /** Switching Strict Mode on starts the two-day lock and makes sure protection is on and not paused. */
    suspend fun setStrictEnabled(v: Boolean, now: Long = System.currentTimeMillis()) = edit {
        it[K.strictEnabled] = v
        if (v) {
            it[K.commitmentUntil] = now + StrictModePolicy.STRICT_LOCK_MS
            it[K.protectionEnabled] = true
            it[K.pausedUntil] = 0L
            clearUnlockRequests(it)
        } else {
            it[K.commitmentUntil] = 0L
        }
    }
    suspend fun setUnlockMode(v: UnlockMode) = edit { it[K.unlockMode] = v.name; clearUnlockRequests(it) }
    suspend fun setCooldownMinutes(v: Int) = edit { it[K.cooldownMinutes] = v }
    suspend fun setCommitmentUntil(v: Long) = edit { it[K.commitmentUntil] = StrictModePolicy.clampLockUntil(v, System.currentTimeMillis()) }

    /**
     * Once, on the first start after updating from a version without the two-day Strict Mode lock:
     * Strict Mode that was on stays on (it must not run out because of the update).
     */
    suspend fun migrateStrictLock(now: Long = System.currentTimeMillis()) = edit {
        if (it[K.strictLockMigrated] == true) return@edit
        it[K.strictLockMigrated] = true
        StrictModePolicy.migratedStrictUntil(it[K.strictEnabled] ?: false, it[K.commitmentUntil] ?: 0L, now)?.let { until ->
            it[K.commitmentUntil] = until
        }
    }

    /** Once, on the first start of 1.5.2 or later: opens the one-day window for turning old blocks into time limits. */
    suspend fun startLegacyLimitGrace(now: Long = System.currentTimeMillis()) = edit {
        if ((it[K.legacyLimitGraceUntil] ?: 0L) == 0L) it[K.legacyLimitGraceUntil] = now + com.shieldhero.app.domain.UndoWindow.LEGACY_GRACE_MS
    }

    /** Shortens any lock left over from older versions to the two-day maximum. */
    suspend fun capLongLocks(now: Long = System.currentTimeMillis()) = edit {
        val cur = it[K.commitmentUntil] ?: 0L
        if (cur > now + StrictModePolicy.MAX_LOCK_MS) it[K.commitmentUntil] = now + StrictModePolicy.MAX_LOCK_MS
    }
    suspend fun setChallengeSentences(v: Int) = edit { it[K.challengeSentences] = v.coerceIn(5, 8) }
    suspend fun setCustomChallenge(v: String) = edit { it[K.customChallenge] = v }

    private fun clearUnlockRequests(p: MutablePreferences) {
        p[K.unlockRequests] = ""
        p[K.unlockRequestedAt] = 0L
        p[K.unlockedUntil] = 0L
    }

    /**
     * Changes the unlock requests in one step (read, change, prune, write). The old single request
     * is carried over into the list the first time this runs, then cleared.
     */
    suspend fun updateUnlockRequests(
        now: Long = System.currentTimeMillis(),
        change: (List<com.shieldhero.app.domain.UnlockRequest>) -> List<com.shieldhero.app.domain.UnlockRequest>,
    ) = edit { changeUnlockRequests(it, now, change) }

    private fun changeUnlockRequests(
        p: MutablePreferences,
        now: Long,
        change: (List<com.shieldhero.app.domain.UnlockRequest>) -> List<com.shieldhero.app.domain.UnlockRequest>,
    ) {
        val next = com.shieldhero.app.domain.UnlockRequests.prune(change(p.unlockRequestList()), now)
        p[K.unlockRequests] = com.shieldhero.app.domain.UnlockRequests.serialize(next)
        p[K.unlockRequestedAt] = 0L
        p[K.unlockedUntil] = 0L
    }

    /** Once at start: carries the old single request over (see [updateUnlockRequests]) and drops finished ones. */
    suspend fun migrateUnlockRequests(now: Long = System.currentTimeMillis()) = updateUnlockRequests(now) { it }

    /** Uses the ready request for [key] (if any) and opens that change's short window. */
    suspend fun grantUnlock(key: String, until: Long, now: Long = System.currentTimeMillis()) = edit {
        changeUnlockRequests(it, now) { list -> com.shieldhero.app.domain.UnlockRequests.grant(list, key, now, until) }
        it[K.partnerRequestedAt] = 0L
    }
    suspend fun setTamperGuard(v: Boolean) = edit { it[K.tamperGuard] = v }
    suspend fun setBlockUltraSaver(v: Boolean) = edit { it[K.blockUltraSaver] = v }
    suspend fun setGuardDateTime(v: Boolean) = edit { it[K.guardDateTime] = v }
    suspend fun setAllowEmergencyPause(v: Boolean) = edit { it[K.allowEmergencyPause] = v }
    suspend fun setPartnerLock(v: Boolean) = edit { it[K.partnerLock] = v; it[K.partnerRequestedAt] = 0L }
    suspend fun setPartnerEmergencyMinutes(v: Int) = edit { it[K.partnerEmergencyMinutes] = StrictModePolicy.clampPartnerEmergencyMinutes(v) }
    suspend fun setPartnerRequestedAt(v: Long) = edit { it[K.partnerRequestedAt] = v }
    suspend fun setCategoryEnabled(id: String, enabled: Boolean) = edit {
        val cur = it[K.enabledCategories] ?: AppSettings().enabledCategories
        it[K.enabledCategories] = if (enabled) cur + id else cur - id
    }
    suspend fun setEnabledCategories(v: Set<String>) = edit { it[K.enabledCategories] = v }
    suspend fun setFeedEnabled(id: String, enabled: Boolean) = edit {
        val cur = it[K.enabledFeeds] ?: emptySet()
        it[K.enabledFeeds] = if (enabled) cur + id else cur - id
    }
    suspend fun setEnabledFeeds(v: Set<String>) = edit { it[K.enabledFeeds] = v }
    suspend fun setSafeSearch(v: Boolean) = edit { it[K.safeSearch] = v }
    suspend fun setContentScan(v: Boolean) = edit { it[K.contentScan] = v }
    suspend fun setBlockUnsupportedBrowsers(v: Boolean) = edit { it[K.blockUnsupportedBrowsers] = v }
    suspend fun setRedditNsfwGuard(v: Boolean) = edit { it[K.redditNsfwGuard] = v }
    suspend fun requestSafeApp(pkg: String, now: Long, partnerApproved: Boolean) = edit {
        it[K.safeApps] = com.shieldhero.app.domain.SafeApps.request(it[K.safeApps] ?: emptySet(), pkg, now, partnerApproved)
    }
    suspend fun removeSafeApp(pkg: String) = edit { it[K.safeApps] = com.shieldhero.app.domain.SafeApps.remove(it[K.safeApps] ?: emptySet(), pkg) }
    suspend fun setSafeApps(v: Set<String>) = edit { it[K.safeApps] = v }
    suspend fun setMessagesFree(pkg: String, free: Boolean) = edit {
        val cur = it[K.messagesFreeLimits] ?: emptySet()
        it[K.messagesFreeLimits] = if (free) cur + pkg else cur - pkg
    }
    suspend fun setMessagesFreeLimits(v: Set<String>) = edit { it[K.messagesFreeLimits] = v }
    suspend fun recordChange(key: String, value: String, now: Long = System.currentTimeMillis()) = edit {
        it[K.recentChanges] = com.shieldhero.app.domain.UndoWindow.record(it[K.recentChanges] ?: emptySet(), key, value, now)
    }
    suspend fun consumeChange(key: String, now: Long = System.currentTimeMillis()) = edit {
        it[K.recentChanges] = com.shieldhero.app.domain.UndoWindow.consume(it[K.recentChanges] ?: emptySet(), key, now)
    }
    suspend fun setContentSensitivity(v: ContentSensitivity) = edit { it[K.contentSensitivity] = v.name }
    suspend fun setVpnEnabled(v: Boolean) = edit { it[K.vpnEnabled] = v }
    suspend fun setUpstreamDns(v: String) = edit { it[K.upstreamDns] = com.shieldhero.app.domain.FilteredDns.sanitize(v) }
    suspend fun setThemeMode(v: ThemeMode) = edit { it[K.themeMode] = v.name }
    suspend fun setDynamicColor(v: Boolean) = edit { it[K.dynamicColor] = v }
    suspend fun setAccent(v: AccentPreset) = edit { it[K.accent] = v.name }
    suspend fun setAppLock(v: Boolean) = edit { it[K.appLock] = v }
    suspend fun setBiometric(v: Boolean) = edit { it[K.biometric] = v }
    suspend fun setDisguiseNotifications(v: Boolean) = edit { it[K.disguise] = v }
    suspend fun setCustomMessage(v: String) = edit { it[K.customMessage] = v }
    suspend fun setLastScheduleProfiles(v: Set<String>) = edit { it[K.lastScheduleProfiles] = v }

    suspend fun startFocus(startedAt: Long, endsAt: Long, planned: Int, profileId: Long) = edit {
        it[K.focusStartedAt] = startedAt
        it[K.focusEndsAt] = endsAt
        it[K.focusPlanned] = planned
        it[K.focusProfileId] = profileId
        it[K.focusPausedRemaining] = 0L
    }
    suspend fun pauseFocus(remainingMs: Long) = edit { it[K.focusPausedRemaining] = remainingMs.coerceAtLeast(1); it[K.focusEndsAt] = 0L }
    suspend fun resumeFocus(endsAt: Long) = edit { it[K.focusEndsAt] = endsAt; it[K.focusPausedRemaining] = 0L }
    suspend fun clearFocus() = edit {
        it[K.focusStartedAt] = 0L
        it[K.focusEndsAt] = 0L
        it[K.focusPlanned] = 0
        it[K.focusProfileId] = -1L
        it[K.focusPausedRemaining] = 0L
    }

    companion object {
        const val DEFAULT_FILE = "shield_settings"

        fun create(context: Context, scope: CoroutineScope, fileName: String = DEFAULT_FILE) = SettingsRepository(
            PreferenceDataStoreFactory.create(scope = scope) { context.preferencesDataStoreFile(fileName) },
        )
    }
}
