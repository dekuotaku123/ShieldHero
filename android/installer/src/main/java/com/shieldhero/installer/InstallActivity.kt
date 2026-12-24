package com.shieldhero.installer

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.security.MessageDigest
import kotlin.concurrent.thread

/**
 * Installs the ShieldHero APK carried in this app's assets through Android's PackageInstaller session
 * API, the way app stores do. Android still shows its own confirmation, and any block by Android or
 * Play Protect is reported as it is.
 */
class InstallActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var main: Button
    private lateinit var info: Button
    private lateinit var second: Button

    private var busy = false
    private var problem: String? = null
    /** The user went to "Install unknown apps" from here: carry on by itself once it is allowed. */
    private var waitingForPermission = false

    private val results = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = onResult(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        waitingForPermission = savedInstanceState?.getBoolean(KEY_WAITING) ?: false
        setContentView(buildUi())
        val filter = IntentFilter(ACTION_RESULT)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(results, filter, RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(results, filter, "$packageName.NO_ONE", null)
        }
    }

    override fun onDestroy() {
        unregisterReceiver(results)
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_WAITING, waitingForPermission)
    }

    override fun onResume() {
        super.onResume()
        if (waitingForPermission) {
            waitingForPermission = false
            if (packageManager.canRequestPackageInstalls()) { install(); return }
        }
        render()
    }

    // ---- Installing -------------------------------------------------------------------------------

    private fun start() {
        problem = null
        if (packageManager.canRequestPackageInstalls()) { install(); return }
        waitingForPermission = true
        startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
    }

    private fun install() {
        if (busy) return
        busy = true
        problem = null
        render()
        val app = applicationContext
        thread {
            val error = try {
                commit(app)
                null
            } catch (e: Exception) {
                e.message ?: e.javaClass.simpleName
            }
            if (error != null) runOnUiThread { finishWith(error) }
        }
    }

    private fun commit(context: Context) {
        val apk = File(context.cacheDir, "shieldhero.apk")
        context.assets.open("shieldhero.apk").use { input -> apk.outputStream().use { input.copyTo(it) } }
        try {
            verify(context, apk)
            val installer = context.packageManager.packageInstaller
            // Sessions left over from an earlier, interrupted try.
            installer.mySessions.forEach { runCatching { installer.abandonSession(it.sessionId) } }
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setAppPackageName(TARGET)
                setSize(apk.length())
            }
            val id = installer.createSession(params)
            try {
                installer.openSession(id).use { session ->
                    session.openWrite("base.apk", 0, apk.length()).use { out ->
                        apk.inputStream().use { it.copyTo(out) }
                        session.fsync(out)
                    }
                    // Mutable: Android adds the result to it. Limited to this package.
                    val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                    val result = Intent(ACTION_RESULT).setPackage(context.packageName)
                    session.commit(PendingIntent.getBroadcast(context, id, result, flags).intentSender)
                }
            } catch (e: Exception) {
                runCatching { installer.abandonSession(id) }
                throw e
            }
        } finally {
            apk.delete()
        }
    }

    /** Only a ShieldHero signed with the developer's key is ever installed. */
    private fun verify(context: Context, apk: File) {
        val info = context.packageManager.getPackageArchiveInfo(apk.path, signatureFlags())
            ?: error("The app inside this installer can't be read. Download the installer again.")
        if (info.packageName != TARGET || SIGNER !in digests(info)) {
            error("The app inside this installer is not the original ShieldHero. Download the installer again.")
        }
    }

    private fun signatureFlags() =
        if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES
        else @Suppress("DEPRECATION") PackageManager.GET_SIGNATURES

    private fun digests(info: PackageInfo): List<String> {
        val certs = if (Build.VERSION.SDK_INT >= 28) info.signingInfo?.apkContentsSigners
        else @Suppress("DEPRECATION") info.signatures
        return certs.orEmpty().map { c ->
            MessageDigest.getInstance("SHA-256").digest(c.toByteArray()).joinToString("") { "%02x".format(it) }
        }
    }

    private fun onResult(intent: Intent) {
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                else @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_INTENT)
                try {
                    startActivity(confirm!!)
                } catch (e: Exception) {
                    finishWith("Android's confirmation could not be opened. Try again.")
                }
            }
            PackageInstaller.STATUS_SUCCESS -> finishWith(null)
            PackageInstaller.STATUS_FAILURE_ABORTED -> finishWith("The installation was cancelled.\n$message")
            PackageInstaller.STATUS_FAILURE_BLOCKED -> finishWith("Android or Play Protect blocked the installation.\n$message")
            PackageInstaller.STATUS_FAILURE_CONFLICT ->
                finishWith("A different ShieldHero is already installed. Uninstall it first, then try again.\n$message")
            PackageInstaller.STATUS_FAILURE_STORAGE -> finishWith("There is not enough free space.\n$message")
            PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> finishWith("This phone can't run ShieldHero.\n$message")
            else -> finishWith("The installation failed.\n$message")
        }
    }

    private fun finishWith(error: String?) {
        busy = false
        problem = error?.trim()
        render()
    }

    // ---- Screen -----------------------------------------------------------------------------------

    private fun installedVersion(): String? =
        runCatching { packageManager.getPackageInfo(TARGET, 0).versionName }.getOrNull()

    private fun render() {
        val carried = packageManager.getPackageInfo(packageName, 0).versionName.orEmpty()
        val installed = installedVersion()
        val done = installed != null && compare(installed, carried) >= 0
        main.isEnabled = !busy
        second.visibility = if (done && !busy) View.VISIBLE else View.GONE
        info.visibility = if (done && !busy && Build.VERSION.SDK_INT >= 33) View.VISIBLE else View.GONE
        when {
            busy -> {
                status.text = "Installing ShieldHero $carried…\nConfirm when Android asks."
                main.text = "Installing…"
            }
            done -> {
                status.text = buildString {
                    append("ShieldHero $installed is installed. Open it to finish the setup.")
                    // Android 13+ may hold back Accessibility for any app from outside a store; only the user can allow it.
                    if (Build.VERSION.SDK_INT >= 33) append(
                        "\n\nIf Android refuses Accessibility (“Restricted setting” or “App was denied access”):" +
                            "\n1. Close that message.\n2. Tap App info below.\n3. Tap ⋮ at the top right, then Allow restricted settings." +
                            "\n4. Turn Accessibility on again.\n\nThe ⋮ option only appears after Android has refused once.",
                    )
                }
                main.text = "Open ShieldHero"
                main.setOnClickListener { packageManager.getLaunchIntentForPackage(TARGET)?.let(::startActivity) }
            }
            else -> {
                status.text = problem ?: buildString {
                    append(if (installed == null) "Installs ShieldHero $carried on this phone." else "Updates ShieldHero $installed to $carried. Your settings are kept.")
                    if (!packageManager.canRequestPackageInstalls()) {
                        append("\n\nAndroid first asks you to allow this installer to install apps. Turn the switch on, then come back.")
                    }
                }
                main.text = if (problem != null) "Try again" else if (installed == null) "Install ShieldHero" else "Update ShieldHero"
                main.setOnClickListener { start() }
            }
        }
    }

    private fun compare(a: String, b: String): Int {
        val x = a.split('.').map { it.toIntOrNull() ?: 0 }
        val y = b.split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(x.size, y.size)) {
            val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }
            if (d != 0) return d
        }
        return 0
    }

    private fun buildUi(): View {
        fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(28), dp(48), dp(28), dp(48))
        }
        column.addView(ImageView(this).apply { setImageResource(R.mipmap.ic_launcher) }, LinearLayout.LayoutParams(dp(96), dp(96)))
        column.addView(TextView(this).apply {
            text = "ShieldHero"
            textSize = 28f
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(20) })
        status = TextView(this).apply {
            textSize = 16f
            setTextColor(0xFFD9D4EA.toInt())
            gravity = Gravity.CENTER
        }
        column.addView(status, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(16) })
        main = Button(this).apply {
            isAllCaps = false
            textSize = 17f
            setTextColor(0xFF111114.toInt())
            backgroundTintList = ColorStateList.valueOf(0xFFB19BFA.toInt())
        }
        column.addView(main, LinearLayout.LayoutParams(MATCH_PARENT, dp(60)).apply { topMargin = dp(32) })
        info = Button(this, null, android.R.attr.borderlessButtonStyle).apply {
            isAllCaps = false
            text = "App info"
            setTextColor(0xFFB19BFA.toInt())
            setOnClickListener { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$TARGET"))) }
        }
        column.addView(info, LinearLayout.LayoutParams(MATCH_PARENT, dp(52)).apply { topMargin = dp(8) })
        second = Button(this, null, android.R.attr.borderlessButtonStyle).apply {
            isAllCaps = false
            text = "Remove this installer"
            setTextColor(0xFFB19BFA.toInt())
            setOnClickListener { startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:$packageName"))) }
        }
        column.addView(second, LinearLayout.LayoutParams(MATCH_PARENT, dp(52)).apply { topMargin = dp(8) })
        return ScrollView(this).apply {
            isFillViewport = true
            fitsSystemWindows = true
            addView(column)
        }
    }

    private companion object {
        const val TARGET = "com.shieldhero.app"
        const val ACTION_RESULT = "com.shieldhero.installer.RESULT"
        const val KEY_WAITING = "waiting"
        const val SIGNER = "009ae85da580aa496d3b41608f369ba90daf85186875c3aaa986c55604697da1"
    }
}
