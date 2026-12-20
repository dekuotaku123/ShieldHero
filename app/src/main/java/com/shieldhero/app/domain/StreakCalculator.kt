package com.shieldhero.app.domain

import java.util.concurrent.TimeUnit

data class StreakPeriod(val id: Long, val startedAt: Long, val endedAt: Long?)

data class StreakBreakdown(val days: Long, val hours: Long, val minutes: Long, val seconds: Long)

object StreakCalculator {
    val MILESTONE_DAYS = listOf(1, 3, 7, 14, 30, 90, 180, 365)
    private val DAY = TimeUnit.DAYS.toMillis(1)

    fun elapsed(startedAt: Long, now: Long): Long = (now - startedAt).coerceAtLeast(0)

    fun breakdown(ms: Long): StreakBreakdown {
        val total = ms.coerceAtLeast(0) / 1000
        return StreakBreakdown(total / 86_400, (total % 86_400) / 3600, (total % 3600) / 60, total % 60)
    }

    fun reachedMilestones(elapsedMs: Long): List<Int> = MILESTONE_DAYS.filter { elapsedMs >= it * DAY }

    fun nextMilestone(elapsedMs: Long): Int? = MILESTONE_DAYS.firstOrNull { elapsedMs < it * DAY }

    /** Progress 0..1 from the previous milestone to the next one. */
    fun progressToNext(elapsedMs: Long): Float {
        val next = nextMilestone(elapsedMs) ?: return 1f
        val prev = reachedMilestones(elapsedMs).lastOrNull() ?: 0
        val span = (next - prev) * DAY
        return ((elapsedMs - prev * DAY).toFloat() / span).coerceIn(0f, 1f)
    }

    /** Milestones crossed when moving from [previousMs] to [currentMs]. */
    fun newlyReached(previousMs: Long, currentMs: Long): List<Int> =
        MILESTONE_DAYS.filter { previousMs < it * DAY && currentMs >= it * DAY }

    fun duration(period: StreakPeriod, now: Long): Long = elapsed(period.startedAt, period.endedAt ?: now)

    fun longest(periods: Collection<StreakPeriod>, now: Long): Long = periods.maxOfOrNull { duration(it, now) } ?: 0L

    fun current(periods: Collection<StreakPeriod>): StreakPeriod? =
        periods.filter { it.endedAt == null }.maxByOrNull { it.startedAt }

    /**
     * Ends the open streak at [now] and starts a new one. Closed periods are kept, so the longest
     * streak is preserved. Returns the updated list (the new period has id 0 until saved).
     */
    fun relapse(periods: List<StreakPeriod>, now: Long): List<StreakPeriod> {
        val closed = periods.map { if (it.endedAt == null) it.copy(endedAt = now) else it }
        return closed + StreakPeriod(id = 0, startedAt = now, endedAt = null)
    }
}
