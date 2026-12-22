package com.shieldhero.app.ui.blocklist

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.shieldhero.app.data.db.RuleEntity
import com.shieldhero.app.di.AppContainer
import com.shieldhero.app.domain.DomainNormalizer
import com.shieldhero.app.domain.KeywordMatcher
import com.shieldhero.app.domain.model.KeywordMode
import com.shieldhero.app.domain.model.RuleType
import com.shieldhero.app.services.InstalledApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** An installed web browser and whether ShieldHero can read its URL bar. */
data class BrowserInfo(val packageName: String, val label: String, val supported: Boolean)

data class BulkResult(val added: Int, val duplicates: Int, val invalid: List<String>)

class BlocklistViewModel(private val c: AppContainer, initialProfile: Long) : ViewModel() {
    val rules = c.db.ruleDao().observeAll().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val profiles = c.db.profileDao().observeAll().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val settings = c.settings.settings.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val profileId = MutableStateFlow(initialProfile)

    private val _apps = MutableStateFlow<List<InstalledApp>>(emptyList())
    val apps: StateFlow<List<InstalledApp>> = _apps

    private val _browsers = MutableStateFlow<List<BrowserInfo>>(emptyList())
    val browsers: StateFlow<List<BrowserInfo>> = _browsers

    fun loadBrowsers() = viewModelScope.launch {
        _browsers.value = withContext(Dispatchers.IO) {
            c.installedApps.browserPackages()
                .map { BrowserInfo(it, c.installedApps.label(it), com.shieldhero.app.domain.BuiltInLists.isSupportedBrowser(it)) }
                .sortedWith(compareBy({ !it.supported }, { it.label.lowercase() }))
        }
    }

    fun setContentScan(enabled: Boolean) = viewModelScope.launch { c.settings.setContentScan(enabled) }
    fun setContentSensitivity(v: com.shieldhero.app.domain.model.ContentSensitivity) = viewModelScope.launch { c.settings.setContentSensitivity(v) }
    fun setBlockUnsupportedBrowsers(enabled: Boolean) = viewModelScope.launch { c.settings.setBlockUnsupportedBrowsers(enabled) }

    fun loadApps(refresh: Boolean = false) = viewModelScope.launch {
        _apps.value = withContext(Dispatchers.IO) { c.installedApps.launchableApps(refresh) }
    }

    /** Parses one entry per line (or comma separated) and adds valid domains. */
    suspend fun addDomains(text: String, allow: Boolean): BulkResult {
        val entries = text.split('\n', ',', ' ').map { it.trim() }.filter { it.isNotEmpty() }
        var added = 0
        var dup = 0
        val invalid = mutableListOf<String>()
        val type = if (allow) RuleType.ALLOW_DOMAIN else RuleType.DOMAIN
        for (e in entries) {
            val value = normalizeDomainInput(e)
            if (value == null) { invalid += e; continue }
            val id = c.db.ruleDao().insert(RuleEntity(type = type, value = value, profileId = profileId.value))
            if (id == -1L) dup++ else added++
        }
        return BulkResult(added, dup, invalid)
    }

    private suspend fun normalizeDomainInput(input: String): String? = withContext(Dispatchers.Default) {
        val trimmed = input.trim().lowercase()
        if (trimmed.startsWith(".") && !trimmed.drop(1).contains('.') && trimmed.length > 1) return@withContext trimmed // TLD rule
        val v = DomainNormalizer.ruleValue(trimmed) ?: return@withContext null
        if (!DomainNormalizer.isIpLiteral(v) && c.psl.isPublicSuffix(v)) return@withContext null
        v
    }

