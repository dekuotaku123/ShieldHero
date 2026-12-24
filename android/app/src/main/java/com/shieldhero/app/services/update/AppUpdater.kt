package com.shieldhero.app.services.update

import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import com.shieldhero.app.BuildConfig
import com.shieldhero.app.container
import com.shieldhero.app.services.Notifications
import com.shieldhero.app.services.ShieldAccessibilityService
import com.shieldhero.app.services.workers.WorkScheduler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Checks GitHub Releases for a newer ShieldHero, downloads the APK and installs it. This happens in
 * the background ([runInBackground], from UpdateCheckWorker); opening the app never starts an update.
 * [state] only serves "Check for updates" in Settings and a tapped "ready to install" notification.
 * Android itself refuses an update signed with a different key; the APK is
 * also checked here first (same package, newer version, same signing certificate).
 */
object AppUpdater {
    sealed interface State {
        data object Idle : State
        data object Checking : State
        data object UpToDate : State
        data class Available(val update: AvailableUpdate) : State
        data class Downloading(val update: AvailableUpdate, val progress: Float) : State
        data class ReadyToInstall(val update: AvailableUpdate, val apk: File) : State
        data class Failed(val update: AvailableUpdate?, val message: String) : State
    }

    private const val PREFS = "app_updates"
    private const val K_UPDATE = "update"
    private const val K_NOTIFIED_VERSION = "notified_version"
    private const val K_NOTIFIED_AT = "notified_at"
    private const val REMIND_MS = 24 * 3_600_000L
    private const val K_REFUSED_VERSION = "silent_refused_version"
    /** How long install/update screens are let past the Settings tamper guard after tapping Update. */
    private const val INSTALL_GRACE_MS = 3 * 60_000L

    /** The background worker and the Settings screen must not write the same file at once. */
    private val downloadLock = Mutex()

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** The update found by the last check, if it is still newer than this build. */
    fun known(context: Context): AvailableUpdate? =
        prefs(context).getString(K_UPDATE, null)?.let(UpdateLogic::decode)
            ?.takeIf { UpdateLogic.compare(it.version, BuildConfig.VERSION_NAME) > 0 }

