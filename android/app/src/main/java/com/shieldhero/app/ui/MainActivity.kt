package com.shieldhero.app.ui

import android.content.Intent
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
        if (savedInstanceState == null) handleInstallTap(intent)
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

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleInstallTap(intent)
    }

    /** Updates run in the background; only tapping their "ready to install" notification starts one here. */
    private fun handleInstallTap(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_INSTALL_UPDATE, false) != true) return
        lifecycleScope.launch { AppUpdater.openReady(applicationContext) }
    }

    companion object {
        const val EXTRA_INSTALL_UPDATE = "install_update"
    }
}
