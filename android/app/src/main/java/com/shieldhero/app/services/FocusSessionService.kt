package com.shieldhero.app.services

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.shieldhero.app.R
import com.shieldhero.app.container
import com.shieldhero.app.data.db.FocusSessionEntity
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Foreground service that runs a focus session. Session state is persisted in DataStore, so the
 * timer (and the focus profile's blocking) survives process death and reboots.
 */
class FocusSessionService : LifecycleService() {
    private var ticker: Job? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        // Must enter the foreground promptly after startForegroundService().
        startInForeground(buildNotification(title = "Focus session", endsAt = 0, paused = false, strict = false))
        val action = intent?.action ?: ACTION_RESTORE
        lifecycleScope.launch { handle(action, intent) }
        return START_STICKY
    }

    private suspend fun handle(action: String, intent: Intent?) {
        val c = applicationContext.container
        val settings = c.settings
        val now = System.currentTimeMillis()
        when (action) {
            ACTION_START -> {
                val minutes = intent?.getIntExtra(EXTRA_MINUTES, 25)?.coerceIn(1, 600) ?: 25
                val profileId = intent?.getLongExtra(EXTRA_PROFILE, -1L) ?: -1L
                settings.startFocus(now, now + minutes * 60_000L, minutes, profileId)
            }
            ACTION_PAUSE -> {
                val s = settings.current()
                if (s.focusRunning(now) && unlocked(KEY_PAUSE, now)) settings.pauseFocus(s.focusEndsAt - now)
            }
            ACTION_RESUME -> {
                val s = settings.current()
                if (s.focusPaused()) settings.resumeFocus(now + s.focusPausedRemainingMs)
            }
            ACTION_STOP -> {
                // The in-app gate must have opened this change's window first (or protection is off).
                if (unlocked(KEY_STOP, now)) {
                    finish(completed = false)
                    return
                }
            }
        }
        val s = settings.current()
        if (!s.hasFocusSession(now)) {
            if (s.focusEndsAt in 1..now) finish(completed = true) else stopNow()
            return
        }
        refreshNotification()
        startTicker()
    }

    /** Allowed only for this change ([KEY_PAUSE] / [KEY_STOP]); a finished request for it is used up. */
    private suspend fun unlocked(key: String, now: Long): Boolean =
        applicationContext.container.guard.useIfAllowed(key, now)

    private fun startTicker() {
        ticker?.cancel()
        ticker = lifecycleScope.launch {
            while (isActive) {
                val s = applicationContext.container.settings.current()
                val now = System.currentTimeMillis()
                if (s.focusEndsAt in 1..now && !s.focusPaused()) {
                    finish(completed = true)
                    break
                }
                if (!s.hasFocusSession(now)) {
                    stopNow()
                    break
                }
                delay(1_000)
            }
        }
    }

    private suspend fun refreshNotification() {
        val c = applicationContext.container
        val s = c.settings.current()
        val profile = s.focusProfileId.takeIf { it > 0 }?.let { c.db.profileDao().getById(it)?.name }
        val title = if (s.disguiseNotifications) "Timer running" else "Focus" + (profile?.let { " · $it" } ?: "")
        val n = buildNotification(title, s.focusEndsAt, s.focusPaused(), c.guard.isStrictActive())
        try {
            NotificationManagerCompat.from(this).notify(Notifications.ID_FOCUS, n)
        } catch (_: SecurityException) {
        }
    }

    private suspend fun finish(completed: Boolean) {
        val c = applicationContext.container
        val s = c.settings.current()
        val now = System.currentTimeMillis()
        if (s.focusStartedAt > 0) {
            val focusedMs = if (completed) s.focusPlannedMinutes * 60_000L else (now - s.focusStartedAt).coerceAtLeast(0)
            c.db.focusDao().insert(
                FocusSessionEntity(
                    startedAt = s.focusStartedAt,
                    endedAt = now,
                    plannedMinutes = s.focusPlannedMinutes,
                    focusedMinutes = (focusedMs / 60_000).toInt().coerceAtMost(s.focusPlannedMinutes),
                    completed = completed,
                    profileId = s.focusProfileId.takeIf { it > 0 },
                ),
            )
        }
        c.settings.clearFocus()
        if (completed) {
            Notifications.post(
                this, Notifications.ID_FOCUS_DONE, Notifications.CH_ALERTS,
                "Focus session complete", "${s.focusPlannedMinutes} minutes of deep work. Nice.", s.disguiseNotifications,
            )
        }
        stopNow()
    }

    private fun stopNow() {
        ticker?.cancel()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun startInForeground(n: Notification) {
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        ServiceCompat.startForeground(this, Notifications.ID_FOCUS, n, type)
    }

    private fun buildNotification(title: String, endsAt: Long, paused: Boolean, strict: Boolean): Notification {
        val b = NotificationCompat.Builder(this, Notifications.CH_FOCUS)
            .setSmallIcon(R.drawable.ic_stat_shield)
            .setContentTitle(title)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setContentIntent(Notifications.openAppIntent(this, 10))
        if (paused) {
            b.setContentText("Paused")
            b.addAction(0, "Resume", action(ACTION_RESUME, 11))
        } else if (endsAt > 0) {
            b.setWhen(endsAt).setShowWhen(true).setUsesChronometer(true).setChronometerCountDown(true)
            b.setContentText(if (strict) "Strict Mode: stopping requires unlocking in the app" else "Stay with it")
            if (!strict) b.addAction(0, "Pause", action(ACTION_PAUSE, 12))
        }
        if (!strict) b.addAction(0, "Stop", action(ACTION_STOP, 13))
        return b.build()
    }

    private fun action(action: String, code: Int): PendingIntent = PendingIntent.getService(
        this, code, Intent(this, FocusSessionService::class.java).setAction(action),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    companion object {
        const val ACTION_START = "focus.START"
        const val ACTION_PAUSE = "focus.PAUSE"
        const val ACTION_RESUME = "focus.RESUME"
        const val ACTION_STOP = "focus.STOP"
        const val ACTION_RESTORE = "focus.RESTORE"
        const val EXTRA_MINUTES = "minutes"
        const val EXTRA_PROFILE = "profile"
        /** Unlock request keys: pausing and stopping a focus session each need their own request. */
        const val KEY_PAUSE = "focus:pause"
        const val KEY_STOP = "focus:stop"

        fun start(context: Context, minutes: Int, profileId: Long?) = send(
            context,
            Intent(context, FocusSessionService::class.java).setAction(ACTION_START)
                .putExtra(EXTRA_MINUTES, minutes).putExtra(EXTRA_PROFILE, profileId ?: -1L),
        )

        fun command(context: Context, action: String) = send(context, Intent(context, FocusSessionService::class.java).setAction(action))

        private fun send(context: Context, intent: Intent) {
            runCatching { ContextCompat.startForegroundService(context, intent) }
        }
    }
}
