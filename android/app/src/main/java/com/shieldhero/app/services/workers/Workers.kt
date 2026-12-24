package com.shieldhero.app.services.workers

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.shieldhero.app.container
import com.shieldhero.app.data.db.StreakEntity
import com.shieldhero.app.domain.ScheduleEvaluator
import com.shieldhero.app.domain.StreakCalculator
import com.shieldhero.app.services.Notifications
import com.shieldhero.app.services.update.AppUpdater
import kotlinx.coroutines.CancellationException
import java.time.Duration
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.concurrent.TimeUnit

/**
 * Runs every 15 minutes: announces schedules that just started, checks streak milestones and
 * prunes old block events. Blocking itself is evaluated live by the engine.
 */
class ScheduleWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val c = applicationContext.container
        val s = c.settings.current()
        val now = System.currentTimeMillis()

        val schedules = c.db.scheduleDao().getAll().map { it.toDomain() }
        val active = ScheduleEvaluator.activeProfileIds(schedules, LocalDateTime.now(ZoneId.systemDefault()))
        val previous = s.lastScheduleProfiles.mapNotNull { it.toLongOrNull() }.toSet()
        val started = active - previous
        if (started.isNotEmpty()) {
            val names = started.mapNotNull { c.db.profileDao().getById(it)?.name }
            if (names.isNotEmpty()) {
                Notifications.post(
                    applicationContext, Notifications.ID_SCHEDULE, Notifications.CH_ALERTS,
                    "Schedule started", "${names.joinToString()} is now active.", s.disguiseNotifications,
                )
            }
        }
        c.settings.setLastScheduleProfiles(active.map { it.toString() }.toSet())

        // Streak milestones (checked against the window since the previous run).
        val streak = c.db.streakDao().getCurrent() ?: StreakEntity(startedAt = now).also { c.db.streakDao().insert(it) }
        val elapsed = StreakCalculator.elapsed(streak.startedAt, now)
        val reached = StreakCalculator.newlyReached(elapsed - TimeUnit.MINUTES.toMillis(15), elapsed)
        reached.lastOrNull()?.let { days ->
            Notifications.post(
                applicationContext, Notifications.ID_MILESTONE, Notifications.CH_ALERTS,
                "$days-day streak!", "You've stayed clean for $days ${if (days == 1) "day" else "days"}. Keep going.", s.disguiseNotifications,
            )
        }

        c.db.eventDao().deleteOlderThan(now - TimeUnit.DAYS.toMillis(400))
        return Result.success()
    }
}

/** Posts a short recap of the last 24 hours. */
class DailySummaryWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val c = applicationContext.container
        val s = c.settings.current()
        val since = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(1)
        val blocked = c.db.eventDao().countSince(since)
        val focus = c.db.focusDao().minutesSince(since)
        Notifications.post(
            applicationContext, Notifications.ID_SUMMARY, Notifications.CH_SUMMARY,
            "Your day with ShieldHero", summaryText(blocked, focus), s.disguiseNotifications,
        )
        return Result.success(androidx.work.workDataOf(KEY_BLOCKED to blocked, KEY_FOCUS to focus))
    }

    companion object {
        const val KEY_BLOCKED = "blocked"
        const val KEY_FOCUS = "focus"

        fun summaryText(blocked: Int, focusMinutes: Int): String =
            "Blocked $blocked ${if (blocked == 1) "attempt" else "attempts"} and focused for $focusMinutes min in the last 24 hours."
    }
}

/** Re-checks every permission protection depends on and (re)posts the "protection is off" alert. */
class PermissionCheckWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        com.shieldhero.app.services.PermissionWatchdog.checkNow(applicationContext)
        return Result.success()
    }
}

/** Every 6 hours (when online): updates ShieldHero from GitHub in the background, see AppUpdater.runInBackground. */
class UpdateCheckWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try {
        AppUpdater.runInBackground(applicationContext, installOnly = inputData.getBoolean(KEY_INSTALL_ONLY, false))
        Result.success()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        // A few quick retries; after that the next 6-hourly run tries again.
        if (runAttemptCount < 3) Result.retry() else Result.success()
    }

    companion object {
        const val KEY_INSTALL_ONLY = "install_only"
    }
}

/**
 * Every 30 minutes (on any network): fetches the shared lists if the last check is over 3 hours old.
 * A failed check is not retried early; the last good lists stay in use until the next one.
 */
class SharedListsWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        runCatching { applicationContext.container.sharedLists.checkIfDue() }
        return Result.success()
    }
}

object WorkScheduler {
    private const val PERMISSION_WORK = "shield-permissions"
    private const val SCHEDULE_WORK = "shield-schedule"
    private const val SUMMARY_WORK = "shield-summary"
    private const val UPDATE_WORK = "shield-update-check"
    private const val INSTALL_WORK = "shield-update-install"
    private const val LISTS_WORK = "shield-shared-lists"

    /** Installs an already downloaded update a minute after ShieldHero left the screen. */
    fun installUpdateSoon(context: Context) {
        WorkManager.getInstance(context).enqueueUniqueWork(
            INSTALL_WORK, ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<UpdateCheckWorker>()
                .setInputData(androidx.work.workDataOf(UpdateCheckWorker.KEY_INSTALL_ONLY to true))
                .setInitialDelay(1, TimeUnit.MINUTES)
                .build(),
        )
    }

    fun ensureScheduled(context: Context) {
        val wm = WorkManager.getInstance(context)
        wm.enqueueUniquePeriodicWork(
            PERMISSION_WORK, ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<PermissionCheckWorker>(15, TimeUnit.MINUTES).build(),
        )
        wm.enqueueUniquePeriodicWork(
            SCHEDULE_WORK, ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<ScheduleWorker>(15, TimeUnit.MINUTES).build(),
        )
        wm.enqueueUniquePeriodicWork(
            UPDATE_WORK, ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<UpdateCheckWorker>(6, TimeUnit.HOURS)
                .setConstraints(androidx.work.Constraints.Builder().setRequiredNetworkType(androidx.work.NetworkType.CONNECTED).build())
                .setInitialDelay(10, TimeUnit.MINUTES)
                .build(),
        )
        wm.enqueueUniquePeriodicWork(
            LISTS_WORK, ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<SharedListsWorker>(30, TimeUnit.MINUTES)
                .setConstraints(androidx.work.Constraints.Builder().setRequiredNetworkType(androidx.work.NetworkType.CONNECTED).build())
                .build(),
        )
        val now = LocalDateTime.now()
        var next = now.withHour(21).withMinute(0).withSecond(0)
        if (!next.isAfter(now)) next = next.plusDays(1)
        wm.enqueueUniquePeriodicWork(
            SUMMARY_WORK, ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<DailySummaryWorker>(1, TimeUnit.DAYS)
                .setInitialDelay(Duration.between(now, next).toMinutes(), TimeUnit.MINUTES)
                .build(),
        )
    }
}
