package com.shieldhero.app.services.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Result of a background install. On success Android restarts ShieldHero (see BootReceiver); anything
 * else, including Android asking for a confirmation, falls back to the "ready to install" notification.
 */
class UpdateInstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val version = intent.getStringExtra(EXTRA_VERSION) ?: return
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status == PackageInstaller.STATUS_SUCCESS) return
        val app = context.applicationContext
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            val session = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
            runCatching { app.packageManager.packageInstaller.abandonSession(session) }
        }
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                AppUpdater.onSilentInstallRefused(app, version)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val EXTRA_VERSION = "version"
    }
}
