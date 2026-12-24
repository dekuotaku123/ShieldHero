package com.shieldhero.app.ui.onboarding

import android.Manifest
import android.app.Activity
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.AdminPanelSettings
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.QueryStats
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.VpnLock
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.shieldhero.app.services.DnsVpnService
import com.shieldhero.app.services.Permissions
import com.shieldhero.app.services.SetupItem
import com.shieldhero.app.ui.common.BentoCard
import com.shieldhero.app.ui.common.StatusPill
import com.shieldhero.app.ui.navigation.LocalContainer
import com.shieldhero.app.ui.theme.LocalStatusColors
import com.shieldhero.app.ui.theme.MorphBadge
import kotlinx.coroutines.launch

fun SetupItem.icon(): ImageVector = when (this) {
    SetupItem.ACCESSIBILITY -> Icons.Rounded.AccessibilityNew
    SetupItem.OVERLAY -> Icons.Rounded.Layers
    SetupItem.NOTIFICATIONS -> Icons.Rounded.Notifications
    SetupItem.USAGE -> Icons.Rounded.QueryStats
    SetupItem.DEVICE_ADMIN -> Icons.Rounded.AdminPanelSettings
    SetupItem.BATTERY -> Icons.Rounded.BatteryChargingFull
    SetupItem.VPN -> Icons.Rounded.VpnLock
    SetupItem.AUTOSTART -> Icons.Rounded.RestartAlt
}

