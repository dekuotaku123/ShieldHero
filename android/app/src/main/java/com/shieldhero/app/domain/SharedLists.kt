package com.shieldhero.app.domain

import java.net.URLDecoder

/**
 * One whitelist line: a host plus an optional path prefix, e.g. `reddit.com/r/EarthPorn`.
 * It covers the host's subdomains (www., old., m., ...) and every path under the prefix.
 * [host] and [path] are lower case; [display] keeps the spelling from the list (used to split
 * names like "EarthPorn" into words).
 */
data class WhitelistEntry(val host: String, val path: String, val display: String) {
    /** Identity of the entry (case-insensitive), used for the 24-hour wait bookkeeping. */
    val key: String get() = host + path

    /** The entry's name: last path segment, or the first label of a bare host. */
    val name: String
        get() = if (path.isEmpty()) host.substringBefore('.')
        else display.trimEnd('/').substringAfterLast('/').ifEmpty { path.substringAfterLast('/') }

    /**
     * Matches the name as written in page text or a URL: "EarthPorn", "earthporn", "Earth Porn",
     * "earth_porn", optionally with an "r/" prefix. Null when the name has no letters or digits.
     */
    val nameRegex: Regex? by lazy {
        val parts = name.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
            .flatMap { it.split(CAMEL) }.filter { it.isNotEmpty() }
        if (parts.isEmpty()) null
        else Regex(
            "(?<![\\p{L}\\p{N}])(?:r/)?" + parts.joinToString("[\\s\\-_.]*") { Regex.escape(it) } + "(?![\\p{L}\\p{N}])",
            RegexOption.IGNORE_CASE,
        )
    }

    private companion object {
        val CAMEL = Regex("(?<=[\\p{Ll}\\p{N}])(?=\\p{Lu})|(?<=\\p{Lu})(?=\\p{Lu}\\p{Ll})")
    }
}

/** What the engine needs from the shared lists right now. */
data class SharedListsSnapshot(
    /** Sites from the GitHub blocklist (normalised hosts). */
    val blocked: List<String> = emptyList(),
    /** Built-in whitelist plus GitHub entries whose 24-hour wait is over (adult refusal is applied later). */
    val whitelist: List<WhitelistEntry> = emptyList(),
    /** Trusted sites whose wait is over: never blocked as a whole for explicit text (adult refusal is applied later). */
    val trusted: List<String> = emptyList(),
) {
    companion object { val EMPTY = SharedListsSnapshot() }
}

/** Parsing, matching and the 24-hour rule for the shared lists on GitHub. Pure Kotlin, unit-tested. */
object SharedLists {
    private const val BASE = "https://raw.githubusercontent.com/dekuotaku123/ShieldHero/main/lists/"
    const val BLOCKLIST_URL = BASE + "blocklist.txt"
    const val WHITELIST_URL = BASE + "whitelist.txt"
    const val TRUSTED_URL = BASE + "trusted-sites.txt"
    /** Where the lists are edited, as shown in the app. */
    const val SOURCE_LABEL = "github.com/dekuotaku123/ShieldHero (lists folder)"
    const val BUILT_IN_ASSET = "shared_whitelist.txt"
    const val BUILT_IN_TRUSTED_ASSET = "shared_trusted.txt"

    const val MAX_BYTES = 512 * 1024
    const val MAX_ENTRIES = 5_000
    const val WHITELIST_WAIT_MS = 24 * 3_600_000L
    const val CHECK_INTERVAL_MS = 3 * 3_600_000L
    const val TIMEOUT_MS = 15_000

    private val schemeRegex = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://")

    /**
     * Entry lines of a list file: trimmed, not blank, not a `#` comment. Null when the file must be
     * ignored as a whole (over [MAX_BYTES] or over [MAX_ENTRIES] entry lines).
     */
    fun entryLines(text: String): List<String>? {
        if (text.length > MAX_BYTES || text.toByteArray(Charsets.UTF_8).size > MAX_BYTES) return null
        val lines = text.lineSequence().map { it.trim().trimStart('\uFEFF') }.filter { it.isNotEmpty() && !it.startsWith("#") }.toList()
        return if (lines.size > MAX_ENTRIES) null else lines
    }

    /** Blocklist file -> distinct hosts. Null when the file is ignored. Invalid lines are skipped. */
    fun parseBlocklist(text: String): List<String>? = entryLines(text)?.mapNotNull(::parseBlockEntry)?.distinct()

    /** `example.com` (a site, no path). A scheme or a trailing `/` is tolerated. */
    fun parseBlockEntry(line: String): String? {
        val s = line.trim().lowercase().replace(schemeRegex, "").trimEnd('/')
        if (s.isEmpty() || s.contains('/') || s.contains('?') || s.contains('#') || s.contains('@')) return null
        val host = DomainNormalizer.ruleValue(s) ?: return null
        return host.takeIf { it.contains('.') || DomainNormalizer.isIpLiteral(it) }
    }

