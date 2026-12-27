package com.shieldhero.app.engine

import com.shieldhero.app.data.db.AppDatabase
import com.shieldhero.app.data.db.BlockEventEntity
import com.shieldhero.app.data.prefs.AppSettings
import com.shieldhero.app.data.prefs.SettingsRepository
import com.shieldhero.app.domain.ActivePolicy
import com.shieldhero.app.domain.PolicyCompiler
import com.shieldhero.app.domain.PolicyInputs
import com.shieldhero.app.domain.PublicSuffixList
import com.shieldhero.app.domain.SharedListsSnapshot
import com.shieldhero.app.domain.model.BlockHit
import com.shieldhero.app.domain.model.Profile
import com.shieldhero.app.domain.model.Rule
import com.shieldhero.app.domain.model.WeeklySchedule
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/** Everything the engine needs, kept hot in memory so the accessibility service never waits on disk. */
data class EngineInputs(
    val settings: AppSettings,
    val rules: List<Rule>,
    val profiles: List<Profile>,
    val schedules: List<WeeklySchedule>,
    /** Shared lists from GitHub (blocklist + built-in and matured whitelist). */
    val shared: SharedListsSnapshot = SharedListsSnapshot.EMPTY,
)

class BlockingEngine(
    private val scope: CoroutineScope,
    settingsRepo: SettingsRepository,
    private val db: AppDatabase,
    pslProvider: () -> PublicSuffixList,
    sharedLists: StateFlow<SharedListsSnapshot> = kotlinx.coroutines.flow.MutableStateFlow(SharedListsSnapshot.EMPTY),
) {
    private val psl by lazy(pslProvider)

    val inputs: StateFlow<EngineInputs?> = combine(
        settingsRepo.settings,
        db.ruleDao().observeAll(),
        db.profileDao().observeAll(),
        db.scheduleDao().observeAll(),
        sharedLists,
    ) { s, rules, profiles, schedules, shared ->
        EngineInputs(s, rules.map { it.toDomain() }, profiles.map { it.toDomain() }, schedules.map { it.toDomain() }, shared)
    }.stateIn(scope, SharingStarted.Eagerly, null)

    private data class CacheKey(val inputs: EngineInputs, val minute: Long, val focusActive: Boolean)

    @Volatile private var cache: Pair<CacheKey, ActivePolicy>? = null

    suspend fun awaitReady(): EngineInputs = inputs.filterNotNull().first()

    fun settings(): AppSettings? = inputs.value?.settings

    fun protectionActive(now: Long = System.currentTimeMillis()): Boolean = settings()?.protectionActive(now) == true

    /** Compiles (or returns the cached) policy for [now]. Cheap to call on every accessibility event. */
    fun policy(now: Long = System.currentTimeMillis()): ActivePolicy? {
        val inp = inputs.value ?: return null
        return policyFor(inp, now)
    }

    fun policyFor(inp: EngineInputs, now: Long): ActivePolicy {
        val focusActive = inp.settings.focusRunning(now)
        val key = CacheKey(inp, now / 60_000, focusActive)
        cache?.let { (k, p) -> if (k == key) return p }
        val compiled = PolicyCompiler.compile(
            PolicyInputs(
                rules = inp.rules,
                profiles = inp.profiles,
                schedules = inp.schedules,
                enabledCategories = inp.settings.enabledCategories,
                enabledFeeds = inp.settings.enabledFeeds,
                focusProfileId = inp.settings.focusProfileId.takeIf { it > 0 },
                focusActive = focusActive,
                safeSearch = true, // always enforced; there is no off switch
                contentScan = inp.settings.contentSensitivity.takeIf { inp.settings.contentScan },
                sharedBlocked = inp.shared.blocked,
                whitelist = inp.shared.whitelist,
                trusted = inp.shared.trusted,
            ),
            LocalDateTime.ofInstant(Instant.ofEpochMilli(now), ZoneId.systemDefault()),
            psl,
        )
        cache = key to compiled
        return compiled
    }

    /** Strict mode is on globally, or because a strict profile is currently active. */
    fun isStrictActive(now: Long = System.currentTimeMillis()): Boolean {
        val inp = inputs.value ?: return false
        if (inp.settings.strictActive(now)) return true
        return policyFor(inp, now).activeProfiles.any { it.strict }
    }

    fun record(hit: BlockHit, now: Long = System.currentTimeMillis()) {
        scope.launch(Dispatchers.IO) {
            db.eventDao().insert(
                BlockEventEntity(
                    timestamp = now,
                    kind = hit.kind,
                    target = hit.target.take(200),
                    detail = hit.detail.take(500),
                    profileName = hit.profileName,
                ),
            )
        }
    }
}
