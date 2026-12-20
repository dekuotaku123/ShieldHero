package com.shieldhero.app.ui.navigation

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Insights
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.shieldhero.app.data.prefs.AppSettings
import com.shieldhero.app.di.AppContainer
import com.shieldhero.app.ui.blocklist.AppPickerScreen
import com.shieldhero.app.ui.blocklist.BlocklistScreen
import com.shieldhero.app.ui.common.LocalUnlockGate
import com.shieldhero.app.ui.common.UnlockDialogHost
import com.shieldhero.app.ui.common.UnlockGateController
import com.shieldhero.app.ui.focus.FocusScreen
import com.shieldhero.app.ui.focus.ProfileEditorScreen
import com.shieldhero.app.ui.insights.InsightsScreen
import com.shieldhero.app.ui.onboarding.OnboardingScreen
import com.shieldhero.app.ui.settings.AppLockScreen
import com.shieldhero.app.ui.settings.SettingsScreen
import com.shieldhero.app.ui.shield.ShieldScreen
import kotlinx.coroutines.launch

val LocalContainer = staticCompositionLocalOf<AppContainer> { error("AppContainer not provided") }
val LocalSnackbar = staticCompositionLocalOf<SnackbarHostState> { error("Snackbar not provided") }

data class TabDestination(val route: String, val label: String, val icon: ImageVector)

object Routes {
    const val SHIELD = "shield"
    const val BLOCKLIST = "blocklist"
    const val FOCUS = "focus"
    const val INSIGHTS = "insights"
    const val SETTINGS = "settings"
    const val APP_PICKER = "apps/{profileId}"
    const val PROFILE = "profile/{profileId}"
    const val PERMISSIONS = "permissions"

    val tabs = listOf(
        TabDestination(SHIELD, "Home", Icons.Rounded.Shield),
        TabDestination(BLOCKLIST, "Blocklist", Icons.Rounded.Block),
        TabDestination(FOCUS, "Focus", Icons.Rounded.Timer),
        TabDestination(INSIGHTS, "Insights", Icons.Rounded.Insights),
        TabDestination(SETTINGS, "Settings", Icons.Rounded.Settings),
    )

    /** Every destination in the graph (used by tests to prove there is no paywall route). */
    val all = listOf("$BLOCKLIST?profile={profile}", SHIELD, FOCUS, INSIGHTS, SETTINGS, APP_PICKER, PROFILE, PERMISSIONS)

    fun appPicker(profileId: Long) = "apps/$profileId"
    fun profile(profileId: Long) = "profile/$profileId"
    fun blocklist(profileId: Long) = "$BLOCKLIST?profile=$profileId"
}

@Composable
fun ShieldRoot(container: AppContainer, settings: AppSettings) {
    val scope = rememberCoroutineScope()
    val gate = remember { UnlockGateController(container.guard, scope) }
    val snackbar = remember { SnackbarHostState() }
    val locked by container.appLocked.collectAsStateWithLifecycle()

    CompositionLocalProvider(LocalContainer provides container, LocalUnlockGate provides gate, LocalSnackbar provides snackbar) {
        val screen = when {
            settings.appLock && locked && container.pinStore.hasPin() -> "lock"
            !settings.onboardingDone -> "onboarding"
            else -> "main"
        }
        AnimatedContent(screen, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "root") { target ->
            when (target) {
                "lock" -> AppLockScreen(onUnlocked = { container.appLocked.value = false })
                "onboarding" -> OnboardingScreen(
                    isWizard = true,
                    onDone = { scope.launch { container.settings.setOnboardingDone(true) } },
                )
                else -> MainScaffold(snackbar)
            }
        }
        UnlockDialogHost(gate, container.guard, container.settings)
    }
}

