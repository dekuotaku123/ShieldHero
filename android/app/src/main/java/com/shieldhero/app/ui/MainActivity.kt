package com.shieldhero.app.ui

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.shieldhero.app.services.update.AppUpdater
import com.shieldhero.app.ui.common.UpdateDialog
import kotlinx.coroutines.launch
import com.shieldhero.app.container
import com.shieldhero.app.ui.navigation.ShieldRoot
import com.shieldhero.app.ui.theme.ShieldTheme

/** FragmentActivity (a ComponentActivity) so BiometricPrompt can attach. */
class MainActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        val splash = installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val c = container
        var ready = false
        splash.setKeepOnScreenCondition { !ready }
        setContent {
            val settings by c.settings.settings.collectAsStateWithLifecycle(initialValue = null)
            val s = settings ?: return@setContent
            ready = true
            ShieldTheme(s.themeMode, s.dynamicColor, s.accent) {
                ShieldRoot(c, s)
                UpdateDialog()
            }
        }
    }

    /** Every time ShieldHero is opened: look for an update (at most every 30 minutes) or offer one already found. */
    override fun onResume() {
        super.onResume()
        val app = applicationContext
        if (System.currentTimeMillis() - AppUpdater.lastCheckedAt(app) > UPDATE_CHECK_INTERVAL_MS) {
            lifecycleScope.launch { AppUpdater.checkForUi(app, manual = false) }
        } else {
            AppUpdater.offerKnown(app)
        }
    }

    private companion object {
        const val UPDATE_CHECK_INTERVAL_MS = 30 * 60_000L
    }
}
