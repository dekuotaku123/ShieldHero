package com.shieldhero.app.services.update

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.shieldhero.app.BuildConfig
import com.shieldhero.app.services.ShieldAccessibilityService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Checks GitHub Releases for a newer ShieldHero, downloads the APK and hands it to Android's
 * package installer. Android itself refuses an update signed with a different key; the APK is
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
    private const val K_CHECKED_AT = "checked_at"
    private const val K_SNOOZE_VERSION = "snooze_version"
    private const val K_SNOOZE_UNTIL = "snooze_until"
    private const val K_NOTIFIED_VERSION = "notified_version"
    private const val SNOOZE_MS = 12 * 3_600_000L
    /** How long install/update screens are let past the Settings tamper guard after tapping Update. */
    private const val INSTALL_GRACE_MS = 3 * 60_000L

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** The update found by the last check, if it is still newer than this build. */
    fun known(context: Context): AvailableUpdate? =
        prefs(context).getString(K_UPDATE, null)?.let(UpdateLogic::decode)
            ?.takeIf { UpdateLogic.compare(it.version, BuildConfig.VERSION_NAME) > 0 }

    fun lastCheckedAt(context: Context): Long = prefs(context).getLong(K_CHECKED_AT, 0L)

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
                putLong(K_CHECKED_AT, System.currentTimeMillis())
                if (update != null) putString(K_UPDATE, UpdateLogic.encode(update)) else remove(K_UPDATE)
            }.apply()
            update
        } finally {
            conn.disconnect()
        }
    }

    /** Check from the app: updates [state] so the pop-up and the Settings row can react. */
    suspend fun checkForUi(context: Context, manual: Boolean) {
        val s = _state.value
        if (s is State.Downloading || s is State.Checking) return
        if (!manual && s !is State.Idle) return   // never interrupt a pop-up that is already showing
        _state.value = State.Checking
        _state.value = try {
            val u = check(context)
            when {
                u == null -> if (manual) State.UpToDate else State.Idle
                manual || !snoozed(context, u.version) -> State.Available(u)
                else -> State.Idle
            }
        } catch (e: Exception) {
            val u = known(context)
            if (manual) State.Failed(u, "Could not reach GitHub. Check your connection and try again.")
            else if (u != null && !snoozed(context, u.version)) State.Available(u) else State.Idle
        }
    }

    /** Shows the pop-up for an update found earlier (e.g. by the background check), unless snoozed. */
    fun offerKnown(context: Context) {
        if (_state.value !is State.Idle) return
        known(context)?.takeIf { !snoozed(context, it.version) }?.let { _state.value = State.Available(it) }
    }

    /** "Later": the pop-up stays away for this version for 12 hours. */
    fun snooze(context: Context) {
        val v = when (val s = _state.value) {
            is State.Available -> s.update.version
            is State.Failed -> s.update?.version
            is State.ReadyToInstall -> s.update.version
            else -> null
        }
        if (v != null) prefs(context).edit().putString(K_SNOOZE_VERSION, v)
            .putLong(K_SNOOZE_UNTIL, System.currentTimeMillis() + SNOOZE_MS).apply()
        if (_state.value !is State.Downloading) _state.value = State.Idle
    }

    fun dismiss() {
        if (_state.value !is State.Downloading) _state.value = State.Idle
    }

    private fun snoozed(context: Context, version: String): Boolean {
        val p = prefs(context)
        return p.getString(K_SNOOZE_VERSION, null) == version && System.currentTimeMillis() < p.getLong(K_SNOOZE_UNTIL, 0L)
    }

    /** True once per version: whether the background check should post a notification. */
    fun shouldNotify(context: Context, version: String): Boolean {
        val p = prefs(context)
        if (p.getString(K_NOTIFIED_VERSION, null) == version) return false
        p.edit().putString(K_NOTIFIED_VERSION, version).apply()
        return true
    }

    private fun apkFile(context: Context, version: String): File =
        File(File(context.cacheDir, "updates").apply { mkdirs() }, "ShieldHero-$version.apk")

    /** Downloads the APK (with progress), verifies it and moves to [State.ReadyToInstall]. */
    suspend fun download(context: Context, update: AvailableUpdate) {
        if (_state.value is State.Downloading) return
        _state.value = State.Downloading(update, 0f)
        _state.value = try {
            val file = withContext(Dispatchers.IO) { fetch(context, update) }
            verify(context, file)?.let { problem -> file.delete(); error(problem) }
            State.ReadyToInstall(update, file)
        } catch (e: Exception) {
            State.Failed(update, e.message?.takeIf { it.isNotBlank() } ?: "The download failed. Try again.")
        }
    }

    private fun fetch(context: Context, update: AvailableUpdate): File {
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
                            if (p - lastShown >= 0.01f) { lastShown = p; _state.value = State.Downloading(update, p) }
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