@Composable
fun MainScaffold(snackbar: SnackbarHostState, nav: NavHostController = rememberNavController()) {
    val backStack by nav.currentBackStackEntryAsState()
    val route = backStack?.destination?.route.orEmpty()
    val showBar = Routes.tabs.any { route.startsWith(it.route) }
    val haptics = LocalHapticFeedback.current

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            if (showBar) {
                Surface(color = MaterialTheme.colorScheme.background) {
                    Row(
                        Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 8.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Routes.tabs.forEach { tab ->
                            val selected = route.startsWith(tab.route)
                            val go = {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                nav.navigate(tab.route) {
                                    popUpTo(nav.graph.findStartDestination().id) { saveState = true }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            }
                            if (tab.route == Routes.FOCUS) {
                                // Centre action: raised yellow circle, like a primary "+" button.
                                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                                    val scale by androidx.compose.animation.core.animateFloatAsState(if (selected) 1.08f else 1f, label = "fab")
                                    Surface(
                                        onClick = go, shape = CircleShape, color = MaterialTheme.colorScheme.primary,
                                        shadowElevation = 6.dp,
                                        modifier = Modifier.size(56.dp).graphicsLayer { scaleX = scale; scaleY = scale }.testTag("tab_${tab.route}"),
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(tab.icon, tab.label, tint = MaterialTheme.colorScheme.onPrimary)
                                        }
                                    }
                                }
                            } else {
                                val tint by androidx.compose.animation.animateColorAsState(
                                    if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant, label = "tabTint",
                                )
                                Column(
                                    Modifier.weight(1f).clip(MaterialTheme.shapes.medium).clickable(onClick = go)
                                        .padding(vertical = 6.dp).testTag("tab_${tab.route}"),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                ) {
                                    Icon(tab.icon, null, tint = tint)
                                    Text(
                                        tab.label, style = MaterialTheme.typography.labelMedium, color = tint,
                                        fontWeight = if (selected) androidx.compose.ui.text.font.FontWeight.Bold else androidx.compose.ui.text.font.FontWeight.Medium,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
    ) { padding ->
        CompositionLocalProvider(LocalSnackbar provides snackbar) {
            NavHost(nav, startDestination = Routes.SHIELD, modifier = Modifier.fillMaxSize().padding(padding)) {
                composable(Routes.SHIELD) {
                    val toTab: (String) -> Unit = { r ->
                        nav.navigate(r) {
                            popUpTo(nav.graph.findStartDestination().id) { saveState = true }
                            launchSingleTop = true
                            restoreState = true
                        }
                    }
                    ShieldScreen(
                        onOpenPermissions = { nav.navigate(Routes.PERMISSIONS) },
                        onOpenFocus = { toTab(Routes.FOCUS) },
                        onOpenSettings = { toTab(Routes.SETTINGS) },
                    )
                }
                composable(
                    "${Routes.BLOCKLIST}?profile={profile}",
                    arguments = listOf(navArgument("profile") { type = NavType.LongType; defaultValue = 0L }),
                ) { entry ->
                    BlocklistScreen(
                        initialProfileId = entry.arguments?.getLong("profile") ?: 0L,
                        onPickApps = { nav.navigate(Routes.appPicker(it)) },
                    )
                }
                composable(Routes.FOCUS) { FocusScreen(onEditProfile = { nav.navigate(Routes.profile(it)) }) }
                composable(Routes.INSIGHTS) { InsightsScreen() }
                composable(Routes.SETTINGS) { SettingsScreen(onOpenPermissions = { nav.navigate(Routes.PERMISSIONS) }) }
                composable(Routes.APP_PICKER, arguments = listOf(navArgument("profileId") { type = NavType.LongType })) { entry ->
                    AppPickerScreen(profileId = entry.arguments?.getLong("profileId") ?: 0L, onBack = { nav.popBackStack() })
                }
                composable(Routes.PROFILE, arguments = listOf(navArgument("profileId") { type = NavType.LongType })) { entry ->
                    ProfileEditorScreen(
                        profileId = entry.arguments?.getLong("profileId") ?: 0L,
                        onBack = { nav.popBackStack() },
                        onManageRules = { nav.navigate(Routes.blocklist(it)) },
                    )
                }
                composable(Routes.PERMISSIONS) { OnboardingScreen(isWizard = false, onDone = { nav.popBackStack() }) }
            }
        }
    }
}
