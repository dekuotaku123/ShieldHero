package com.shieldhero.app.services

import android.Manifest
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.shieldhero.app.R
import com.shieldhero.app.container
import com.shieldhero.app.domain.BuiltInLists
import com.shieldhero.app.domain.PaymentApps
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Switches ShieldHero's accessibility service off while a payment app is on screen, and back on after.
 * Android only lets an app switch its service back on with WRITE_SECURE_SETTINGS, granted once from a
 * computer. Without it (or usage access, which shows when the payment app is left) nothing is ever
 * paused, so protection can't get stuck off.
 */
object PaymentPause {
    private const val PREFS = "payment_pause"
    private const val KEY_PAUSED = "paused"

    fun canPause(context: Context): Boolean = hasGrant(context) && Permissions.hasUsageAccess(context)

    fun hasGrant(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    fun grantCommand(context: Context) = "adb shell pm grant ${context.packageName} android.permission.WRITE_SECURE_SETTINGS"

    fun isPaused(context: Context): Boolean = prefs(context).getBoolean(KEY_PAUSED, false)

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    @Volatile private var cache: Pair<Long, Set<String>>? = null

    /** Installed payment apps. Cached for a minute: this is asked on every app switch. */
    fun packages(context: Context): Set<String> {
        val now = SystemClock.elapsedRealtime()
        cache?.let { (at, set) -> if (now - at < 60_000) return set }
        val pm = context.packageManager
        val upi = pm.queryIntentActivities(Intent(Intent.ACTION_VIEW, Uri.parse("upi://pay")), PackageManager.MATCH_ALL)
            .map { it.activityInfo.packageName }.toSet()
        val browsers = context.container.installedApps.browserPackages()
        val installed = PaymentApps.known.filter { pm.getLaunchIntentForPackage(it) != null }
        val set = (upi + installed).filter { it != context.packageName && PaymentApps.isPayment(it, it in upi, it in browsers) }.toSet()
        cache = now to set
        return set
    }

    /** Pauses for the payment app [pkg]; with [open], also opens it once the service is off. */
    fun begin(context: Context, pkg: String, open: Boolean = false): Boolean {
        if (!canPause(context) || !Permissions.isAccessibilityEnabled(context)) return false
        val intent = Intent(context, PaymentPauseService::class.java)
        if (open) intent.putExtra(PaymentPauseService.EXTRA_OPEN, pkg)
        return runCatching { ContextCompat.startForegroundService(context, intent) }.isSuccess
    }

    /** From ShieldHero's own screen: the service is off before the payment app starts, so it never sees it. */
    fun open(context: Context, pkg: String) {
        if (!begin(context, pkg, open = true)) launchApp(context, pkg)
    }

    internal fun launchApp(context: Context, pkg: String) {
        val intent = context.packageManager.getLaunchIntentForPackage(pkg) ?: return
        runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    @Synchronized
    internal fun switchOff(context: Context): Boolean {
        prefs(context).edit().putBoolean(KEY_PAUSED, true).commit() // first, so a crash in between is recovered from
        val ok = write(context, on = false)
        if (!ok) prefs(context).edit().putBoolean(KEY_PAUSED, false).commit()
        return ok
    }

    /** Ends a pause, if there is one. Also run at every process start, in case the pause was cut short. */
    @Synchronized
    fun switchOn(context: Context) {
        if (!isPaused(context)) return
        write(context, on = true)
        prefs(context).edit().putBoolean(KEY_PAUSED, false).commit()
        PermissionWatchdog.checkAsync(context, delayMs = 1_500) // alerts if it didn't come back on
    }

    private fun write(context: Context, on: Boolean): Boolean = runCatching {
        val cr = context.contentResolver
        val name = ComponentName(context, ShieldAccessibilityService::class.java)
        val names = linkedSetOf(name.flattenToString(), name.flattenToShortString())
        val raw = Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        val next = if (on) PaymentApps.withService(raw, names) else PaymentApps.withoutService(raw, names)
        val ok = Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, next)
        if (on || next.isEmpty()) Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, if (on) 1 else 0)
        ok
    }.getOrDefault(false)
}

