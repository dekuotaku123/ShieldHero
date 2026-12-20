package com.shieldhero.app.domain

import java.io.InputStream
import java.net.IDN

/**
 * Public Suffix List (https://publicsuffix.org) rule set.
 * Supports normal rules, wildcard rules (`*.ck`) and exception rules (`!www.ck`).
 */
class PublicSuffixList(lines: Sequence<String>) {
    private val exact = HashSet<String>()
    private val wildcard = HashSet<String>()
    private val exception = HashSet<String>()

    init {
        for (raw in lines) {
            val line = raw.trim().substringBefore(' ')
            if (line.isEmpty() || line.startsWith("//")) continue
            when {
                line.startsWith("!") -> exception += toAscii(line.substring(1))
                line.startsWith("*.") -> wildcard += toAscii(line.substring(2))
                else -> exact += toAscii(line)
            }
        }
    }

    val size: Int get() = exact.size + wildcard.size + exception.size

    /** Number of labels in the public suffix of [host] (at least 1, per the implicit `*` rule). */
    fun suffixLabelCount(host: String): Int {
        val labels = host.split('.')
        val n = labels.size
        for (i in 0 until n) {
            val candidate = labels.subList(i, n).joinToString(".")
            if (candidate in exception) return n - i - 1
            if (candidate in exact) return n - i
            if (i + 1 < n && labels.subList(i + 1, n).joinToString(".") in wildcard) return n - i
        }
        return 1
    }

    fun publicSuffix(host: String): String {
        val labels = host.split('.')
        val count = suffixLabelCount(host).coerceAtMost(labels.size)
        return labels.takeLast(count).joinToString(".")
    }

    /** The registrable ("root") domain, e.g. `news.bbc.co.uk` -> `bbc.co.uk`. Null if [host] is itself a suffix. */
    fun registrableDomain(host: String): String? {
        val labels = host.split('.')
        val count = suffixLabelCount(host)
        if (labels.size <= count) return null
        return labels.takeLast(count + 1).joinToString(".")
    }

    fun isPublicSuffix(host: String): Boolean = registrableDomain(host) == null

    companion object {
        const val ASSET_NAME = "PublicSuffixDatabase.list"

        fun parse(stream: InputStream): PublicSuffixList =
            stream.bufferedReader(Charsets.UTF_8).useLines { PublicSuffixList(it.toList().asSequence()) }

        internal fun toAscii(s: String): String = try {
            IDN.toASCII(s.lowercase(), IDN.ALLOW_UNASSIGNED).lowercase()
        } catch (_: IllegalArgumentException) {
            s.lowercase()
        }
    }
}

object DomainNormalizer {
    private val schemeRegex = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://")
    private val hostChars = Regex("^[a-z0-9._-]+$")
    private val ipv4 = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")

    /**
     * Extracts a normalised ASCII host from a URL, URL-bar text or bare domain.
     * Returns null for things that are not hosts (e.g. a search query typed in the URL bar).
     */
    fun host(input: String): String? {
        var s = input.trim()
        if (s.isEmpty() || s.any { it.isWhitespace() }) return null
        s = s.replace(schemeRegex, "")
        var authority = s.substringBefore('/').substringBefore('?').substringBefore('#')
        authority = authority.substringAfterLast('@')
        if (authority.startsWith("[")) {
            val v6 = authority.substringAfter('[').substringBefore(']')
            return v6.lowercase().ifEmpty { null }
        }
        authority = authority.substringBefore(':').trimEnd('.')
        if (authority.isEmpty()) return null
        val ascii = PublicSuffixList.toAscii(authority)
        if (!hostChars.matches(ascii)) return null
        if (!ascii.contains('.')) return if (ascii == "localhost") ascii else null
        if (ascii.startsWith('.') || ascii.contains("..")) return null
        return ascii
    }

    /** Normalises user input for a domain rule: host without a leading `www.`. */
    fun ruleValue(input: String): String? {
        val h = host(input) ?: return null
        return stripWww(h)
    }

    fun stripWww(host: String): String =
        if (host.startsWith("www.") && host.count { it == '.' } >= 2) host.removePrefix("www.") else host

    fun isIpLiteral(host: String): Boolean = ipv4.matches(host) || host.contains(':')
}

sealed interface DomainVerdict {
    data object NoMatch : DomainVerdict
    data class Allowed(val rule: String) : DomainVerdict
    data class Blocked(val rule: String) : DomainVerdict
}

/**
 * Matches hosts against blocked and allowed domains. A rule matches the domain itself and every
 * subdomain. The allowlist always overrides the blocklist.
 */
class DomainMatcher(
    private val psl: PublicSuffixList,
    blocked: Collection<String>,
    allowed: Collection<String>,
) {
    private val blockedSet = blocked.mapNotNull { DomainNormalizer.ruleValue(it) }.toHashSet()
    private val allowedSet = allowed.mapNotNull { DomainNormalizer.ruleValue(it) }.toHashSet()

    /** Whole top-level domains, written as `.xxx` (or a bare label such as `xxx`). */
    private val blockedTlds = blocked.map { it.trim().lowercase().removePrefix(".") }
        .filter { it.isNotEmpty() && !it.contains('.') && it.all { c -> c.isLetterOrDigit() || c == '-' } }
        .map { PublicSuffixList.toAscii(it) }.toHashSet()

    fun match(urlOrHost: String): DomainVerdict {
        val host = DomainNormalizer.host(urlOrHost) ?: return DomainVerdict.NoMatch
        val candidates = candidates(host)
        candidates.firstOrNull { it in allowedSet }?.let { return DomainVerdict.Allowed(it) }
        candidates.firstOrNull { it in blockedSet }?.let { return DomainVerdict.Blocked(it) }
        val tld = host.substringAfterLast('.')
        if (tld in blockedTlds && !DomainNormalizer.isIpLiteral(host)) return DomainVerdict.Blocked(".$tld")
        return DomainVerdict.NoMatch
    }

    fun isBlocked(urlOrHost: String): Boolean = match(urlOrHost) is DomainVerdict.Blocked

    /** The host and each parent domain down to (and including) the registrable domain. */
    private fun candidates(host: String): List<String> {
        if (DomainNormalizer.isIpLiteral(host)) return listOf(host)
        val labels = host.split('.')
        val minLabels = (psl.suffixLabelCount(host) + 1).coerceAtMost(labels.size)
        return (0..labels.size - minLabels).map { labels.subList(it, labels.size).joinToString(".") }
    }

    fun rootDomain(urlOrHost: String): String? =
        DomainNormalizer.host(urlOrHost)?.let { if (DomainNormalizer.isIpLiteral(it)) it else psl.registrableDomain(it) ?: it }
}
