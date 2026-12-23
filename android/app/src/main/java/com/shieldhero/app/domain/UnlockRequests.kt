package com.shieldhero.app.domain

/**
 * One request to make one protected change. Typing the text starts it for that change only; a
 * day later that change (and nothing else) can be made, once.
 *
 * [requestedAt] is 0 when the request was used and only the short window after it is left
 * ([grantedUntil], so the same change can be repeated, or finished by a background service).
 */
data class UnlockRequest(val key: String, val label: String, val requestedAt: Long, val grantedUntil: Long = 0) {
    val pending: Boolean get() = requestedAt > 0
    fun readyAt(): Long = requestedAt + StrictModePolicy.COOLDOWN_MS
    fun expiresAt(): Long = readyAt() + StrictModePolicy.COOLDOWN_GRACE_MS
    fun isReady(now: Long): Boolean = pending && now >= readyAt() && now <= expiresAt()
    fun windowOpen(now: Long): Boolean = now < grantedUntil
}

/**
 * Per-change unlock requests, stored as one string: one line per request,
 * `requestedAt<TAB>grantedUntil<TAB>key<TAB>label`. Tabs and line breaks are removed from the fields.
 */
object UnlockRequests {
    /** A request carried over from before requests were per change: usable once, by whichever change comes first. */
    const val ANY_KEY = "*any*"
    const val ANY_LABEL = "Any one change (asked before this update)"
    /** Pausing protection (any length, from the app or the block screen's Emergency pause). */
    const val PAUSE_KEY = "pause"

    fun clean(field: String): String = field.replace(Regex("[\\t\\r\\n]+"), " ").trim()

    fun serialize(list: List<UnlockRequest>): String = list.joinToString("\n") {
        "${it.requestedAt}\t${it.grantedUntil}\t${clean(it.key)}\t${clean(it.label)}"
    }

    fun parse(raw: String?): List<UnlockRequest> {
        if (raw.isNullOrBlank()) return emptyList()
        return raw.split('\n').mapNotNull { line ->
            val p = line.split('\t', limit = 4)
            if (p.size < 4) return@mapNotNull null
            val requestedAt = p[0].toLongOrNull() ?: return@mapNotNull null
            val grantedUntil = p[1].toLongOrNull() ?: return@mapNotNull null
            if (p[2].isEmpty()) return@mapNotNull null
            UnlockRequest(p[2], p[3], requestedAt, grantedUntil)
        }.distinctBy { it.key }
    }

    /** Adds the old single request (pre per-change requests) as an "any one change" request. */
    fun withLegacy(list: List<UnlockRequest>, oldRequestedAt: Long): List<UnlockRequest> =
        if (oldRequestedAt <= 0 || list.any { it.key == ANY_KEY }) list
        else list + UnlockRequest(ANY_KEY, ANY_LABEL, oldRequestedAt)

    /**
     * The request that decides [key]: its own if that one is ready, else a ready "any one change"
     * request, else its own (waiting or expired), else the "any one change" one.
     */
    fun applicable(list: List<UnlockRequest>, key: String, now: Long): UnlockRequest? {
        val own = list.firstOrNull { it.key == key && it.pending }
        if (own != null && own.isReady(now)) return own
        val any = if (key == ANY_KEY) null else list.firstOrNull { it.key == ANY_KEY && it.pending }
        if (any != null && any.isReady(now)) return any
        return own ?: any
    }

    fun windowUntil(list: List<UnlockRequest>, key: String): Long = list.firstOrNull { it.key == key }?.grantedUntil ?: 0L

    /** What [StrictModePolicy.evaluate] needs to decide the change [key]. */
    fun state(list: List<UnlockRequest>, key: String, protectionOn: Boolean, strictUntil: Long, now: Long) = ProtectionState(
        protectionOn = protectionOn,
        strictUntil = strictUntil,
        unlockRequestedAt = applicable(list, key, now)?.requestedAt ?: 0L,
        unlockedUntil = windowUntil(list, key),
    )

    /** Typing the text for [key]: starts (or restarts) that change's one-day wait. */
    fun start(list: List<UnlockRequest>, key: String, label: String, now: Long): List<UnlockRequest> {
        val old = list.firstOrNull { it.key == key }
        val next = (old ?: UnlockRequest(key, label, 0)).copy(label = label, requestedAt = now)
        return list.filterNot { it.key == key } + next
    }

    /** Cancels the request that decides [key] (its own, or the "any one change" one). */
    fun cancel(list: List<UnlockRequest>, key: String, now: Long): List<UnlockRequest> {
        val target = applicable(list, key, now) ?: return list
        return list.mapNotNull { if (it.key == target.key) it.copy(requestedAt = 0).takeIf { r -> r.windowOpen(now) } else it }
    }

    /** Removes the request with exactly this key (the status card's Cancel button). */
    fun remove(list: List<UnlockRequest>, key: String): List<UnlockRequest> = list.filterNot { it.key == key }

    /**
     * Uses the ready request that decides [key] (if any) and opens [key]'s short window until [until].
     * The used request is gone: the next change needs its own.
     */
    fun grant(list: List<UnlockRequest>, key: String, now: Long, until: Long): List<UnlockRequest> {
        val used = applicable(list, key, now)?.takeIf { it.isReady(now) }
        var out = list
        if (used != null) out = out.mapNotNull { if (it.key == used.key) it.copy(requestedAt = 0).takeIf { r -> r.key == key } else it }
        return openWindow(out, key, until)
    }

    /** Opens [key]'s short window without using a request (an undo of a change just made). */
    fun openWindow(list: List<UnlockRequest>, key: String, until: Long, label: String = key): List<UnlockRequest> {
        val old = list.firstOrNull { it.key == key }
        val next = (old ?: UnlockRequest(key, label, 0)).copy(grantedUntil = maxOf(until, old?.grantedUntil ?: 0L))
        return list.filterNot { it.key == key } + next
    }

    /** Drops used requests whose window has closed and requests that ran past their grace day. */
    fun prune(list: List<UnlockRequest>, now: Long): List<UnlockRequest> = list.filter { r ->
        r.windowOpen(now) || (r.pending && now <= r.expiresAt())
    }

    /** Requests to show in the status card (waiting or ready), oldest first. */
    fun visible(list: List<UnlockRequest>, now: Long): List<UnlockRequest> =
        list.filter { it.pending && now <= it.expiresAt() }.sortedBy { it.requestedAt }
}
