package com.shieldhero.app.services

import android.app.admin.DeviceAdminReceiver
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.shieldhero.app.container
import com.shieldhero.app.services.update.AppUpdater
import com.shieldhero.app.services.workers.WorkScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Device administrator: while active, Android refuses to uninstall the app. */
class ShieldDeviceAdminReceiver : DeviceAdminReceiver() {
    override fun onDisableRequested(context: Context, intent: Intent): CharSequence =
        "Turning this off removes ShieldHero's uninstall protection. Are you sure this is what you want right now?"
}

/** Restores schedules, a running focus session and the DNS filter after reboot / app update. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED &&
            action != "android.intent.action.QUICKBOOT_POWERON"
        ) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                if (action == Intent.ACTION_MY_PACKAGE_REPLACED) {
                    PermissionWatchdog.onAppUpdated(context.applicationContext)
                    runCatching { AppUpdater.onAppUpdated(context.applicationContext) }
                }
                restore(context.applicationContext)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        suspend fun restore(context: Context) {
            WorkScheduler.ensureScheduled(context)
            val s = context.container.settings.current()
            val now = System.currentTimeMillis()
            if (s.hasFocusSession(now) || s.focusEndsAt in 1..now) {
                FocusSessionService.command(context, FocusSessionService.ACTION_RESTORE)
            }
            if (s.vpnEnabled) DnsVpnService.start(context)
            PermissionWatchdog.checkAsync(context, delayMs = 10_000)
        }
    }
}
