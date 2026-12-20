package com.shieldhero.app.services

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.shieldhero.app.R
import com.shieldhero.app.container
import java.util.concurrent.Executors

/**
 * Watches the permissions protection depends on. If one is off, it posts a high-priority,
 * non-dismissable alert whose tap opens the exact Settings screen to turn it back on.
 *
 * Checks run every 15 minutes (WorkManager), at boot, whenever ShieldHero comes to the
 * foreground, and immediately when the accessibility service or VPN is switched off.
 *
 * Counted as "needed": required items, any item that was granted before (so turning it off
 * is caught), the DNS filter while it is enabled, and Xiaomi Autostart when it is known off.
 */
object PermissionWatchdog {
    const val NOTIFICATION_ID = 1006
    private const val PREFS = "permission_watchdog"
    private const val KEY_SEEN = "granted_once"
    private val executor = Executors.newSingleThreadExecutor()

    fun missing(context: Context): List<SetupItem> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val seen = prefs.getStringSet(KEY_SEEN, emptySet()).orEmpty()
        val items = Permissions.applicableItems()
        val granted = items.filter { runCatching { Permissions.isGranted(context, it) }.getOrDefault(true) }.toSet()
        val nowSeen = seen + granted.map { it.name }
        if (nowSeen != seen) prefs.edit().putStringSet(KEY_SEEN, nowSeen).apply()
        val vpnWanted = context.container.engine.settings()?.vpnEnabled == true
        return items.filter { item ->
            item !in granted && when (item) {
                SetupItem.VPN -> vpnWanted
                SetupItem.AUTOSTART -> XiaomiAutostart.state(context) == XiaomiAutostart.State.DENIED || item.name in seen
                else -> item.required || item.name in seen
            }
        }
    }

    /** Runs the check off the main thread and updates the alert. */
    fun checkAsync(context: Context, delayMs: Long = 0) {
        val app = context.applicationContext
        val run = Runnable { executor.execute { runCatching { checkNow(app) } } }
        if (delayMs > 0) Handler(Looper.getMainLooper()).postDelayed(run, delayMs) else run.run()
    }

    fun checkNow(context: Context): List<SetupItem> {
        val missing = missing(context)
        if (missing.isEmpty()) NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID) else post(context, missing)
        return missing
    }

    private fun post(context: Context, missing: List<SetupItem>) {
        if (!Notifications.canPost(context)) return // notifications themselves are off: the in-app banner covers it
        val disguise = context.container.engine.settings()?.disguiseNotifications == true
        val first = missing.first()
        val fix = fixIntent(context, first)
        val names = missing.joinToString(", ") { it.title }
        val title = if (disguise) "Action needed" else "ShieldHero protection is off"
        val text = if (disguise) "Tap to fix a setting" else "Turn back on: $names. Tap to fix now."
        val openApp = Notifications.openAppIntent(context, NOTIFICATION_ID + 1)
        val n = NotificationCompat.Builder(context, Notifications.CH_PROTECTION)
            .setSmallIcon(R.drawable.ic_stat_shield)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ERROR)
            .setOngoing(true) // stays until the permission is back
            .setOnlyAlertOnce(false) // re-alerts on every check while something is off
            .setContentIntent(fix ?: openApp)
            .addAction(0, if (disguise) "Fix" else "Fix ${first.title}", fix ?: openApp)
            .addAction(0, "Open ShieldHero", openApp)
            .build()
        try {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, n)
        } catch (_: SecurityException) {
        }
    }

    /** PendingIntent that opens the Settings screen for [item] (runtime permissions go via the app). */
    private fun fixIntent(context: Context, item: SetupItem): PendingIntent? {
        val intent = when (item) {
            SetupItem.NOTIFICATIONS, SetupItem.VPN -> null // need an in-app prompt
            else -> runCatching { Permissions.settingsIntent(context, item) }.getOrNull()
        } ?: return null
        return PendingIntent.getActivity(
            context, NOTIFICATION_ID + 10 + item.ordinal,
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }
}