    /** Whitelist file -> distinct entries. Null when the file is ignored. Invalid lines are skipped. */
    fun parseWhitelist(text: String): List<WhitelistEntry>? = entryLines(text)?.mapNotNull(::parseWhitelistEntry)?.distinctBy { it.key }

    fun parseWhitelistEntry(line: String): WhitelistEntry? {
        val s = line.trim().replace(schemeRegex, "")
        if (s.isEmpty() || s.any { it.isWhitespace() } || s.contains('?') || s.contains('#') || s.contains('@')) return null
        val authority = s.substringBefore('/')
        if (authority.contains(':')) return null
        val host = DomainNormalizer.host(authority)?.let(DomainNormalizer::stripWww) ?: return null
        if (!host.contains('.') || DomainNormalizer.isIpLiteral(host)) return null
        val rawPath = if (s.contains('/')) "/" + s.substringAfter('/') else ""
        val path = normalizePath(rawPath) ?: return null
        val displayPath = rawPath.split('/').filter { it.isNotEmpty() }.joinToString("/")
        return WhitelistEntry(host, path, if (displayPath.isEmpty()) host else "$host/$displayPath")
    }

    /** Percent-decoded, lower case, no empty segments, no trailing slash. "" for the root. Null if invalid. */
    internal fun normalizePath(raw: String): String? {
        val decoded = percentDecode(raw)
        val segments = decoded.split('/').filter { it.isNotEmpty() }
        if (segments.any { it == "." || it == ".." || it.any { c -> c.isWhitespace() } }) return null
        return if (segments.isEmpty()) "" else segments.joinToString("/", prefix = "/").lowercase()
    }

    private fun percentDecode(s: String): String =
        if (!s.contains('%')) s else try {
            URLDecoder.decode(s.replace("+", "%2B"), "UTF-8")
        } catch (_: Exception) {
            s
        }

    /** Host, normalised path and the rest (query / fragment) of a URL or URL-bar text. */
    internal data class UrlParts(val host: String, val path: String, val tail: String)

    internal fun splitUrl(url: String): UrlParts? {
        val host = DomainNormalizer.host(url) ?: return null
        val s = url.trim().replace(schemeRegex, "")
        val authEnd = s.indexOfFirst { it == '/' || it == '?' || it == '#' }.let { if (it < 0) s.length else it }
        val rest = s.substring(authEnd)
        val pathEnd = rest.indexOfFirst { it == '?' || it == '#' }.let { if (it < 0) rest.length else it }
        val path = normalizePath(rest.substring(0, pathEnd)) ?: return null
        return UrlParts(host, path, rest.substring(pathEnd))
    }

    /**
     * Rule 6: built-in adult sites can never be whitelisted. An entry is refused when its host is
     * (or is under) a built-in adult domain or adult TLD; a bare host (no path) is also refused when
     * its name contains a built-in adult keyword, since a bare host exempts its whole name.
     */
    class AdultGuard(psl: PublicSuffixList) {
        private val adult = BuiltInLists.category("adult")
        private val domains = DomainMatcher(psl, adult?.domains.orEmpty(), emptyList())
        private val keywords = adult?.keywords.orEmpty().map { it.lowercase().replace(" ", "") }.filter { it.length >= 3 }

        fun refuses(e: WhitelistEntry): Boolean {
            if (domains.isBlocked(e.host)) return true
            if (e.path.isEmpty()) {
                val compact = e.host.replace(Regex("[^a-z0-9]"), "")
                if (keywords.any { compact.contains(it) }) return true
            }
            return false
        }
    }

    /** Trusted-sites file -> distinct hosts (same format as the blocklist). Null when the file is ignored. */
    fun parseTrusted(text: String): List<String>? = parseBlocklist(text)

    /**
     * Trusted sites in force. The bundled ones need no wait, but once GitHub's file was read
     * ([loaded]) it decides: a site removed there is no longer trusted. Other sites wait 24 h.
     */
    fun activeTrusted(builtIn: List<String>, remote: List<String>, loaded: Boolean, clock: WhitelistMaturity.Clock): List<String> =
        if (!loaded) builtIn else remote.filter { it in builtIn || WhitelistMaturity.isActive(clock, it) }

    /** False for sites that can never be trusted: built-in adult sites, IP addresses and whole suffixes (co.uk, github.io). */
    fun canTrust(host: String, psl: PublicSuffixList): Boolean {
        if (DomainNormalizer.isIpLiteral(host) || psl.isPublicSuffix(host)) return false
        return parseWhitelistEntry(host)?.let { !adultGuard(psl).refuses(it) } == true
    }

