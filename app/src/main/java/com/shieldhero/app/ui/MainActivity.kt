package com.shieldhero.app.ui

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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
            }
        }
    }
}
