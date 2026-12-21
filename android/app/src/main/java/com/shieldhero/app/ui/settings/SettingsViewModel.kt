package com.shieldhero.app.ui.settings

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.shieldhero.app.data.backup.BackupFile
import com.shieldhero.app.data.backup.BackupSerializer
import com.shieldhero.app.data.db.PartnerEntity
import com.shieldhero.app.di.AppContainer
import com.shieldhero.app.domain.StreakCalculator
import com.shieldhero.app.domain.model.AccentPreset
import com.shieldhero.app.domain.model.ThemeMode
import com.shieldhero.app.domain.model.UnlockMode
import com.shieldhero.app.services.DnsVpnService
import com.shieldhero.app.ui.common.Days
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SettingsViewModel(private val c: AppContainer) : ViewModel() {
    val settings = c.settings.settings.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val partners = c.db.partnerDao().observeAll().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val vpnRunning = DnsVpnService.running
    val guard = c.guard
    val pinStore get() = c.pinStore

    private fun io(block: suspend () -> Unit) = viewModelScope.launch { block() }

    fun setStrict(v: Boolean) = io { c.settings.setStrictEnabled(v) }
    fun setUnlockMode(v: UnlockMode) = io { c.settings.setUnlockMode(v) }
    fun setCooldown(minutes: Int) = io { c.settings.setCooldownMinutes(minutes) }
    fun setCommitmentUntil(ts: Long) = io { c.settings.setCommitmentUntil(ts) }
    fun setChallengeSentences(n: Int) = io { c.settings.setChallengeSentences(n) }
    fun setCustomChallenge(t: String) = io { c.settings.setCustomChallenge(t) }
    fun setTamperGuard(v: Boolean) = io { c.settings.setTamperGuard(v) }
    fun setBlockUltraSaver(v: Boolean) = io { c.settings.setBlockUltraSaver(v) }
    fun setGuardDateTime(v: Boolean) = io { c.settings.setGuardDateTime(v) }
    fun setAllowEmergencyPause(v: Boolean) = io { c.settings.setAllowEmergencyPause(v) }
    fun setPartnerLock(v: Boolean) = io { c.settings.setPartnerLock(v) }
    fun setPartnerEmergencyMinutes(v: Int) = io { c.settings.setPartnerEmergencyMinutes(v) }
    fun setThemeMode(v: ThemeMode) = io { c.settings.setThemeMode(v) }
    fun setDynamic(v: Boolean) = io { c.settings.setDynamicColor(v) }
    fun setAccent(v: AccentPreset) = io { c.settings.setAccent(v) }
    fun setAppLock(v: Boolean) = io { c.settings.setAppLock(v); if (!v) c.appLocked.value = false }
    fun setBiometric(v: Boolean) = io { c.settings.setBiometric(v) }
    fun setDisguise(v: Boolean) = io { c.settings.setDisguiseNotifications(v) }
    fun setCustomMessage(v: String) = io { c.settings.setCustomMessage(v) }
    fun setUpstreamDns(v: String) = io { c.settings.setUpstreamDns(v) }
    fun clearLogs() = io { c.db.eventDao().deleteAll() }

    fun setPin(pin: String) {
        c.pinStore.setPin(pin)
        c.appLocked.value = false
    }

    fun clearPin() = io {
        c.pinStore.clear()
        c.settings.setAppLock(false)
        c.settings.setBiometric(false)
        if (c.settings.current().unlockMode == UnlockMode.PIN) c.settings.setUnlockMode(UnlockMode.INSTANT)
    }

    fun enableVpn(context: Context) = io {
        c.settings.setVpnEnabled(true)
        DnsVpnService.start(context)
    }

    fun disableVpn(context: Context) = io {
        c.settings.setVpnEnabled(false)
        DnsVpnService.stop(context)
    }

    suspend fun addPartner(name: String, email: String): String = c.guard.addPartner(name, email)
    suspend fun rotate(p: PartnerEntity): String = c.guard.rotatePartnerCode(p)
    fun removePartner(p: PartnerEntity) = io { c.db.partnerDao().delete(p) }

    suspend fun exportTo(context: Context, uri: Uri): Result<Unit> = runCatching {
        val json = c.backup.exportJson()
        withContext(Dispatchers.IO) {
            context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(json.toByteArray()) } ?: error("Couldn't open the file")
        }
    }

    suspend fun readBackup(context: Context, uri: Uri): Result<BackupFile> = runCatching {
        val text = withContext(Dispatchers.IO) {
            context.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: error("Couldn't open the file")
        }
        BackupSerializer.decode(text).getOrThrow()
    }

    suspend fun import(file: BackupFile): String = c.backup.import(file)

    /** Plain-text progress report for the share sheet. */
    suspend fun report(): String {
        val now = System.currentTimeMillis()
        val streak = c.db.streakDao().getCurrent()
        val periods = c.db.streakDao().getAll().map { com.shieldhero.app.domain.StreakPeriod(it.id, it.startedAt, it.endedAt) }
        val days = streak?.let { StreakCalculator.breakdown(StreakCalculator.elapsed(it.startedAt, now)).days } ?: 0
        val longest = StreakCalculator.breakdown(StreakCalculator.longest(periods, now)).days
        val blocked7 = c.db.eventDao().countSince(Days.startOfDaysAgo(6))
        val focus7 = c.db.focusDao().minutesSince(Days.startOfDaysAgo(6))
        val s = c.settings.current()
        return buildString {
            appendLine("ShieldHero progress report")
            appendLine("Current clean streak: $days days (longest: $longest days)")
            appendLine("Blocked attempts in the last 7 days: $blocked7")
            appendLine("Focus time in the last 7 days: $focus7 min")
            appendLine("Protection: ${if (s.protectionEnabled) "on" else "OFF"} · Strict Mode: ${if (s.strictActive(System.currentTimeMillis())) "on" else "off"}")
        }
    }
}
