package com.shieldhero.app.services

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.shieldhero.app.R
import com.shieldhero.app.ui.MainActivity

object Notifications {
    const val CH_FOCUS = "focus"
    const val CH_ALERTS = "alerts"
    const val CH_SUMMARY = "summary"
    const val CH_PROTECTION = "protection_off"
    const val CH_UPDATES = "app_updates"

    const val ID_FOCUS = 1001
    const val ID_FOCUS_DONE = 1002
    const val ID_SCHEDULE = 1003
    const val ID_SUMMARY = 1004
    const val ID_MILESTONE = 1005
    const val ID_PAYMENT = 1102
    const val ID_UPDATE = 1101 // 1006 and up belong to PermissionWatchdog

    fun createChannels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannels(
            listOf(
                NotificationChannel(CH_FOCUS, "Focus sessions", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Live timer while a focus session runs"
                    setShowBadge(false)
                },
                NotificationChannel(CH_ALERTS, "Protection alerts", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = "Schedules starting, sessions finishing and streak milestones"
                },
                NotificationChannel(CH_SUMMARY, "Daily summary", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "A short daily recap"
                },
                NotificationChannel(CH_PROTECTION, "Protection turned off", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "Urgent alert when a permission ShieldHero needs has been switched off"
                },
                NotificationChannel(CH_UPDATES, "App updates", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = "A new version of ShieldHero needs a tap to install"
                },
            ),
        )
    }

    fun openAppIntent(context: Context, requestCode: Int = 0): PendingIntent = PendingIntent.getActivity(
        context, requestCode,
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** Opens ShieldHero and goes straight on to installing the downloaded update. */
    fun installUpdateIntent(context: Context): PendingIntent = PendingIntent.getActivity(
        context, ID_UPDATE,
        Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_INSTALL_UPDATE, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun canPost(context: Context): Boolean =
        (Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) &&
            NotificationManagerCompat.from(context).areNotificationsEnabled()

    /** Posts a simple notification; with [disguise] the text is replaced by a neutral message. */
    fun post(
        context: Context, id: Int, channel: String, title: String, text: String, disguise: Boolean,
        onTap: PendingIntent = openAppIntent(context, id),
    ) {
        if (!canPost(context)) return
        val n = NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_stat_shield)
            .setContentTitle(if (disguise) "Reminder" else title)
            .setContentText(if (disguise) "Tap to open" else text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(if (disguise) "Tap to open" else text))
            .setContentIntent(onTap)
            .setAutoCancel(true)
            .build()
        try {
            NotificationManagerCompat.from(context).notify(id, n)
        } catch (_: SecurityException) {
        }
    }
}
