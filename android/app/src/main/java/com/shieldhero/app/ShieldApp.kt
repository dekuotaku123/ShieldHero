package com.shieldhero.app

import android.app.Application
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import kotlinx.coroutines.launch
import com.shieldhero.app.di.AppContainer
import com.shieldhero.app.services.Notifications
import com.shieldhero.app.services.workers.WorkScheduler

class ShieldApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        Notifications.createChannels(this)
        // A payment pause cut short (process killed, reboot): switch the accessibility service back on.
        com.shieldhero.app.services.PaymentPause.switchOn(this)
        WorkScheduler.ensureScheduled(this)
        // Strict Mode locks are capped at 2 days; shorten any longer lock from an older version.
        container.scope.launch {
            container.settings.migrateStrictLock()
            container.settings.capLongLocks()
            container.settings.startLegacyLimitGrace()
            // The one unlock request of older versions becomes an "any one change" request.
            container.settings.migrateUnlockRequests()
        }
        // Shared lists from GitHub: soon after start if the last check is over 3 hours old.
        container.scope.launch {
            kotlinx.coroutines.delay(15_000)
            runCatching { container.sharedLists.checkIfDue() }
        }
        // Re-lock the app whenever it leaves the foreground.
        com.shieldhero.app.services.PermissionWatchdog.checkAsync(this, delayMs = 3_000)
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                // Back from Settings: clear or refresh the alert right away.
                com.shieldhero.app.services.PermissionWatchdog.checkAsync(this@ShieldApp)
            }

            override fun onStop(owner: LifecycleOwner) {
                container.appLocked.value = true
                com.shieldhero.app.services.update.AppUpdater.onAppLeft(this@ShieldApp)
            }
        })
    }
}

val android.content.Context.container: AppContainer
    get() = (applicationContext as ShieldApp).container
