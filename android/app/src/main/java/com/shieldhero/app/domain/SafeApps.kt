package com.shieldhero.app.domain

/**
 * "Safe apps" are skipped by every on-screen filter (app blocking, page scanning, browser
 * blocking, Reddit/feeds guards) and bypass the DNS filter.
 *
 * A block or daily limit the user put on the same app still applies: it is the more specific choice.
 *
 * Because a safe app is a hole in protection, adding one only takes effect after a
 * [COOLDOWN_MS] wait, unless an accountability partner approves it with their code.
 * Removing an app from the list re-enables filtering immediately.
 *
 * Stored as strings "package|activeAtMillis" in settings.
 */
object SafeApps {
    const val COOLDOWN_MS = 48L * 60 * 60 * 1000

    data class Entry(val packageName: String, val activeAt: Long) {
        fun isActive(now: Long) = now >= activeAt
        fun remainingMs(now: Long) = (activeAt - now).coerceAtLeast(0)
    }

    fun encode(e: Entry) = "${e.packageName}|${e.activeAt}"

    fun parse(raw: Set<String>): List<Entry> = raw.mapNotNull { s ->
        val i = s.lastIndexOf('|')
        if (i <= 0) return@mapNotNull null
        val at = s.substring(i + 1).toLongOrNull() ?: return@mapNotNull null
        Entry(s.substring(0, i), at)
    }.sortedBy { it.packageName }

    fun activePackages(raw: Set<String>, now: Long): Set<String> =
        parse(raw).filter { it.isActive(now) }.map { it.packageName }.toSet()

    /** Whether [pkg] is left alone completely: an active safe app without a block or limit of its own. */
    fun isExempt(entries: List<Entry>, pkg: String, now: Long, hasAppRule: () -> Boolean): Boolean =
        entries.any { it.packageName == pkg && it.isActive(now) } && !hasAppRule()

    /** Settings screens (tamper guard) and ShieldHero itself can never be exempted. */
    fun canBeSafe(pkg: String, ownPackage: String): Boolean =
        pkg != ownPackage && pkg !in BuiltInLists.settingsPackages

    /** New set after requesting [pkg]: active immediately if partner-approved, else after the cooldown. */
    fun request(raw: Set<String>, pkg: String, now: Long, partnerApproved: Boolean): Set<String> {
        val existing = parse(raw).firstOrNull { it.packageName == pkg }
        val activeAt = when {
            partnerApproved -> now
            existing != null -> existing.activeAt // re-requesting never resets/shortens a pending cooldown
            else -> now + COOLDOWN_MS
        }
        return parse(raw).filter { it.packageName != pkg }.map(::encode).toSet() + encode(Entry(pkg, activeAt))
    }

    fun remove(raw: Set<String>, pkg: String): Set<String> =
        parse(raw).filter { it.packageName != pkg }.map(::encode).toSet()

    /** Imported backups can't smuggle in already-active entries: every import restarts the cooldown. */
    fun fromBackup(packages: List<String>, now: Long): Set<String> =
        packages.distinct().map { encode(Entry(it, now + COOLDOWN_MS)) }.toSet()
}
