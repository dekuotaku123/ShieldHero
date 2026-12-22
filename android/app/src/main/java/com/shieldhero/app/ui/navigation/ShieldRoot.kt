package com.shieldhero.app.ui.navigation

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
    const val APP_PICKER = "apps/{profileId}?limits={limits}"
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

    /** [limits]: pick apps for the Scroll limit tab (daily time allowance) instead of the blocklist. */
    fun appPicker(profileId: Long, limits: Boolean = false) = "apps/$profileId?limits=$limits"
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
                "lock" -> ReadableWidth(560.dp) { AppLockScreen(onUnlocked = { container.appLocked.value = false }) }
                "onboarding" -> ReadableWidth {
                    OnboardingScreen(
                        isWizard = true,
                        onDone = { scope.launch { container.settings.setOnboardingDone(true) } },
                    )
                }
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

    val goTab: (String) -> Unit = { r ->
        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        nav.navigate(r) {
            popUpTo(nav.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    // Tablets, landscape and wide split-screen windows get a side rail; phones keep the bottom pill.
    BoxWithConstraints(Modifier.fillMaxSize()) {
    val wide = maxWidth >= WIDE_LAYOUT_MIN
    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            if (showBar && !wide) {
                // Floating pill: ink in light mode, white in dark mode. The selected tab sits in a circle.
                Box(Modifier.fillMaxWidth().navigationBarsPadding().padding(start = 20.dp, end = 20.dp, top = 6.dp, bottom = 10.dp)) {
                    Surface(
                        shape = CircleShape, color = MaterialTheme.colorScheme.inverseSurface, shadowElevation = 8.dp,
                        modifier = Modifier.fillMaxWidth().testTag("bottom_pill"),
                    ) {
                        Row(Modifier.padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Routes.tabs.forEach { tab ->
                                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                                    TabBubble(tab, route.startsWith(tab.route)) { goTab(tab.route) }
                                }
                            }
                        }
                    }
                }
            }
        },
    ) { padding ->
        Row(Modifier.fillMaxSize().padding(padding)) {
            if (showBar && wide) {
                // The same pill, standing upright at the side of the screen.
                Box(Modifier.fillMaxHeight().padding(start = 16.dp, end = 8.dp, top = 16.dp, bottom = 16.dp), contentAlignment = Alignment.Center) {
                    Surface(
                        shape = CircleShape, color = MaterialTheme.colorScheme.inverseSurface, shadowElevation = 8.dp,
                        modifier = Modifier.testTag("side_rail"),
                    ) {
                        Column(
                            Modifier.padding(6.dp).verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Routes.tabs.forEach { tab -> TabBubble(tab, route.startsWith(tab.route)) { goTab(tab.route) } }
                        }
                    }
                }
            }
            // Screens are laid out for phone widths: on a big screen they stay a readable column in the middle.
            Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.TopCenter) {
                Box(Modifier.widthIn(max = READABLE_MAX).fillMaxWidth().fillMaxHeight()) {
        CompositionLocalProvider(LocalSnackbar provides snackbar) {
            NavHost(nav, startDestination = Routes.SHIELD, modifier = Modifier.fillMaxSize()) {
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
                        onPickApps = { id, limits -> nav.navigate(Routes.appPicker(id, limits)) },
                    )
                }
                composable(Routes.FOCUS) { FocusScreen(onEditProfile = { nav.navigate(Routes.profile(it)) }) }
                composable(Routes.INSIGHTS) { InsightsScreen() }
                composable(Routes.SETTINGS) { SettingsScreen(onOpenPermissions = { nav.navigate(Routes.PERMISSIONS) }) }
                composable(
                    Routes.APP_PICKER,
                    arguments = listOf(
                        navArgument("profileId") { type = NavType.LongType },
                        navArgument("limits") { type = NavType.BoolType; defaultValue = false },
                    ),
                ) { entry ->
                    AppPickerScreen(
                        profileId = entry.arguments?.getLong("profileId") ?: 0L,
                        limits = entry.arguments?.getBoolean("limits") ?: false,
                        onBack = { nav.popBackStack() },
                    )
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
        }
    }
    }
}

/** Width from which the app switches to the tablet layout (side rail, centred content). */
val WIDE_LAYOUT_MIN = 600.dp

/** Widest a screen's content column gets on a tablet. */
val READABLE_MAX = 760.dp

/** One tab of the navigation pill; the selected tab sits in a circle. */
@Composable
private fun TabBubble(tab: TabDestination, selected: Boolean, onClick: () -> Unit) {
    val bubble by androidx.compose.animation.animateColorAsState(
        if (selected) MaterialTheme.colorScheme.inverseOnSurface else Color.Transparent, label = "tabBubble",
    )
    val tint by androidx.compose.animation.animateColorAsState(
        if (selected) MaterialTheme.colorScheme.inverseSurface else MaterialTheme.colorScheme.inverseOnSurface.copy(alpha = 0.62f),
        label = "tabTint",
    )
    Box(
        Modifier.size(52.dp).clip(CircleShape).background(bubble).clickable(onClick = onClick).testTag("tab_${tab.route}"),
        contentAlignment = Alignment.Center,
    ) { Icon(tab.icon, tab.label, tint = tint) }
}

/** Centres full-screen content (setup wizard, app lock) at a readable width on tablets. */
@Composable
fun ReadableWidth(maxWidth: androidx.compose.ui.unit.Dp = READABLE_MAX, content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background), contentAlignment = Alignment.TopCenter) {
        Box(Modifier.widthIn(max = maxWidth).fillMaxWidth().fillMaxHeight()) { content() }
    }
}
