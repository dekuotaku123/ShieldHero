package com.shieldhero.app.domain

/**
 * Mistakes can be undone: for [WINDOW_MS] after a change that made protection *stronger* (adding a
 * rule, switching something on, lowering a limit...), undoing exactly that change needs no unlock.
 * It only ever goes back to how things were before the change, so it can't weaken anything that
 * was already in place. Not while Strict Mode is on (checked by the caller).
 *
 * Recent changes are stored as `key<US>value<US>atMillis` strings, e.g. `quota:12<US>30<US>...`
 * (the value is what to allow going back to, such as the old limit).
 */
object UndoWindow {
    const val WINDOW_MS = 10 * 60_000L

    /**
     * Scroll limit (daily time allowance) arrived in 1.4.8, published at this moment. Apps blocked before it
     * could only be blocked fully, even when a time limit was meant (e.g. "Instagram, 30 minutes"). Once, in
     * the first [LEGACY_GRACE_MS] after updating to 1.5.2 or later, such a block can be turned into a limit
     * of at most [LEGACY_MAX_MINUTES] a day without the unlock (never in Strict Mode, never removed outright).
     */
    const val LIMITS_FEATURE_AT = 1_797_951_388_000L // 2026-12-22T14:56:28Z, v1.4.8
    const val LEGACY_GRACE_MS = 24 * 3_600_000L
    const val LEGACY_MAX_MINUTES = 60

    /** True when an always-blocked rule made at [createdAt] may get [minutes] a day without the unlock, given the grace end. */
    fun legacyLimitAllowed(createdAt: Long, minutes: Int, graceUntil: Long, now: Long): Boolean =
        createdAt in 1 until LIMITS_FEATURE_AT && minutes in 1..LEGACY_MAX_MINUTES && now < graceUntil
    private const val SEP = '\u001F'

    data class Change(val key: String, val value: String, val at: Long)

    fun isOpen(at: Long, now: Long): Boolean = at > 0 && now >= at && now - at < WINDOW_MS

    /** Whole minutes left to undo a change made at [at] (at least 1 while it is open, 0 once closed). */
    fun minutesLeft(at: Long, now: Long): Int = if (!isOpen(at, now)) 0 else ((WINDOW_MS - (now - at) + 59_999) / 60_000).toInt()

    fun parse(raw: Set<String>): List<Change> = raw.mapNotNull { s ->
        val parts = s.split(SEP)
        if (parts.size != 3) return@mapNotNull null
        parts[2].toLongOrNull()?.let { Change(parts[0], parts[1], it) }
    }

    private fun encode(c: Change) = "${c.key}$SEP${c.value}$SEP${c.at}"

    /** The open change recorded under [key], if any. */
    fun find(raw: Set<String>, key: String, now: Long): Change? = parse(raw).firstOrNull { it.key == key && isOpen(it.at, now) }

    /**
     * Records a change. If one is already open under the same key it is kept as it is (its value is
     * the state before the first change, which is what undo goes back to, and its time isn't extended).
     * Closed changes are dropped.
     */
    fun record(raw: Set<String>, key: String, value: String, now: Long): Set<String> {
        val open = parse(raw).filter { isOpen(it.at, now) }
        if (open.any { it.key == key }) return open.map(::encode).toSet()
        return (open + Change(key, value, now)).map(::encode).toSet()
    }

    /** Removes the change under [key] (it was undone) and any closed ones. */
    fun consume(raw: Set<String>, key: String, now: Long): Set<String> =
        parse(raw).filter { it.key != key && isOpen(it.at, now) }.map(::encode).toSet()
}

/**
 * Describes how a protected change could be an undo: of a rule created at [createdAt], or of a
 * recorded change under one of [keys] whose stored value passes [allows] (e.g. "new limit <= old").
 */
class Undo(
    val keys: List<String> = emptyList(),
    val createdAt: Long = 0L,
    /** Turning a block made before Scroll limit existed into a limit of [legacyMinutes] (see UndoWindow.LIMITS_FEATURE_AT); 0 = not this case. */
    val legacyMinutes: Int = 0,
    val allows: (String) -> Boolean = { true },
) {
    constructor(key: String, allows: (String) -> Boolean = { true }) : this(listOf(key), 0L, 0, allows)
}
