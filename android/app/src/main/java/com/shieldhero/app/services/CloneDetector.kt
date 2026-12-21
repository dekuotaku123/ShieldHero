package com.shieldhero.app.services

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.LauncherApps
import android.os.Handler
import android.os.Looper
import android.os.Build
import android.os.Process
import android.os.UserHandle
import android.os.UserManager
import com.shieldhero.app.domain.CloneRules
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Finds browsers cloned into other profiles of this phone (see [CloneRules]). Android shows an app the
 * launchable apps of the profiles that belong to its user: Xiaomi Dual apps, work profiles (Island,
 * Shelter, company profiles) and Samsung Secure Folder. Not visible here: Xiaomi's Second space (a separate
 * user) and Android 15's Private Space (hidden from every app except the default launcher).
 *
 * The list is refreshed the moment an app is added, changed or removed in any profile, and when a profile
 * appears or is unlocked ([startWatching]). For a browser coming to the front, [clonedBrowser] asks Android
 * directly whether that one app has a copy in another profile (cheap, no cache), so a clone is blocked as it opens.
 */
class CloneDetector(private val context: Context, private val apps: InstalledAppsRepository) {
    /** What one scan found, also shown in Settings so the check can be verified on a phone. */
    data class Scan(val at: Long, val profiles: Int, val apps: Int, val browsers: List<CloneRules.Clone>)

    @Volatile private var last: Scan? = null
    private val refreshing = AtomicBoolean(false)
    @Volatile private var dirty = false   // something changed while a scan was running: scan again
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "clone-scan").apply { isDaemon = true } }

    /** The latest scan; starts a background refresh when it is older than [maxAgeMs]. Null until the first scan ends. */
    fun current(now: Long = System.currentTimeMillis(), maxAgeMs: Long = 60_000): Scan? {
        val s = last
        if (s == null || now - s.at >= maxAgeMs) refreshAsync()
        return s
    }

    /**
     * The clone entry if [pkg] is a browser with a copy in another profile. For known browsers ([isBrowser]) Android
     * is asked about this one package right now ([hasCopy]); other apps use the cached scan, which still catches
     * browsers that are only installed as a copy.
     */
    fun clonedBrowser(pkg: String, isBrowser: Boolean, now: Long = System.currentTimeMillis()): CloneRules.Clone? {
        val cached = current(now)?.browsers?.firstOrNull { it.packageName == pkg }
        if (!isBrowser) return cached
        return if (hasCopy(pkg)) cached ?: CloneRules.Clone(pkg, pkg) else null
    }

    /** Whether [pkg] has a launchable copy in another profile: one binder call per profile, no labels loaded. */
    fun hasCopy(pkg: String): Boolean {
        val launcher = context.getSystemService(LauncherApps::class.java)
        return otherProfiles().any { profile -> runCatching { launcher.getActivityList(pkg, profile).isNotEmpty() }.getOrDefault(false) }
    }

    private fun otherProfiles(): Set<UserHandle> {
        val profiles = LinkedHashSet<UserHandle>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)
            runCatching { profiles += context.getSystemService(LauncherApps::class.java).profiles }
        runCatching { profiles += context.getSystemService(UserManager::class.java).userProfiles }
        profiles.remove(Process.myUserHandle())
        return profiles
    }

    private var watching = false

    /** Refreshes on every app change in any profile and when profiles are added, removed or unlocked. */
    @Synchronized
    fun startWatching() {
        if (watching) return
        watching = true
        val main = Handler(Looper.getMainLooper())
        runCatching {
            context.getSystemService(LauncherApps::class.java).registerCallback(object : LauncherApps.Callback() {
                override fun onPackageAdded(packageName: String, user: UserHandle) = refreshAsync()
                override fun onPackageRemoved(packageName: String, user: UserHandle) = refreshAsync()
                override fun onPackageChanged(packageName: String, user: UserHandle) = refreshAsync()
                override fun onPackagesAvailable(packageNames: Array<out String>, user: UserHandle, replacing: Boolean) = refreshAsync()
                override fun onPackagesUnavailable(packageNames: Array<out String>, user: UserHandle, replacing: Boolean) = refreshAsync()
            }, main)
        }
        val profileEvents = IntentFilter().apply {
            listOf(
                Intent.ACTION_MANAGED_PROFILE_ADDED, Intent.ACTION_MANAGED_PROFILE_REMOVED, Intent.ACTION_MANAGED_PROFILE_AVAILABLE,
                Intent.ACTION_MANAGED_PROFILE_UNAVAILABLE, Intent.ACTION_MANAGED_PROFILE_UNLOCKED,
                "android.intent.action.PROFILE_ADDED", "android.intent.action.PROFILE_REMOVED",
                "android.intent.action.PROFILE_AVAILABLE", "android.intent.action.PROFILE_UNAVAILABLE",
            ).forEach { addAction(it) }
        }
        // App installs and removals only match a filter that names the "package:" scheme.
        val packageEvents = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED); addAction(Intent.ACTION_PACKAGE_REMOVED); addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        }
        val receiver = object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) = refreshAsync() }
        for (filter in listOf(profileEvents, packageEvents)) runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            else context.registerReceiver(receiver, filter)
        }
        refreshAsync()
    }

    fun refreshAsync() {
        dirty = true
        if (!refreshing.compareAndSet(false, true)) return
        worker.execute {
            try {
                while (dirty) {
                    dirty = false
                    runCatching { publish(scan()) }
                }
            } finally {
                refreshing.set(false)
                if (dirty) refreshAsync()   // a change slipped in after the last scan
            }
        }
    }

    /** Keeps the newest scan: a slower, older scan finishing late must not replace a newer one. */
    @Synchronized
    private fun publish(s: Scan) {
        val cur = last
        if (cur == null || s.at >= cur.at) last = s
    }

    /** Full scan with app names (worker thread only: loading every app's label is slow). */
    fun scan(now: Long = System.currentTimeMillis()): Scan {
        val launcher = context.getSystemService(LauncherApps::class.java)
        val profiles = otherProfiles()
        val found = profiles.flatMap { profile ->
            runCatching { launcher.getActivityList(null, profile) }.getOrDefault(emptyList())
                .map { CloneRules.Clone(it.applicationInfo.packageName, it.label?.toString() ?: it.applicationInfo.packageName) }
        }
        val browsers = CloneRules.browserClones(found, apps.browserPackages(now), context.packageName)
        return Scan(now, profiles.size, found.map { it.packageName }.distinct().size, browsers)
    }
}
