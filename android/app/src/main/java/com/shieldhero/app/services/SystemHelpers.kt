package com.shieldhero.app.services

import android.app.AppOpsManager
import android.app.admin.DevicePolicyManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import com.shieldhero.app.domain.ForegroundTime
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.ConcurrentHashMap

private const val KEY_DAY = "day"

/** The permissions / special accesses the onboarding wizard walks through. */
enum class SetupItem(val title: String, val description: String, val required: Boolean) {
    ACCESSIBILITY("Accessibility service", "Reads browser URL bars, detects blocked apps and short-video feeds, and guards Settings against bypasses.", true),
    OVERLAY("Draw over other apps", "Shows the block screen on top of blocked apps and sites.", true),
    NOTIFICATIONS("Notifications", "Live focus timer, schedule alerts and streak milestones.", true),
    USAGE("Usage access", "Needed for per-app daily time limits and screen-time insights.", false),
    DEVICE_ADMIN("Uninstall protection", "Device administrator: ShieldHero can't be uninstalled until this is turned off.", false),
    BATTERY("Ignore battery optimisation", "Keeps protection alive in the background on aggressive phones and tablets.", false),
    VPN("DNS filter (local VPN)", "Optional on-device DNS filter that blocks domains in every app. No traffic leaves your device through us.", false),
    AUTOSTART(
        "Autostart (Xiaomi)",
        "MIUI / HyperOS won't restart ShieldHero after a reboot or when it is cleared from memory unless Autostart is on. " +
            "Turn it on for ShieldHero. Tip: also lock ShieldHero in Recents (long-press its card → lock).",
        false,
    ),
}

/**
 * Xiaomi (MIUI / HyperOS, incl. Redmi and POCO) has its own "Autostart" switch outside Android's
 * permission model. Its state is a hidden app-op (10008); where reading it is blocked we fall
 * back to the user confirming they switched it on.
 */
object XiaomiAutostart {
    enum class State { ALLOWED, DENIED, UNKNOWN }

    private const val OP_AUTO_START = 10008
    private const val PREFS = "xiaomi_autostart"
    private const val KEY_CONFIRMED = "confirmed"

    fun isXiaomi(): Boolean =
        (Build.MANUFACTURER ?: "").equals("Xiaomi", true) || (Build.BRAND ?: "").lowercase() in setOf("xiaomi", "redmi", "poco")

    fun state(context: Context): State {
        if (!isXiaomi()) return State.ALLOWED
        return try {
            val ops = context.getSystemService(AppOpsManager::class.java)
            val m = AppOpsManager::class.java.getMethod(
                "checkOpNoThrow", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, String::class.java,
            )
            when (m.invoke(ops, OP_AUTO_START, Process.myUid(), context.packageName) as Int) {
                AppOpsManager.MODE_ALLOWED -> State.ALLOWED
                AppOpsManager.MODE_IGNORED, AppOpsManager.MODE_ERRORED -> State.DENIED
                else -> State.UNKNOWN
            }
        } catch (_: Throwable) {
            State.UNKNOWN
        }
    }

    fun isConfirmed(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_CONFIRMED, false)

    fun setConfirmed(context: Context, v: Boolean) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_CONFIRMED, v).apply()

    fun isEnabled(context: Context): Boolean = when (state(context)) {
        State.ALLOWED -> true
        State.DENIED -> false
        State.UNKNOWN -> isConfirmed(context)
    }

    /** Autostart manager screen; falls back across MIUI versions, then to App info. */
    fun intents(context: Context): List<Intent> = listOf(
        Intent().setComponent(ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")),
        Intent("miui.intent.action.OP_AUTO_START").addCategory(Intent.CATEGORY_DEFAULT),
        Intent().setComponent(ComponentName("com.miui.securitycenter", "com.miui.permcenter.permissions.PermissionsEditorActivity"))
            .putExtra("extra_pkgname", context.packageName),
        Permissions.appDetailsIntent(context),
    ).map { it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }

    fun bestIntent(context: Context): Intent =
        intents(context).firstOrNull { context.packageManager.resolveActivity(it, 0) != null } ?: Permissions.appDetailsIntent(context)
}