/** Runs during a payment pause: watches which app is on screen and switches the service back on. */
class PaymentPauseService : LifecycleService() {
    private var watch: Job? = null
    @Volatile private var lastPaymentAt = 0L

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        val foreground = runCatching { ServiceCompat.startForeground(this, Notifications.ID_PAYMENT, notification(), type) }.isSuccess
        // A null intent is a restart after the process was killed: ShieldApp has already ended the pause.
        if (intent == null || !foreground) { finish(); return START_NOT_STICKY }
        lastPaymentAt = SystemClock.elapsedRealtime()
        val open = intent.getStringExtra(EXTRA_OPEN)
        val running = watch?.isActive == true
        if (!running) {
            if (!PaymentPause.switchOff(this)) {
                open?.let { PaymentPause.launchApp(this, it) }
                finish()
                return START_NOT_STICKY
            }
            watch = lifecycleScope.launch { watchFront() }
        }
        if (open != null) lifecycleScope.launch {
            delay(OPEN_DELAY_MS) // the system needs a moment to unbind the service
            PaymentPause.launchApp(this@PaymentPauseService, open)
        }
        return START_STICKY
    }

    private suspend fun watchFront() {
        val startedAt = System.currentTimeMillis()
        val startedEl = SystemClock.elapsedRealtime()
        val payment = PaymentPause.packages(this)
        val home = packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_ALL)
            .map { it.activityInfo.packageName }.toSet() - BuiltInLists.settingsPackages + packageName
        val power = getSystemService(PowerManager::class.java)
        while (true) {
            delay(TICK_MS)
            val kinds = withContext(Dispatchers.IO) { runCatching { resumedActivities(startedAt - LOOK_BACK_MS) }.getOrNull() }
                ?.map { PaymentApps.kindOf(it, payment, home) } ?: break // can't watch: don't stay paused
            val now = SystemClock.elapsedRealtime()
            if (PaymentApps.Front.PAYMENT in kinds) lastPaymentAt = now
            // The app that was open before may still be closing right after the start.
            if (now - startedEl < SETTLE_MS && power.isInteractive) continue
            if (PaymentApps.mustResume(kinds, now - lastPaymentAt, power.isInteractive)) break
        }
        finish()
    }

    /** "package/class" of every activity on screen, replayed from the usage events since [from]. */
    private fun resumedActivities(from: Long): Set<String> {
        check(Permissions.hasUsageAccess(this))
        val events = checkNotNull(getSystemService(UsageStatsManager::class.java).queryEvents(from, System.currentTimeMillis() + 1_000))
        val e = UsageEvents.Event()
        val resumed = LinkedHashSet<String>()
        while (events.hasNextEvent()) {
            events.getNextEvent(e)
            val key = "${e.packageName}/${e.className}"
            when (e.eventType) {
                UsageEvents.Event.ACTIVITY_RESUMED -> resumed.add(key)
                UsageEvents.Event.ACTIVITY_PAUSED -> resumed.remove(key)
                UsageEvents.Event.DEVICE_SHUTDOWN, UsageEvents.Event.DEVICE_STARTUP -> resumed.clear()
            }
        }
        return resumed
    }

    private fun finish() {
        PaymentPause.switchOn(this)
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        PaymentPause.switchOn(this) // never leave protection off, however the service ends
        super.onDestroy()
    }

    private fun notification() = NotificationCompat.Builder(this, Notifications.CH_FOCUS)
        .setSmallIcon(R.drawable.ic_stat_shield)
        .setContentTitle(if (container.engine.settings()?.disguiseNotifications != false) "Paused" else "Paused for your payment app")
        .setContentText("Turns back on when you leave it")
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setContentIntent(Notifications.openAppIntent(this, Notifications.ID_PAYMENT))
        .build()

    companion object {
        const val EXTRA_OPEN = "open"
        private const val TICK_MS = 700L
        private const val SETTLE_MS = 2_500L
        private const val OPEN_DELAY_MS = 500L
        private const val LOOK_BACK_MS = 10 * 60_000L
    }
}