    /** Returns an error message, or null on success. */
    /** Adds words to the allowlist (one per line). Returns an error message or null. */
    suspend fun allowKeywords(text: String): String? {
        val lines = text.split('\n', '\r', ',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct()
        if (lines.isEmpty()) return "Enter a word"
        val ids = c.db.ruleDao().insertAll(lines.map { RuleEntity(type = RuleType.ALLOW_KEYWORD, value = it, profileId = profileId.value) })
        return if (ids.none { it != -1L }) "Already allowlisted" else null
    }

    suspend fun addKeyword(pattern: String, mode: KeywordMode): String? {
        val lines = pattern.split('\n', '\r').map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (mode != KeywordMode.REGEX && lines.size > 1) {
            // Bulk import (e.g. a pasted list of names): one keyword per line.
            val ids = c.db.ruleDao().insertAll(lines.take(5_000).map { RuleEntity(type = RuleType.KEYWORD, value = it, keywordMode = mode, profileId = profileId.value) })
            return if (ids.none { it != -1L }) "All ${lines.size} keywords already exist" else null
        }
        val p = pattern.trim()
        if (p.isEmpty()) return "Enter a keyword"
        if (mode == KeywordMode.REGEX) KeywordMatcher.regexError(p)?.let { return it }
        val id = c.db.ruleDao().insert(RuleEntity(type = RuleType.KEYWORD, value = p, keywordMode = mode, profileId = profileId.value))
        return if (id == -1L) "That keyword already exists" else null
    }

    suspend fun addCustomFeed(pkg: String, viewId: String): String? {
        if (!pkg.matches(Regex("^[a-zA-Z0-9_]+(\\.[a-zA-Z0-9_]+)+$"))) return "Invalid package name"
        if (viewId.isBlank()) return "Enter a view id"
        c.db.ruleDao().insert(RuleEntity(type = RuleType.FEED_CUSTOM, value = "${pkg.trim()}|${viewId.trim()}", profileId = profileId.value, label = pkg.trim()))
        return null
    }

    fun setEnabled(rule: RuleEntity, enabled: Boolean) = viewModelScope.launch { c.db.ruleDao().setEnabled(rule.id, enabled) }
    fun delete(rule: RuleEntity) = viewModelScope.launch { c.db.ruleDao().delete(rule) }
    fun setQuota(rule: RuleEntity, minutes: Int) = viewModelScope.launch { c.db.ruleDao().setQuota(rule.id, minutes.coerceIn(0, 1440)) }

    fun blockApp(app: InstalledApp) = viewModelScope.launch {
        c.db.ruleDao().insert(RuleEntity(type = RuleType.APP, value = app.packageName, profileId = profileId.value, label = app.label))
    }

    /** Adds [app] to the Scroll limit tab: usable for [minutes] a day, then blocked until midnight. */
    fun setMessagesFree(packageName: String, free: Boolean) = viewModelScope.launch { c.settings.setMessagesFree(packageName, free) }

    fun limitApp(app: InstalledApp, minutes: Int) = viewModelScope.launch {
        c.db.ruleDao().insert(
            RuleEntity(type = RuleType.APP, value = app.packageName, profileId = profileId.value, label = app.label, quotaMinutes = minutes.coerceIn(1, 1440)),
        )
    }

    /** Sets the daily limit of an app already listed in this profile (0 = always blocked). */
    fun setQuotaFor(packageName: String, minutes: Int) = viewModelScope.launch {
        rules.value.firstOrNull { it.type == RuleType.APP && it.value == packageName && it.profileId == profileId.value }
            ?.let { c.db.ruleDao().setQuota(it.id, minutes.coerceIn(0, 1440)) }
    }

    fun unblockApp(packageName: String) = viewModelScope.launch {
        c.db.ruleDao().deleteMatching(RuleType.APP, packageName, profileId.value)
    }

    fun setCategory(id: String, enabled: Boolean) = viewModelScope.launch { c.settings.setCategoryEnabled(id, enabled) }
    fun setFeed(id: String, enabled: Boolean) = viewModelScope.launch { c.settings.setFeedEnabled(id, enabled) }
    val hasPartners = c.db.partnerDao().observeAll()
        .let { f -> kotlinx.coroutines.flow.combine(f, kotlinx.coroutines.flow.flowOf(Unit)) { p, _ -> p.isNotEmpty() } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    val ownPackage: String = c.appContext.packageName

    /** Returns an error message, or null when the request was stored. */
    suspend fun requestSafeApp(pkg: String, partnerCode: String?): String? {
        val approved = if (partnerCode != null) {
            if (!c.guard.verifyPartnerCode(partnerCode)) return "Code not recognised"
            true
        } else false
        c.settings.requestSafeApp(pkg, System.currentTimeMillis(), approved)
        return null
    }

    fun removeSafeApp(pkg: String) = viewModelScope.launch { c.settings.removeSafeApp(pkg) }

    fun setRedditNsfwGuard(enabled: Boolean) = viewModelScope.launch { c.settings.setRedditNsfwGuard(enabled) }
}