    @Volatile private var guardCache: Pair<PublicSuffixList, AdultGuard>? = null

    fun adultGuard(psl: PublicSuffixList): AdultGuard {
        guardCache?.let { (p, g) -> if (p === psl) return g }
        return AdultGuard(psl).also { guardCache = psl to it }
    }

    /** Whitelist entries that may be used (adult-refused ones dropped). */
    fun usable(entries: List<WhitelistEntry>, psl: PublicSuffixList): List<WhitelistEntry> {
        val guard = adultGuard(psl)
        return entries.filterNot(guard::refuses).distinctBy { it.key }
    }
}

/**
 * The 24-hour wait for GitHub whitelist entries, timed by GitHub's clock (the HTTP `Date` header of
 * each check), never the phone's: winding the phone clock forward can't skip it.
 *  - An entry's firstSeen is the Date of the first check that saw it.
 *  - It is active once the latest Date seen is at least 24 h after firstSeen.
 *  - No usable Date: nothing is recorded and nothing matures.
 *  - The latest Date only ever goes up, and a new entry is stamped with at least that latest Date,
 *    so a Date that goes backwards can't make anything mature sooner.
 *  - An entry that leaves the list is forgotten; adding it again restarts the wait.
 */
object WhitelistMaturity {
    data class Clock(val firstSeen: Map<String, Long> = emptyMap(), val latestServerDate: Long = 0L)

    /** After a check that returned the current list [keys] (also on 304) with response Date [serverDate]. */
    fun update(prev: Clock, keys: Collection<String>, serverDate: Long?): Clock {
        val present = keys.toHashSet()
        val kept = prev.firstSeen.filterKeys { it in present }
        if (serverDate == null || serverDate <= 0L) return Clock(kept, prev.latestServerDate)
        val latest = maxOf(prev.latestServerDate, serverDate)
        val added = present.filter { it !in kept }.associateWith { latest }
        return Clock(kept + added, latest)
    }

    fun isActive(clock: Clock, key: String): Boolean {
        val first = clock.firstSeen[key] ?: return false
        return clock.latestServerDate - first >= SharedLists.WHITELIST_WAIT_MS
    }

    /** GitHub time still to wait (0 when active, null when not seen with a Date yet). */
    fun remainingMs(clock: Clock, key: String): Long? {
        val first = clock.firstSeen[key] ?: return null
        return (first + SharedLists.WHITELIST_WAIT_MS - clock.latestServerDate).coerceAtLeast(0L)
    }
}

/** Finds the whitelist entry covering a URL and strips the entry's name for word checks. */
class WhitelistMatcher(entries: List<WhitelistEntry>) {
    private val byHost: Map<String, List<WhitelistEntry>> = entries.groupBy { it.host }

    val size: Int = entries.size

    /** The most specific entry covering [url], or null. */
    fun match(url: String): WhitelistEntry? {
        if (byHost.isEmpty()) return null
        val parts = SharedLists.splitUrl(url) ?: return null
        return matchParts(parts)
    }

    private fun matchParts(parts: SharedLists.UrlParts): WhitelistEntry? {
        var host = parts.host
        while (true) {
            byHost[host]?.filter { e -> e.path.isEmpty() || parts.path == e.path || parts.path.startsWith(e.path + "/") }
                ?.maxByOrNull { it.path.length }?.let { return it }
            val dot = host.indexOf('.')
            if (dot < 0) return null
            host = host.substring(dot + 1)
            if (!host.contains('.')) return null
        }
    }

    /**
     * The text keyword rules should see for [url]: null when no entry covers it (check the URL as is).
     * Otherwise the entry's part is cut out (the path prefix, or the host for a bare-host entry) and
     * the entry's name is removed from what is left, so "porn" in "EarthPorn" can't fire but a word
     * elsewhere in the address (a post title, a query) still does.
     */
    fun keywordText(url: String): String? {
        if (byHost.isEmpty()) return null
        val parts = SharedLists.splitUrl(url) ?: return null
        val e = matchParts(parts) ?: return null
        val rest = if (e.path.isEmpty()) parts.path + parts.tail else parts.host + parts.path.removePrefix(e.path) + parts.tail
        return stripName(e, rest)
    }

    /** [text] (page or screen text) with the name of the entry covering [url] removed; unchanged if none. */
    fun stripName(url: String, text: String): String {
        val e = match(url) ?: return text
        return stripName(e, text)
    }

    private fun stripName(e: WhitelistEntry, text: String): String = e.nameRegex?.replace(text, " ") ?: text
}