/**
 * Xiaomi's own per-app battery setting (App info → Battery saver: "No restrictions", "Battery saver",
 * "Restrict background activity"). MIUI keeps it apart from Android's battery-optimisation list and
 * often drops apps from that list, so "No restrictions" can be on while Android still reports the app
 * as optimised. No API reads it: the accessibility service notes the choice whenever that page shows.
 */
object MiuiBattery {
    private const val PREFS = "miui_battery"
    private const val KEY_NO_RESTRICTIONS = "no_restrictions"
    private val PAGE = ComponentName("com.miui.powerkeeper", "com.miui.powerkeeper.ui.HiddenAppsConfigActivity")

    fun noRestrictions(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_NO_RESTRICTIONS, false)

    fun record(context: Context, noRestrictions: Boolean) {
        if (noRestrictions == noRestrictions(context)) return
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_NO_RESTRICTIONS, noRestrictions).apply()
    }

    /** ShieldHero's own battery page on MIUI, if this build lets other apps open it. */
    fun pageIntent(context: Context): Intent? {
        val intent = Intent().setComponent(PAGE)
            .putExtra("package_name", context.packageName)
            .putExtra("package_label", context.getString(com.shieldhero.app.R.string.app_name))
        val info = runCatching { context.packageManager.resolveActivity(intent, 0)?.activityInfo }.getOrNull()
        return if (info?.exported == true) intent else null
    }
}

object Permissions {
    fun isGranted(context: Context, item: SetupItem): Boolean = when (item) {
        SetupItem.ACCESSIBILITY -> isAccessibilityEnabled(context)
        SetupItem.OVERLAY -> Settings.canDrawOverlays(context)
        SetupItem.NOTIFICATIONS -> NotificationManagerCompat.from(context).areNotificationsEnabled()
        SetupItem.USAGE -> hasUsageAccess(context)
        SetupItem.DEVICE_ADMIN -> isAdminActive(context)
        SetupItem.BATTERY -> context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName) ||
            (XiaomiAutostart.isXiaomi() && MiuiBattery.noRestrictions(context))
        SetupItem.VPN -> VpnService.prepare(context) == null
        SetupItem.AUTOSTART -> XiaomiAutostart.isEnabled(context)
    }

    /** Setup items that apply to this phone (Autostart only exists on Xiaomi). */
    fun applicableItems(): List<SetupItem> =
        SetupItem.entries.filter { it != SetupItem.AUTOSTART || XiaomiAutostart.isXiaomi() }

    fun isAccessibilityEnabled(context: Context): Boolean {
        val expected = ComponentName(context, ShieldAccessibilityService::class.java)
        val enabled = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        return enabled.split(':').any { ComponentName.unflattenFromString(it) == expected }
    }

    fun hasUsageAccess(context: Context): Boolean {
        val ops = context.getSystemService(AppOpsManager::class.java)
        val mode = if (Build.VERSION.SDK_INT >= 29) {
            ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        } else {
            @Suppress("DEPRECATION")
            ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    fun adminComponent(context: Context) = ComponentName(context, ShieldDeviceAdminReceiver::class.java)

    fun isAdminActive(context: Context): Boolean =
        context.getSystemService(DevicePolicyManager::class.java).isAdminActive(adminComponent(context))

    /** Intent that opens the right Settings screen. VPN and notifications (33+) are handled by the caller. */
    fun settingsIntent(context: Context, item: SetupItem): Intent? {
        val pkgUri = Uri.parse("package:${context.packageName}")
        return when (item) {
            SetupItem.ACCESSIBILITY -> Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            SetupItem.OVERLAY -> Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, pkgUri)
            SetupItem.NOTIFICATIONS -> Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            SetupItem.USAGE -> Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)
            SetupItem.DEVICE_ADMIN -> Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
                .putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, adminComponent(context))
                .putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION, "Prevents ShieldHero from being uninstalled on impulse.")
            @Suppress("BatteryLife")
            // Xiaomi: its own "No restrictions" page; Android's dialog there doesn't stick.
            SetupItem.BATTERY -> (if (XiaomiAutostart.isXiaomi()) MiuiBattery.pageIntent(context) else null)
                ?: Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pkgUri)
            SetupItem.VPN -> VpnService.prepare(context)
            SetupItem.AUTOSTART -> XiaomiAutostart.bestIntent(context)
        }
    }

    fun appDetailsIntent(context: Context) =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))

    /**
     * Android 13+ "Restricted setting": an app installed from a downloaded file can't be given
     * Accessibility until the user allows it in App info → ⋮. True when Android says it is still
     * restricted, false when allowed, null when this Android doesn't say.
     */
    fun restrictedSettingsBlocked(context: Context): Boolean? {
        if (android.os.Build.VERSION.SDK_INT < 33) return false
        return runCatching {
            val ops = context.getSystemService(android.app.AppOpsManager::class.java)
            val mode = ops.unsafeCheckOpNoThrow("android:access_restricted_settings", context.applicationInfo.uid, context.packageName)
            mode == android.app.AppOpsManager.MODE_ERRORED || mode == android.app.AppOpsManager.MODE_IGNORED
        }.getOrNull()
    }
}

