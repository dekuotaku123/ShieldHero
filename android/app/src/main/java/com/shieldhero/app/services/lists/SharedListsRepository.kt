package com.shieldhero.app.services.lists

import android.content.Context
import android.os.SystemClock
import com.shieldhero.app.BuildConfig
import com.shieldhero.app.domain.PublicSuffixList
import com.shieldhero.app.domain.SharedLists
import com.shieldhero.app.domain.SharedListsSnapshot
import com.shieldhero.app.domain.WhitelistEntry
import com.shieldhero.app.domain.WhitelistMaturity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * The shared lists in github.com/dekuotaku123/ShieldHero (lists folder): a blocklist that applies as
 * soon as it is fetched, and a whitelist whose new entries wait 24 h (timed by GitHub's `Date`
 * header, see [WhitelistMaturity]). Checked at most every 3 hours with conditional GETs; on any
 * failure the last good lists stay in use. Everything is kept in SharedPreferences.
 */
class SharedListsRepository(context: Context, scope: CoroutineScope, private val pslProvider: () -> PublicSuffixList) {
    data class State(
        val blocked: List<String> = emptyList(),
        val blockEtag: String? = null,
        val blockLoaded: Boolean = false,
        /** GitHub whitelist entries (waiting or active). */
        val remoteWhitelist: List<WhitelistEntry> = emptyList(),
        val whiteEtag: String? = null,
        val whiteLoaded: Boolean = false,
        val clock: WhitelistMaturity.Clock = WhitelistMaturity.Clock(),
        /** Phone time of the last check attempt (only used to space checks and for display). */
        val lastCheckAt: Long = 0L,
        val lastError: String? = null,
        val checking: Boolean = false,
    )

    /** Counts for the "Shared lists (GitHub)" row. */
    data class Summary(
        val blockedCount: Int,
        val whitelisted: Int,
        val waiting: Int,
        /** GitHub time until the next waiting entry is active (null: not stamped with a Date yet). */
        val nextActiveInMs: Long?,
        val refused: Int,
    )

    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val mutex = Mutex()
    @Volatile private var lastNetworkAt = 0L

    /** Built-in whitelist (bundled copy of the GitHub file), active without a wait. */
    val builtInWhitelist: List<WhitelistEntry> = runCatching {
        app.assets.open(SharedLists.BUILT_IN_ASSET).bufferedReader().use { it.readText() }
    }.getOrNull()?.let(SharedLists::parseWhitelist).orEmpty()

    private val _state = MutableStateFlow(load())
    val state: StateFlow<State> = _state.asStateFlow()

    /** What the blocking engine uses. */
    val snapshot: StateFlow<SharedListsSnapshot> = _state
        .map { snapshotOf(it) }
        .distinctUntilChanged()
        .stateIn(scope, SharingStarted.Eagerly, snapshotOf(_state.value))

    private fun snapshotOf(s: State): SharedListsSnapshot = SharedListsSnapshot(
        blocked = s.blocked,
        whitelist = (builtInWhitelist + s.remoteWhitelist.filter { WhitelistMaturity.isActive(s.clock, it.key) }).distinctBy { it.key },
    )

    fun summary(s: State = _state.value): Summary {
        val guard = SharedLists.adultGuard(pslProvider())
        val builtIn = builtInWhitelist.map { it.key }.toHashSet()
        val remote = s.remoteWhitelist.filter { it.key !in builtIn }
        val refused = remote.count(guard::refuses) + builtInWhitelist.count(guard::refuses)
        val okRemote = remote.filterNot(guard::refuses)
        val (active, waiting) = okRemote.partition { WhitelistMaturity.isActive(s.clock, it.key) }
        val next = waiting.mapNotNull { WhitelistMaturity.remainingMs(s.clock, it.key) }.minOrNull()
        return Summary(
            blockedCount = s.blocked.size,
            whitelisted = builtInWhitelist.count { !guard.refuses(it) } + active.size,
            waiting = waiting.size,
            nextActiveInMs = next,
            refused = refused,
        )
    }

    /** True when the last check is over 3 hours old (or the phone clock went back past it). */
    fun isDue(now: Long = System.currentTimeMillis()): Boolean {
        val last = _state.value.lastCheckAt
        return last <= 0L || now < last || now - last >= SharedLists.CHECK_INTERVAL_MS
    }

    suspend fun checkIfDue(): Boolean = if (isDue()) check() else false

    /** Seconds until "Check now" may be used again (once per minute). */
    fun manualWaitSeconds(): Int {
        val since = SystemClock.elapsedRealtime() - lastNetworkAt
        return if (lastNetworkAt == 0L || since >= MIN_GAP_MS) 0 else ((MIN_GAP_MS - since + 999) / 1000).toInt()
    }

    /**
     * Fetches both files (conditional GET, 15 s timeouts, no retries). Returns true when the check
     * ran. Never more than once a minute, whoever asks.
     */
    suspend fun check(): Boolean = mutex.withLock {
        if (manualWaitSeconds() > 0) return@withLock false
        lastNetworkAt = SystemClock.elapsedRealtime()
        _state.value = _state.value.copy(checking = true)
        val result = withContext(Dispatchers.IO) { runCheck(_state.value) }
        save(result)
        _state.value = result.copy(checking = false)
        true
    }

