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
class Undo(val keys: List<String> = emptyList(), val createdAt: Long = 0L, val allows: (String) -> Boolean = { true }) {
    constructor(key: String, allows: (String) -> Boolean = { true }) : this(listOf(key), 0L, allows)
}