data class InstalledApp(
    val packageName: String,
    val label: String,
    val category: AppCategory,
)

enum class AppCategory(val label: String) { ALL("All"), SOCIAL("Social"), VIDEO("Video"), GAMES("Games"), BROWSERS("Browsers"), OTHER("Other") }

class InstalledAppsRepository(private val context: Context) {
    @Volatile private var cache: List<InstalledApp>? = null
    private val labelCache = ConcurrentHashMap<String, String>()

    fun launchableApps(refresh: Boolean = false): List<InstalledApp> {
        if (!refresh) cache?.let { return it }
        val pm = context.packageManager
        val browsers = pm.queryIntentActivities(Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")), PackageManager.MATCH_ALL)
            .map { it.activityInfo.packageName }.toSet()
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(launcher, 0)
            .map { it.activityInfo.applicationInfo }
            .distinctBy { it.packageName }
            .filter { it.packageName != context.packageName }
            .map { info ->
                val label = info.loadLabel(pm).toString()
                labelCache[info.packageName] = label
                InstalledApp(info.packageName, label, categorize(info, browsers))
            }
            .sortedBy { it.label.lowercase() }
        cache = apps
        return apps
    }

    @Volatile private var browserCache: Pair<Long, Set<String>>? = null

    /**
     * Installed apps that open *arbitrary* web links, i.e. real browsers. Cached for a minute
     * so it is cheap to call on every foreground-app change.
     */
    fun browserPackages(now: Long = System.currentTimeMillis()): Set<String> {
        browserCache?.let { (at, set) -> if (now - at < 60_000) return set }
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com/")).addCategory(Intent.CATEGORY_BROWSABLE)
        val set = pm.queryIntentActivities(intent, PackageManager.MATCH_ALL)
            .map { it.activityInfo.packageName }
            .filter { it != context.packageName && it !in com.shieldhero.app.domain.BuiltInLists.browserExemptPackages }
            .toSet()
        browserCache = now to set
        return set
    }

    fun label(packageName: String): String = labelCache.getOrPut(packageName) {
        try {
            val pm = context.packageManager
            pm.getApplicationInfo(packageName, 0).loadLabel(pm).toString()
        } catch (_: PackageManager.NameNotFoundException) {
            packageName
        }
    }

    fun icon(packageName: String) = try {
        context.packageManager.getApplicationIcon(packageName)
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    private fun categorize(info: ApplicationInfo, browsers: Set<String>): AppCategory {
        if (info.packageName in browsers) return AppCategory.BROWSERS
        return when (info.category) {
            ApplicationInfo.CATEGORY_SOCIAL -> AppCategory.SOCIAL
            ApplicationInfo.CATEGORY_VIDEO -> AppCategory.VIDEO
            ApplicationInfo.CATEGORY_GAME -> AppCategory.GAMES
            else -> when {
                info.packageName in KNOWN_SOCIAL -> AppCategory.SOCIAL
                info.packageName in KNOWN_VIDEO -> AppCategory.VIDEO
                else -> AppCategory.OTHER
            }
        }
    }

    private companion object {
        val KNOWN_SOCIAL = setOf(
            "com.instagram.android", "com.facebook.katana", "com.twitter.android", "com.snapchat.android",
            "com.reddit.frontpage", "com.zhiliaoapp.musically", "com.pinterest", "com.instagram.barcelona", "com.facebook.orca",
        )
        val KNOWN_VIDEO = setOf("com.google.android.youtube", "com.netflix.mediaclient", "tv.twitch.android.app", "in.startv.hotstar", "com.amazon.avod.thirdpartyclient")
    }
}

/** Foreground time per app today, computed from usage events (includes the running session). */
class UsageTracker(private val context: Context) {
    private data class Cached(val at: Long, val minutes: Int)
    private val cache = ConcurrentHashMap<String, Cached>()

    /**
     * ShieldHero's own copy of today's usage per app. Android deletes an app's usage history when
     * the app is uninstalled (that is why Digital Wellbeing's timer resets on reinstall); this
     * ledger keeps counting across that. Cleared at local midnight.
     */
    private val ledger by lazy { context.getSharedPreferences("usage_ledger", Context.MODE_PRIVATE) }

    /** Minutes used today, counting usage from before an uninstall / reinstall. Cached for [maxAgeMs]. */
    fun minutesToday(packageName: String, now: Long = System.currentTimeMillis(), maxAgeMs: Long = 30_000): Int {
        cache[packageName]?.let { if (now - it.at < maxAgeMs) return it.minutes }
        val minutes = (recordToday(packageName, foregroundMsToday(now)[packageName] ?: 0L, now) / 60_000).toInt()
        cache[packageName] = Cached(now, minutes)
        return minutes
    }

    private data class CachedMs(val at: Long, val ms: Long)
    private val limitCache = ConcurrentHashMap<String, CachedMs>()

    /**
     * Minutes used today against the scroll limit of [rulePackage]: the system's count for every known
     * version of the app (Instagram + Instagram Lite + ...), plus the time ShieldHero timed itself
     * (the website, unknown clients). With [messagesFree], time seen in the chats is taken off the
     * system's count (see [feedMs]).
     * The system part is cached for [maxAgeMs]; the self-timed part is always current.
     */
    fun limitMinutesToday(rulePackage: String, messagesFree: Boolean, now: Long = System.currentTimeMillis(), maxAgeMs: Long = 30_000): Int {
        val system = limitCache[rulePackage]?.takeIf { now - it.at < maxAgeMs }?.ms ?: run {
            val pkgs = com.shieldhero.app.domain.AppFamilies.forPackage(rulePackage)?.packages ?: setOf(rulePackage)
            val fg = foregroundMsToday(now)
            pkgs.sumOf { p -> recordToday(p, fg[p] ?: 0L, now) }.also { limitCache[rulePackage] = CachedMs(now, it) }
        }
        val chat = timedMsToday(Timed.CHAT, rulePackage, now)
        val other = timedMsToday(Timed.FEED, rulePackage, now) + timedMsToday(Timed.APP, rulePackage, now)
        val app = if (messagesFree) feedMs(system, chat, other) else appMs(system, chat + other)
        return ((app + timedMsToday(Timed.EXTRA, rulePackage, now)) / 60_000).toInt()
    }

    /** Time ShieldHero measures itself. (The key "x_" was used up to 1.5.7, for extra and feed time mixed.) */
    enum class Timed(internal val prefix: String) {
        /** The website and unknown clients, which the system's count for the app doesn't include. */
        EXTRA("e_"),
        /** Chats and feed in the app itself, for limits where messages don't count. */
        CHAT("c_"),
        FEED("f_"),
        /** The app itself, for ordinary limits: the backup for when the system's count is missing. */
        APP("a_"),
    }

    /** Adds time ShieldHero measured itself to [rulePackage]'s count today. */
    @Synchronized
    fun addTimedMs(kind: Timed, rulePackage: String, ms: Long, now: Long = System.currentTimeMillis()) {
        if (ms <= 0) return
        ensureToday(now)
        val key = kind.prefix + rulePackage
        ledger.edit().putLong(key, ledger.getLong(key, 0L) + ms).apply()
    }

    @Synchronized
    private fun timedMsToday(kind: Timed, rulePackage: String, now: Long): Long {
        ensureToday(now)
        return ledger.getLong(kind.prefix + rulePackage, 0L)
    }

    private fun ensureToday(now: Long) {
        val day = java.time.Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).toLocalDate().toString()
        if (ledger.getString(KEY_DAY, null) != day) {
            ledger.edit().clear().putString(KEY_DAY, day).commit()
            limitCache.clear()
        }
    }

    /** Adds what the system counted since the last reading to the ledger and returns the ledger's total. */
    @Synchronized
    internal fun recordToday(packageName: String, systemMs: Long, now: Long): Long {
        ensureToday(now)
        val total = ledger.getLong("t_$packageName", -1L)
        val last = ledger.getLong("s_$packageName", 0L)
        val newTotal = nextTotal(total, last, systemMs)
        ledger.edit().putLong("t_$packageName", newTotal).putLong("s_$packageName", systemMs).apply()
        return newTotal
    }

    companion object {
        /**
         * App time that uses up an ordinary limit. Without usage access the system reports nothing, and
         * the limit would never run out: ShieldHero's own timer then decides.
         */
        fun appMs(systemMs: Long, timedMs: Long): Long = maxOf(systemMs, timedMs)

        /**
         * App time that uses up a "messages don't count" limit: everything the system counted except
         * the time seen in chats. So time ShieldHero couldn't watch (service stopped, limit set later
         * in the day) counts as feed. Without usage access, its own feed timer is all there is.
         */
        fun feedMs(systemMs: Long, chatMs: Long, timedFeedMs: Long): Long = maxOf(systemMs - chatMs, timedFeedMs)

        /**
         * New ledger total from the previous total (-1 = no reading yet today), the previous system
         * reading and the current system reading.
         */
        fun nextTotal(total: Long, lastSystemMs: Long, systemMs: Long): Long = when {
            total < 0 -> systemMs // first reading today
            // The system's count went down: its history was wiped (uninstall/reinstall). All of it is new usage.
            systemMs < lastSystemMs -> total + systemMs
            else -> total + (systemMs - lastSystemMs)
        }
    }

    /** Map of package -> foreground milliseconds since local midnight. Empty without usage access. */
    fun foregroundMsToday(now: Long = System.currentTimeMillis()): Map<String, Long> {
        if (!Permissions.hasUsageAccess(context)) return emptyMap()
        val usm = context.getSystemService(UsageStatsManager::class.java)
        val start = LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val events = usm.queryEvents(start, now) ?: return emptyMap()
        val e = UsageEvents.Event()
        val seq = sequence {
            while (events.hasNextEvent()) {
                events.getNextEvent(e)
                val type = when (e.eventType) {
                    UsageEvents.Event.ACTIVITY_RESUMED -> ForegroundTime.Type.RESUMED
                    UsageEvents.Event.ACTIVITY_PAUSED -> ForegroundTime.Type.PAUSED
                    UsageEvents.Event.ACTIVITY_STOPPED -> ForegroundTime.Type.STOPPED
                    UsageEvents.Event.DEVICE_SHUTDOWN, UsageEvents.Event.DEVICE_STARTUP -> ForegroundTime.Type.DEVICE_OFF
                    else -> null
                } ?: continue
                yield(ForegroundTime.Event(type, e.packageName.orEmpty(), e.className.orEmpty(), e.timeStamp))
            }
        }
        return ForegroundTime.totals(seq, start, now)
    }
}