/** Permission wizard (first launch) and Permission Diagnostics (from Settings / dashboard). */
@Composable
fun OnboardingScreen(isWizard: Boolean, onDone: () -> Unit) {
    val context = LocalContext.current
    val container = LocalContainer.current
    val scope = rememberCoroutineScope()
    var refresh by remember { mutableIntStateOf(0) }
    var statuses by remember { mutableStateOf(Permissions.applicableItems().associateWith { Permissions.isGranted(context, it) }) }

    LifecycleResumeEffect(refresh) {
        statuses = Permissions.applicableItems().associateWith { Permissions.isGranted(context, it) }
        onPauseOrDispose { }
    }

    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { refresh++ }
    val vpnLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            scope.launch { container.settings.setVpnEnabled(true) }
            DnsVpnService.start(context)
        }
        refresh++
    }
    val settingsLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { refresh++ }

    fun open(item: SetupItem) {
        when {
            item == SetupItem.NOTIFICATIONS && Build.VERSION.SDK_INT >= 33 -> notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            item == SetupItem.VPN -> {
                val intent = Permissions.settingsIntent(context, item)
                if (intent == null) {
                    scope.launch { container.settings.setVpnEnabled(true) }
                    DnsVpnService.start(context)
                    refresh++
                } else vpnLauncher.launch(intent)
            }
            item == SetupItem.AUTOSTART -> {
                com.shieldhero.app.services.ShieldAccessibilityService.settingsGraceUntil = System.currentTimeMillis() + 90_000
                // Some MIUI builds don't export a screen; try each known one, then App info.
                val opened = com.shieldhero.app.services.XiaomiAutostart.intents(context).any { intent ->
                    runCatching { settingsLauncher.launch(intent) }.isSuccess
                }
                if (!opened) refresh++
            }
            else -> Permissions.settingsIntent(context, item)?.let { runCatching { settingsLauncher.launch(it) } }
        }
    }

    val required = Permissions.applicableItems().filter { it.required }
    val doneCount = Permissions.applicableItems().count { statuses[it] == true }
    val requiredDone = required.all { statuses[it] == true }
    val status = LocalStatusColors.current

    LazyColumn(
        Modifier.fillMaxSize().testTag("onboarding").then(if (isWizard) Modifier.statusBarsPadding().navigationBarsPadding() else Modifier),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                MorphBadge(active = requiredDone, color = if (requiredDone) status.success else status.warning, size = 88.dp)
                Spacer(Modifier.height(16.dp))
                Text(if (isWizard) "Set up your shield" else "Permission diagnostics", style = MaterialTheme.typography.headlineMedium)
                Text(
                    "Everything runs on this device. Every feature is free, with nothing to unlock.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
                Spacer(Modifier.height(16.dp))
                LinearProgressIndicator(progress = { doneCount / Permissions.applicableItems().size.toFloat() }, modifier = Modifier.fillMaxWidth())
                Text("$doneCount of ${Permissions.applicableItems().size} ready", style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 6.dp))
            }
        }
        items(Permissions.applicableItems(), key = { it.name }) { item ->
            val granted = statuses[item] == true
            BentoCard(Modifier.fillMaxWidth().testTag("setup_card_${item.name}")) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(item.icon(), null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.padding(6.dp))
                    Text(item.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    StatusPill(
                        text = when {
                            granted -> "Active"
                            item.required -> "Needs setup"
                            else -> "Optional"
                        },
                        color = when {
                            granted -> status.success
                            item.required -> status.warning
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.testTag("status_${item.name}"),
                    )
                }
                Text(item.description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
                AnimatedVisibility(!granted) {
                    Column {
                        if (item == SetupItem.ACCESSIBILITY && Build.VERSION.SDK_INT >= 33) {
                            RestrictedSettingsHelp(
                                blocked = remember(refresh, statuses) { Permissions.restrictedSettingsBlocked(context) },
                                onOpenAppInfo = { runCatching { settingsLauncher.launch(Permissions.appDetailsIntent(context)) } },
                            )
                        }
                        FilledTonalButton(onClick = { open(item) }, modifier = Modifier.padding(top = 8.dp).testTag("setup_button_${item.name}")) {
                            Text(if (item == SetupItem.VPN) "Turn on DNS filter" else "Open settings")
                        }
                        if (item == SetupItem.AUTOSTART &&
                            com.shieldhero.app.services.XiaomiAutostart.state(context) == com.shieldhero.app.services.XiaomiAutostart.State.UNKNOWN
                        ) {
                            // This MIUI build hides the switch's state from apps: let the user confirm.
                            TextButton(
                                onClick = { com.shieldhero.app.services.XiaomiAutostart.setConfirmed(context, true); refresh++ },
                                modifier = Modifier.testTag("autostart_confirm"),
                            ) { Text("I've turned Autostart on") }
                        }
                    }
                }
            }
        }
        item {
            Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Button(onClick = onDone, modifier = Modifier.fillMaxWidth().testTag("onboarding_done")) {
                    Text(if (!isWizard) "Done" else if (requiredDone) "Start protecting" else "Continue, I'll finish later")
                }
                if (isWizard && !requiredDone) {
                    Text(
                        "Missing required permissions stay flagged on your dashboard.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }
        }
    }
}

/**
 * Step-by-step way past Android's "Restricted setting" message, shown on the Accessibility card.
 * [blocked]: true when Android reports the restriction is on (shown as a warning), null when unknown.
 */
@Composable
private fun RestrictedSettingsHelp(blocked: Boolean?, onOpenAppInfo: () -> Unit) {
    if (blocked == false) return
    val strong = blocked == true
    val tone = if (strong) LocalStatusColors.current.warning else MaterialTheme.colorScheme.tertiary
    Column(
        Modifier.padding(top = 10.dp).fillMaxWidth()
            .background(tone.copy(alpha = 0.12f), MaterialTheme.shapes.medium)
            .padding(14.dp)
            .testTag("restricted_help"),
    ) {
        Text(
            if (strong) "Android is blocking this switch" else "See “Restricted setting”?",
            style = MaterialTheme.typography.titleSmall, color = tone,
        )
        Text(
            "Apps installed from a downloaded file need one extra permission first. It takes 30 seconds:",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp),
        )
        listOf(
            "Tap Open settings below, tap ShieldHero and try to turn it on once. When “Restricted setting” appears, tap OK.",
            "Come back and tap Open App info.",
            "Tap ⋮ (top-right corner) → Allow restricted settings, then confirm with your PIN or fingerprint.",
            "Tap Open settings again and turn ShieldHero on.",
        ).forEachIndexed { i, step ->
            Row(Modifier.padding(top = 6.dp)) {
                Text("${i + 1}.", style = MaterialTheme.typography.bodySmall, color = tone, modifier = Modifier.width(20.dp))
                Text(step, style = MaterialTheme.typography.bodySmall)
            }
        }
        Text(
            "No ⋮ in App info? Do step 1 first: the option only appears after one try.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp),
        )
        TextButton(onClick = onOpenAppInfo, modifier = Modifier.testTag("open_app_info")) { Text("Open App info") }
    }
}