    private fun runCheck(start: State): State {
        var s = start
        val errors = mutableListOf<String>()

        try {
            val r = fetch(SharedLists.BLOCKLIST_URL, s.blockEtag.takeIf { s.blockLoaded })
            when (r.code) {
                200 -> {
                    val list = r.body?.let(SharedLists::parseBlocklist)
                    if (list == null) errors += "blocklist too large, ignored"
                    else s = s.copy(blocked = list, blockEtag = r.etag, blockLoaded = true)
                }
                304 -> Unit
                else -> errors += "blocklist: HTTP ${r.code}"
            }
        } catch (_: Exception) {
            errors += "could not reach GitHub"
        }

        try {
            val r = fetch(SharedLists.WHITELIST_URL, s.whiteEtag.takeIf { s.whiteLoaded })
            val entries: List<WhitelistEntry>? = when (r.code) {
                200 -> r.body?.let(SharedLists::parseWhitelist).also { if (it == null) errors += "whitelist too large, ignored" }
                304 -> s.remoteWhitelist
                else -> { errors += "whitelist: HTTP ${r.code}"; null }
            }
            if (entries != null) {
                // GitHub's Date header times the 24-hour wait; the phone clock is never used for it.
                val clock = WhitelistMaturity.update(s.clock, entries.map { it.key }, r.date)
                s = s.copy(
                    remoteWhitelist = entries, clock = clock,
                    whiteEtag = if (r.code == 200) r.etag else s.whiteEtag, whiteLoaded = true,
                )
            }
        } catch (_: Exception) {
            if (errors.none { it == "could not reach GitHub" }) errors += "could not reach GitHub"
        }

        return s.copy(lastCheckAt = System.currentTimeMillis(), lastError = errors.distinct().joinToString("; ").ifEmpty { null })
    }

    private class Fetched(val code: Int, val body: String?, val etag: String?, val date: Long?)

    /** One GET. A body over [SharedLists.MAX_BYTES] comes back as null (the file is then ignored). */
    private fun fetch(url: String, etag: String?): Fetched {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = SharedLists.TIMEOUT_MS
            readTimeout = SharedLists.TIMEOUT_MS
            useCaches = false
            instanceFollowRedirects = false
            setRequestProperty("User-Agent", "ShieldHero-Android/${BuildConfig.VERSION_NAME}")
            setRequestProperty("Accept", "text/plain")
            if (!etag.isNullOrEmpty()) setRequestProperty("If-None-Match", etag)
        }
        try {
            val code = conn.responseCode
            val date = conn.getHeaderFieldDate("Date", 0L).takeIf { it > 0L }
            val newEtag = conn.getHeaderField("ETag")
            if (code != 200) return Fetched(code, null, newEtag, date)
            val body = conn.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                var total = 0
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > SharedLists.MAX_BYTES) return Fetched(code, null, newEtag, date)
                    out.write(buf, 0, n)
                }
                out.toString("UTF-8")
            }
            return Fetched(code, body, newEtag, date)
        } finally {
            conn.disconnect()
        }
    }

    // ---- Persistence ------------------------------------------------------------------------------

    private fun load(): State = runCatching {
        val p = prefs
        val firstSeen = p.getString(K_FIRST_SEEN, "").orEmpty().lineSequence().mapNotNull { line ->
            val key = line.substringBefore('\t')
            val ms = line.substringAfter('\t', "").toLongOrNull()
            if (key.isEmpty() || ms == null) null else key to ms
        }.toMap()
        State(
            blocked = p.getString(K_BLOCKED, "").orEmpty().lines().filter { it.isNotBlank() },
            blockEtag = p.getString(K_BLOCK_ETAG, null),
            blockLoaded = p.getBoolean(K_BLOCK_LOADED, false),
            remoteWhitelist = p.getString(K_WHITE, "").orEmpty().lines().mapNotNull { SharedLists.parseWhitelistEntry(it) },
            whiteEtag = p.getString(K_WHITE_ETAG, null),
            whiteLoaded = p.getBoolean(K_WHITE_LOADED, false),
            clock = WhitelistMaturity.Clock(firstSeen, p.getLong(K_LATEST_DATE, 0L)),
            lastCheckAt = p.getLong(K_LAST_CHECK, 0L),
            lastError = p.getString(K_LAST_ERROR, null),
        )
    }.getOrElse { State() }

    private fun save(s: State) {
        prefs.edit()
            .putString(K_BLOCKED, s.blocked.joinToString("\n"))
            .putString(K_BLOCK_ETAG, s.blockEtag)
            .putBoolean(K_BLOCK_LOADED, s.blockLoaded)
            .putString(K_WHITE, s.remoteWhitelist.joinToString("\n") { it.display })
            .putString(K_WHITE_ETAG, s.whiteEtag)
            .putBoolean(K_WHITE_LOADED, s.whiteLoaded)
            .putString(K_FIRST_SEEN, s.clock.firstSeen.entries.joinToString("\n") { "${it.key}\t${it.value}" })
            .putLong(K_LATEST_DATE, s.clock.latestServerDate)
            .putLong(K_LAST_CHECK, s.lastCheckAt)
            .putString(K_LAST_ERROR, s.lastError)
            .apply()
    }

    private companion object {
        const val PREFS = "shared_lists"
        const val K_BLOCKED = "blocked"
        const val K_BLOCK_ETAG = "block_etag"
        const val K_BLOCK_LOADED = "block_loaded"
        const val K_WHITE = "whitelist"
        const val K_WHITE_ETAG = "white_etag"
        const val K_WHITE_LOADED = "white_loaded"
        const val K_FIRST_SEEN = "white_first_seen"
        const val K_LATEST_DATE = "white_latest_date"
        const val K_LAST_CHECK = "last_check"
        const val K_LAST_ERROR = "last_error"
        const val MIN_GAP_MS = 60_000L
    }
}