    /** Asks GitHub for the newest release. Returns the update, or null if up to date. Throws on network errors. */
    suspend fun check(context: Context): AvailableUpdate? = withContext(Dispatchers.IO) {
        val conn = (URL(UpdateLogic.RELEASES_URL).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 20_000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "ShieldHero-Android/${BuildConfig.VERSION_NAME}")
        }
        try {
            if (conn.responseCode != 200) error("GitHub answered ${conn.responseCode}")
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val update = UpdateLogic.newestUpdate(body, BuildConfig.VERSION_NAME)
            prefs(context).edit().apply {
                if (update != null) putString(K_UPDATE, UpdateLogic.encode(update)) else remove(K_UPDATE)
            }.apply()
            update
        } finally {
            conn.disconnect()
        }
    }

    /** "Check for updates" in Settings: updates [state] so the pop-up and the Settings row can react. */
    suspend fun checkForUi(context: Context) {
        val s = _state.value
        if (s is State.Downloading || s is State.Checking) return
        _state.value = State.Checking
        _state.value = try {
            check(context)?.let { State.Available(it) } ?: State.UpToDate
        } catch (e: Exception) {
            State.Failed(known(context), "Could not reach GitHub. Check your connection and try again.")
        }
    }

    fun dismiss() {
        if (_state.value !is State.Downloading) _state.value = State.Idle
    }

    // ---- Background updates -----------------------------------------------------------------------

    /**
     * The whole update without the app being opened: check, download, verify, install. Where Android
     * insists on a confirmation (before Android 12, or if it refused a silent install), the update is
     * downloaded and one notification asks for the tap. Throws on network errors.
     * With [installOnly] nothing is fetched: an update already downloaded is installed.
     */
    suspend fun runInBackground(context: Context, installOnly: Boolean) {
        val update = (if (installOnly) known(context) else check(context)) ?: return
        if (installOnly && !apkFile(context, update.version).exists()) return
        val apk = obtain(context, update) {}
        when (nextStep(context, update)) {
            UpdateLogic.Step.WAIT -> Unit // installed once the app is left, see onAppLeft()
            UpdateLogic.Step.ASK -> notifyReady(context, update)
            UpdateLogic.Step.INSTALL -> try {
                withContext(Dispatchers.IO) { installSilently(context, update, apk) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onSilentInstallRefused(context, update.version)
            }
        }
    }

    private fun nextStep(context: Context, update: AvailableUpdate): UpdateLogic.Step = UpdateLogic.nextStep(
        sdk = Build.VERSION.SDK_INT,
        installAllowed = canInstall(context),
        refusedBefore = prefs(context).getString(K_REFUSED_VERSION, null) == update.version,
        appOnScreen = ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED),
    )

    /** ShieldHero left the screen: an update that waited for that can be installed now. */
    fun onAppLeft(context: Context) {
        val update = known(context) ?: return
        if (apkFile(context, update.version).exists() && nextStep(context, update) != UpdateLogic.Step.ASK) {
            WorkScheduler.installUpdateSoon(context)
        }
    }

    /** Android 12+: an app may update itself without a confirmation. The result goes to [UpdateInstallReceiver]. */
    @RequiresApi(31)
    private fun installSilently(context: Context, update: AvailableUpdate, apk: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(apk.length())
            setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        try {
            installer.openSession(id).use { session ->
                session.openWrite("base.apk", 0, apk.length()).use { out ->
                    apk.inputStream().use { it.copyTo(out) }
                    session.fsync(out)
                }
                val result = Intent(context, UpdateInstallReceiver::class.java)
                    .putExtra(UpdateInstallReceiver.EXTRA_VERSION, update.version)
                // Mutable: Android adds the result to it. The intent is explicit, so only our receiver gets it.
                val pending = PendingIntent.getBroadcast(
                    context, id, result, PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
                session.commit(pending.intentSender)
            }
        } catch (e: Exception) {
            runCatching { installer.abandonSession(id) }
            throw e
        }
    }

    /** Android wants a confirmation or refused: not tried again for this version, a notification asks instead. */
    suspend fun onSilentInstallRefused(context: Context, version: String) {
        prefs(context).edit().putString(K_REFUSED_VERSION, version).apply()
        known(context)?.takeIf { it.version == version }?.let { notifyReady(context, it) }
    }

    /** At most one notification a day until the update is installed. Tapping it opens Android's own install confirmation. */
    private suspend fun notifyReady(context: Context, update: AvailableUpdate) {
        val p = prefs(context)
        val now = System.currentTimeMillis()
        val recent = p.getString(K_NOTIFIED_VERSION, null) == update.version && now - p.getLong(K_NOTIFIED_AT, 0L) in 0 until REMIND_MS
        if (!Notifications.canPost(context) || recent) return
        p.edit().putString(K_NOTIFIED_VERSION, update.version).putLong(K_NOTIFIED_AT, now).apply()
        Notifications.post(
            context, Notifications.ID_UPDATE, Notifications.CH_UPDATES,
            "ShieldHero ${update.version} is ready", "Already downloaded. Tap to install.",
            context.container.settings.current().disguiseNotifications,
            Notifications.installUpdateIntent(context),
        )
    }

    /** The "ready" notification was tapped: straight to Android's installer, or to what is still missing. */
    suspend fun openReady(context: Context) {
        val update = known(context) ?: return
        if (_state.value is State.Downloading) return
        val apk = apkFile(context, update.version)
        val ok = withContext(Dispatchers.IO) { apk.exists() && verify(context, apk) == null }
        if (!ok) { _state.value = State.Available(update); return }
        _state.value = State.ReadyToInstall(update, apk)
        if (canInstall(context)) runCatching { install(context, apk) }
    }

    /** The new version is running (MY_PACKAGE_REPLACED): clear up what the update left behind. */
    fun onAppUpdated(context: Context) {
        NotificationManagerCompat.from(context).cancel(Notifications.ID_UPDATE)
        if (known(context) == null) File(context.cacheDir, "updates").deleteRecursively()
    }

    private fun apkFile(context: Context, version: String): File =
        File(File(context.cacheDir, "updates").apply { mkdirs() }, "ShieldHero-$version.apk")

    /** Downloads the APK (with progress), verifies it and moves to [State.ReadyToInstall]. */
    suspend fun download(context: Context, update: AvailableUpdate) {
        if (_state.value is State.Downloading) return
        _state.value = State.Downloading(update, 0f)
        _state.value = try {
            State.ReadyToInstall(update, obtain(context, update) { _state.value = State.Downloading(update, it) })
        } catch (e: Exception) {
            State.Failed(update, e.message?.takeIf { it.isNotBlank() } ?: "The download failed. Try again.")
        }
    }

    /** The verified APK of [update]: the one already downloaded, or a fresh download. */
    private suspend fun obtain(context: Context, update: AvailableUpdate, onProgress: (Float) -> Unit): File = downloadLock.withLock {
        withContext(Dispatchers.IO) {
            val ready = apkFile(context, update.version)
            if (ready.exists() && verify(context, ready) == null) return@withContext ready
            val file = fetch(context, update, onProgress)
            verify(context, file)?.let { problem -> file.delete(); error(problem) }
            file
        }
    }

    private fun fetch(context: Context, update: AvailableUpdate, onProgress: (Float) -> Unit): File {
        val target = apkFile(context, update.version)
        val tmp = File(target.path + ".part")
        // Old downloads of other versions are not needed any more.
        target.parentFile?.listFiles()?.filter { it.name != target.name }?.forEach { it.delete() }
        var url = URL(update.apkUrl)
        var conn: HttpURLConnection
        var hops = 0
        while (true) {
            if (url.protocol != "https" || !UpdateLogic.isTrustedDownloadHost(url.host)) error("Unexpected download address")
            conn = (url.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 15_000
                readTimeout = 30_000
                setRequestProperty("User-Agent", "ShieldHero-Android/${BuildConfig.VERSION_NAME}")
                setRequestProperty("Accept", "application/octet-stream")
            }
            val code = conn.responseCode
            if (code in 300..399 && hops++ < 5) {
                val next = conn.getHeaderField("Location") ?: error("Bad redirect")
                conn.disconnect()
                url = URL(url, next)
                continue
            }
            if (code != 200) { conn.disconnect(); error("Download failed (HTTP $code)") }
            break
        }
        try {
            val total = conn.contentLengthLong.takeIf { it > 0 } ?: update.apkSize
            if (total > 200L * 1024 * 1024) error("The update file is unexpectedly large")
            conn.inputStream.use { input ->
                tmp.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    var lastShown = 0f
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        if (done > 200L * 1024 * 1024) error("The update file is unexpectedly large")
                        if (total > 0) {
                            val p = (done.toFloat() / total).coerceIn(0f, 1f)
                            if (p - lastShown >= 0.01f) { lastShown = p; onProgress(p) }
                        }
                    }
                }
            }
        } finally {
            conn.disconnect()
        }
        if (!tmp.renameTo(target)) error("Could not save the update")
        return target
    }

    /** Returns a problem description, or null if the APK is a newer ShieldHero signed with our key. */
    private fun verify(context: Context, apk: File): String? {
        val pm = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else @Suppress("DEPRECATION") PackageManager.GET_SIGNATURES
        val archive = pm.getPackageArchiveInfo(apk.path, flags) ?: return "The downloaded file is not a valid app"
        if (archive.packageName != context.packageName) return "The downloaded app is not ShieldHero"
        val installed = pm.getPackageInfo(context.packageName, flags)
        if (versionCode(archive) <= versionCode(installed)) return "The downloaded version is not newer than this one"
        val a = certDigests(archive)
        if (a.isEmpty() || a != certDigests(installed)) return "The update is not signed by the ShieldHero developer"
        return null
    }

    private fun versionCode(p: PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= 28) p.longVersionCode else @Suppress("DEPRECATION") p.versionCode.toLong()

    private fun certDigests(p: PackageInfo): Set<String> {
        val sigs = if (Build.VERSION.SDK_INT >= 28) {
            val si = p.signingInfo ?: return emptySet()
            if (si.hasMultipleSigners()) si.apkContentsSigners else si.signingCertificateHistory
        } else {
            @Suppress("DEPRECATION") p.signatures
        } ?: return emptySet()
        // With key rotation the history holds old and new certificates; the newest one must match.
        val list = sigs.toList()
        val relevant = if (Build.VERSION.SDK_INT >= 28 && p.signingInfo?.hasMultipleSigners() == false) listOfNotNull(list.lastOrNull()) else list
        return relevant.map { s ->
            MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
        }.toSet()
    }

    /** Android 8+ asks once whether ShieldHero may install apps. */
    fun canInstall(context: Context): Boolean =
        Build.VERSION.SDK_INT < 26 || context.packageManager.canRequestPackageInstalls()

    /** Opens the "Install unknown apps" switch for ShieldHero. */
    fun openInstallPermission(context: Context) {
        allowInstallScreens()
        val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            context.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    /** Hands the verified APK to Android's package installer. */
    fun install(context: Context, apk: File) {
        allowInstallScreens()
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", apk)
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    /**
     * Lets the installer and "install unknown apps" screens past the Settings tamper guard for a few
     * minutes. Uninstall, force-stop and clear-data screens stay blocked (see ShieldAccessibilityService).
     */
    private fun allowInstallScreens() {
        ShieldAccessibilityService.installGraceUntil = System.currentTimeMillis() + INSTALL_GRACE_MS
    }
}
