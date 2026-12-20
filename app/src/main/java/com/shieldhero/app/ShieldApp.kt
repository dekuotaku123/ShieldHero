package com.shieldhero.app

import android.app.Application
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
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
        WorkScheduler.ensureScheduled(this)
        // Re-lock the app whenever it leaves the foreground.
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStop(owner: LifecycleOwner) {
                container.appLocked.value = true
            }
        })
    }
}

val android.content.Context.container: AppContainer
    get() = (applicationContext as ShieldApp).container
