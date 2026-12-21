package com.shieldhero.app.ui.settings

import android.app.Activity
import android.content.Intent
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AdminPanelSettings
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.HealthAndSafety
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.People
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.VpnLock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.shieldhero.app.BuildConfig
import com.shieldhero.app.data.db.PartnerEntity
import com.shieldhero.app.domain.StrictModePolicy
import com.shieldhero.app.domain.model.AccentPreset
import com.shieldhero.app.domain.model.ThemeMode
import com.shieldhero.app.domain.model.UnlockMode
import com.shieldhero.app.services.Permissions
import com.shieldhero.app.services.SetupItem
import com.shieldhero.app.ui.common.BentoCard
import com.shieldhero.app.ui.common.Format
import com.shieldhero.app.ui.common.LocalUnlockGate
import com.shieldhero.app.ui.common.NavRow
import com.shieldhero.app.ui.common.SectionHeader
import com.shieldhero.app.ui.common.StatusPill
import com.shieldhero.app.ui.common.SwitchRow
import com.shieldhero.app.ui.common.canUseBiometric
import com.shieldhero.app.ui.navigation.LocalContainer
import com.shieldhero.app.ui.navigation.LocalSnackbar
import com.shieldhero.app.ui.theme.LocalPastels
import com.shieldhero.app.ui.theme.LocalStatusColors
import com.shieldhero.app.ui.theme.LocalWidgetColors
import com.shieldhero.app.ui.theme.WidgetStyle
import com.shieldhero.app.ui.theme.InkScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.material.icons.rounded.NorthEast
import androidx.compose.material3.Surface
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

private val COOLDOWN_STEPS = listOf(1, 2, 5, 10, 15, 20, 30, 45, 60, 90, 120, 180, 240, 360, 480, 720, 1080, 1440)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(onOpenPermissions: () -> Unit) {
    val c = LocalContainer.current
    val vm: SettingsViewModel = viewModel { SettingsViewModel(c) }
    val settings by vm.settings.collectAsStateWithLifecycle()
    val partners by vm.partners.collectAsStateWithLifecycle()
    val vpnRunning by vm.vpnRunning.collectAsStateWithLifecycle()
    val gate = LocalUnlockGate.current
    val snackbar = LocalSnackbar.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val status = LocalStatusColors.current
    // Web & app protection controls (shared with the blocklist logic).
    val pvm: com.shieldhero.app.ui.blocklist.BlocklistViewModel = viewModel(key = "protection") {
        com.shieldhero.app.ui.blocklist.BlocklistViewModel(c, com.shieldhero.app.domain.model.GLOBAL_PROFILE_ID)
    }
    val browsers by pvm.browsers.collectAsStateWithLifecycle()
    LifecycleResumeEffect(Unit) {
        pvm.loadBrowsers()
        onPauseOrDispose { }
    }
    var showSafePicker by remember { mutableStateOf(false) }
    var nowTick by remember { mutableStateOf(System.currentTimeMillis()) }
    com.shieldhero.app.ui.common.VisibleTicker(30_000) { nowTick = System.currentTimeMillis() }

    var adminActive by remember { mutableStateOf(Permissions.isAdminActive(context)) }
    LifecycleResumeEffect(Unit) {
        adminActive = Permissions.isAdminActive(context)
        onPauseOrDispose { }
    }
    var showPin by remember { mutableStateOf(false) }
    var showAddPartner by remember { mutableStateOf(false) }
    var newCode by remember { mutableStateOf<Pair<PartnerEntity?, String>?>(null) }
    var newCodeFor by remember { mutableStateOf<Pair<String, String>?>(null) }
    var showDate by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }

    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) scope.launch {
            val r = vm.exportTo(context, uri)
            snackbar.showSnackbar(if (r.isSuccess) "Backup saved" else "Export failed: ${r.exceptionOrNull()?.message}")
        }
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            vm.readBackup(context, uri).fold(
                onSuccess = { file ->
                    gate.protect("Import backup (replaces rules, profiles and schedules)") {
                        scope.launch { snackbar.showSnackbar(vm.import(file)) }
                    }
                },
                onFailure = { snackbar.showSnackbar(it.message ?: "Invalid backup") },
            )
        }
    }
    val vpnLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode == Activity.RESULT_OK) vm.enableVpn(context)
    }

    var granted by remember { mutableStateOf(0 to 1) }
    LifecycleResumeEffect(Unit) {
        val items = Permissions.applicableItems()
        granted = items.count { Permissions.isGranted(context, it) } to items.size.coerceAtLeast(1)
        onPauseOrDispose { }
    }

    val s = settings ?: return
    WidgetStyle {
    LazyColumn(
        Modifier.fillMaxSize().statusBarsPadding().testTag("screen_settings"),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Row(verticalAlignment = Alignment.Bottom, modifier = Modifier.padding(bottom = 4.dp)) {
                Text("Settings", style = MaterialTheme.typography.displaySmall, modifier = Modifier.weight(1f))
                Text("v${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        // ---- Summary widgets ------------------------------------------------------------------
        item {
            val w = LocalWidgetColors.current
            val active = s.protectionActive(nowTick)
            Row(Modifier.fillMaxWidth().height(164.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                // Ink tile: protection status.
                Surface(shape = MaterialTheme.shapes.extraLarge, color = w.ink, modifier = Modifier.weight(1.15f).fillMaxHeight().testTag("summary_protection")) {
                    Column(Modifier.padding(18.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Protection", style = MaterialTheme.typography.titleSmall, color = w.onInk, modifier = Modifier.weight(1f))
                            Icon(Icons.Rounded.NorthEast, null, tint = w.onInk, modifier = Modifier.size(18.dp))
                        }
                        Spacer(Modifier.weight(1f))
                        Text(if (active) "On" else if (s.isPaused(nowTick)) "Paused" else "Off", style = MaterialTheme.typography.displayMedium, color = w.onInk)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(8.dp).clip(CircleShape).background(if (active) w.accent else w.onInk.copy(alpha = 0.4f)))
                            Spacer(Modifier.width(6.dp))
                            Text(if (s.strictEnabled) "Strict Mode on" else "Strict Mode off", style = MaterialTheme.typography.labelMedium, color = w.onInk.copy(alpha = 0.7f))
                        }
                    }
                }
                // White tile: setup ring.
                Surface(
                    onClick = onOpenPermissions, shape = MaterialTheme.shapes.extraLarge, color = w.tile,
                    modifier = Modifier.weight(1f).fillMaxHeight().testTag("summary_setup"),
                ) {
                    Column(Modifier.padding(18.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Setup", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                            Icon(Icons.Rounded.NorthEast, null, modifier = Modifier.size(18.dp))
                        }
                        Spacer(Modifier.weight(1f))
                        Box(Modifier.align(Alignment.CenterHorizontally), contentAlignment = Alignment.Center) {
                            com.shieldhero.app.ui.common.RingProgress(granted.first / granted.second.toFloat(), w.accent, Modifier.size(84.dp), stroke = 9.dp)
                            Text("${granted.first}/${granted.second}", style = MaterialTheme.typography.titleLarge)
                        }
                        Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
        item {
            val w = LocalWidgetColors.current
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                StatTile("Partners", "${partners.size}", if (s.partnerLock) "Lock on" else "Lock off", Modifier.weight(1f))
                StatTile("Uninstall guard", if (adminActive) "On" else "Off", if (adminActive) "Device admin" else "Not active", Modifier.weight(1f), highlight = adminActive)
                StatTile("DNS", if (s.vpnEnabled && vpnRunning) "On" else "Off", "Filter", Modifier.weight(1f))
            }
        }

        // ---- Web & app protection (first, so it is easy to find) ---------------------------
        protectionSection(s, pvm, browsers, c.installedApps, gate, nowTick) { pvm.loadApps(); showSafePicker = true }

        // ---- Strict mode -----------------------------------------------------------------
        item { SectionHeader("Strict Mode & anti-bypass", arrow = true) }
        item {
            InkScope {
            BentoCard(Modifier.fillMaxWidth()) {
                SwitchRow(
                    "Strict Mode", s.strictEnabled,
                    { on -> if (on) vm.setStrict(true) else gate.protect("Turn off Strict Mode") { vm.setStrict(false) } },
                    subtitle = "Changes that weaken protection need to be unlocked first", icon = Icons.Rounded.Lock, tag = "strict_switch",
                )
                Text("How to unlock", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
                UnlockMode.entries.forEach { mode ->
                    Row(
                        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium)
                            .selectable(selected = s.unlockMode == mode, role = Role.RadioButton) {
                                if (mode == UnlockMode.PIN && !vm.pinStore.hasPin()) { showPin = true; return@selectable }
                                gate.protect("Change unlock method") { vm.setUnlockMode(mode) }
                            }
                            .padding(vertical = 6.dp).testTag("unlock_mode_${mode.name}"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = s.unlockMode == mode, onClick = null)
                        Spacer(Modifier.width(8.dp))
                        Column {
                            Text(mode.label, style = MaterialTheme.typography.bodyLarge)
                            Text(mode.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                AnimatedVisibility(s.unlockMode == UnlockMode.COOLDOWN) {
                    var idx by remember(s.cooldownMinutes) { mutableFloatStateOf(COOLDOWN_STEPS.indexOfFirst { it >= s.cooldownMinutes }.coerceAtLeast(0).toFloat()) }
                    Column(Modifier.padding(top = 8.dp)) {
                        Text("Cooldown: ${Format.minutesLabel(COOLDOWN_STEPS[idx.toInt()])}", style = MaterialTheme.typography.titleSmall)
                        Slider(
                            value = idx, onValueChange = { idx = it }, valueRange = 0f..(COOLDOWN_STEPS.size - 1).toFloat(), steps = COOLDOWN_STEPS.size - 2,
                            onValueChangeFinished = {
                                val v = StrictModePolicy.clampCooldownMinutes(COOLDOWN_STEPS[idx.toInt()])
                                if (v >= s.cooldownMinutes) vm.setCooldown(v) else gate.protect("Shorten cooldown") { vm.setCooldown(v) }
                            },
                        )
                    }
                }
                AnimatedVisibility(s.unlockMode == UnlockMode.COMMITMENT) {
                    Column(Modifier.padding(top = 8.dp)) {
                        val now = System.currentTimeMillis()
                        Text(
                            if (s.commitmentUntil > now) "Locked until " + DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(s.commitmentUntil))
                            else "No active commitment",
                            style = MaterialTheme.typography.titleSmall, color = if (s.commitmentUntil > now) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                        )
                        Text("You can extend a commitment, never shorten it. The longest lock is 2 days.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                            items(listOf(1 to "1 h", 6 to "6 h", 12 to "12 h", 24 to "1 day", 48 to "2 days")) { (h, label) ->
                                AssistChip(onClick = {
                                    val target = System.currentTimeMillis() + h * 3_600_000L
                                    if (target > s.commitmentUntil) vm.setCommitmentUntil(target)
                                }, label = { Text(label) })
                            }
                        }
                    }
                }
                AnimatedVisibility(s.unlockMode == UnlockMode.CHALLENGE) {
                    Column(Modifier.padding(top = 8.dp)) {
                        Text("Lines to type: ${s.challengeSentences} (minimum 5)", style = MaterialTheme.typography.titleSmall)
                        Slider(
                            s.challengeSentences.toFloat(), { n -> vm.setChallengeSentences(n.toInt()) },
                            valueRange = 5f..8f, steps = 2,
                        )
                        var custom by remember(s.customChallenge) { mutableStateOf(s.customChallenge) }
                        OutlinedTextField(
                            custom, { custom = it.take(1000) }, label = { Text("Custom accountability text (optional)") }, minLines = 2,
                            modifier = Modifier.fillMaxWidth(),
                            trailingIcon = { if (custom != s.customChallenge) IconButton(onClick = { gate.protect("Change challenge text") { vm.setCustomChallenge(custom) } }) { Icon(Icons.Rounded.Check, "Save") } },
                        )
                    }
                }
            }
            }
        }
        item {
            BentoCard(Modifier.fillMaxWidth()) {
                SwitchRow(
                    "Settings tamper guard", s.tamperGuard,
                    { on -> if (on) vm.setTamperGuard(true) else gate.protect("Disable tamper guard") { vm.setTamperGuard(false) } },
                    subtitle = "While Strict Mode is on, or protection and uninstall protection are both on, covers App info, Force stop, Accessibility toggle-off and device-admin removal for ShieldHero and backs out",
                    icon = Icons.Rounded.HealthAndSafety,
                )
                SwitchRow(
                    "Guard date & time settings", s.guardDateTime,
                    { on -> if (on) vm.setGuardDateTime(true) else gate.protect("Allow date & time changes") { vm.setGuardDateTime(false) } },
                    subtitle = "Stops clock changes from cutting a timer or commitment short",
                )
                SwitchRow(
                    "Allow emergency 5-minute pause", s.allowEmergencyPause,
                    { on -> if (!on) vm.setAllowEmergencyPause(false) else gate.protect("Allow emergency pauses") { vm.setAllowEmergencyPause(true) } },
                    subtitle = "Shown on the block screen when Strict Mode allows it",
                )
                Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.AdminPanelSettings, null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(16.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Uninstall protection", style = MaterialTheme.typography.bodyLarge)
                        Text("Device administrator", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (adminActive) StatusPill("Active", status.success)
                    else TextButton(onClick = { Permissions.settingsIntent(context, SetupItem.DEVICE_ADMIN)?.let { context.startActivity(it) } }) { Text("Enable") }
                }
            }
        }

        // ---- Partners ---------------------------------------------------------------------
        item { SectionHeader("Accountability partners", arrow = true) }
        item {
            BentoCard(Modifier.fillMaxWidth().testTag("partners_card")) {
                SwitchRow(
                    "Partner lock", s.partnerLock,
                    { on ->
                        if (on && partners.isEmpty()) showAddPartner = true
                        else if (on) vm.setPartnerLock(true)
                        else gate.protect("Turn off partner lock") { vm.setPartnerLock(false) }
                    },
                    subtitle = "Weakening protection needs a partner's code or an emergency cooldown", icon = Icons.Rounded.People,
                )
                AnimatedVisibility(s.partnerLock) {
                    Column {
                        Text("Emergency cooldown: ${Format.minutesLabel(s.partnerEmergencyMinutes)}", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
                        Slider(
                            value = s.partnerEmergencyMinutes / 60f, valueRange = 1f..48f,
                            onValueChange = { h ->
                                val v = h.toInt().coerceAtLeast(1) * 60
                                if (v >= s.partnerEmergencyMinutes) vm.setPartnerEmergencyMinutes(v)
                            },
                        )
                    }
                }
                partners.forEach { p ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(40.dp).clip(CircleShape).background(LocalPastels.current.lavender.container), contentAlignment = Alignment.Center) {
                            Text(p.name.take(1).uppercase(), style = MaterialTheme.typography.titleMedium, color = LocalPastels.current.lavender.content)
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(p.name, style = MaterialTheme.typography.bodyLarge)
                            Text(p.email, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        IconButton(onClick = { gate.protect("Rotate ${p.name}'s code") { scope.launch { newCode = p to vm.rotate(p); newCodeFor = p.name to p.email } } }) { Icon(Icons.Rounded.Refresh, "Rotate code") }
                        IconButton(onClick = { gate.protect("Remove ${p.name}") { vm.removePartner(p) } }) { Icon(Icons.Rounded.Delete, "Remove") }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                    Button(onClick = { showAddPartner = true }, modifier = Modifier.testTag("add_partner")) { Text("Add partner") }
                    TextButton(onClick = {
                        scope.launch {
                            val text = vm.report()
                            context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), "Share report"))
                        }
                    }) { Icon(Icons.Rounded.Share, null); Spacer(Modifier.width(4.dp)); Text("Share report") }
                }
            }
        }

        // ---- Appearance --------------------------------------------------------------------
        item { SectionHeader("Appearance", arrow = true) }
        item {
            BentoCard(Modifier.fillMaxWidth()) {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    ThemeMode.entries.forEachIndexed { i, m ->
                        SegmentedButton(s.themeMode == m, { vm.setThemeMode(m) }, SegmentedButtonDefaults.itemShape(i, ThemeMode.entries.size), modifier = Modifier.testTag("theme_${m.name}")) { Text(m.label, maxLines = 1) }
                    }
                }
                if (Build.VERSION.SDK_INT >= 31) {
                    SwitchRow("Material You colours", s.dynamicColor, { vm.setDynamic(it) }, subtitle = "Use your wallpaper's colours", icon = Icons.Rounded.Palette)
                }
                Text("Accent", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 8.dp, bottom = 8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    AccentPreset.entries.forEach { a ->
                        val selected = s.accent == a && !s.dynamicColor
                        Box(
                            Modifier.size(40.dp).clip(CircleShape).background(Color(a.seed))
                                .then(if (selected) Modifier.border(3.dp, MaterialTheme.colorScheme.onSurface, CircleShape) else Modifier)
                                .clickable { vm.setAccent(a); if (s.dynamicColor) vm.setDynamic(false) }
                                .testTag("accent_${a.name}"),
                            contentAlignment = Alignment.Center,
                        ) { if (selected) Icon(Icons.Rounded.Check, a.label, tint = Color.White) }
                    }
                }
            }
        }

        // ---- Security ------------------------------------------------------------------------
        item { SectionHeader("Security & privacy", arrow = true) }
        item {
            BentoCard(Modifier.fillMaxWidth()) {
                NavRow(if (vm.pinStore.hasPin()) "Change app PIN" else "Set app PIN", "Used for app lock and the PIN unlock method", Icons.Rounded.Lock) {
                    if (vm.pinStore.hasPin()) gate.protect("Change PIN") { showPin = true } else showPin = true
                }
                SwitchRow(
                    "Lock ShieldHero with PIN", s.appLock,
                    { on -> if (on && !vm.pinStore.hasPin()) showPin = true else vm.setAppLock(on) },
                    subtitle = "Asks for your PIN every time you open the app",
                )
                if (canUseBiometric(context)) {
                    SwitchRow("Allow biometrics", s.biometric, { on -> if (on && !vm.pinStore.hasPin()) showPin = true else vm.setBiometric(on) }, icon = Icons.Rounded.Fingerprint)
                }
                SwitchRow("Neutral notifications", s.disguiseNotifications, { vm.setDisguise(it) }, subtitle = "Hide what ShieldHero is in notification text")
                var msg by remember(s.customMessage) { mutableStateOf(s.customMessage) }
                OutlinedTextField(
                    msg, { msg = it.take(280) }, label = { Text("Block screen message") }, placeholder = { Text("Breathe. You set this up for a reason.") },
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    trailingIcon = { if (msg != s.customMessage) IconButton(onClick = { vm.setCustomMessage(msg) }) { Icon(Icons.Rounded.Check, "Save") } },
                )
            }
        }

        // ---- DNS filter -------------------------------------------------------------------------
        item { SectionHeader("DNS filter", arrow = true) }
        item {
            BentoCard(Modifier.fillMaxWidth()) {
                SwitchRow(
                    "On-device DNS filter", s.vpnEnabled && vpnRunning,
                    { on ->
                        if (on) {
                            val intent = Permissions.settingsIntent(context, SetupItem.VPN)
                            if (intent == null) vm.enableVpn(context) else vpnLauncher.launch(intent)
                        } else gate.protect("Turn off DNS filter") { vm.disableVpn(context) }
                    },
                    subtitle = "Blocks domains in every app with a local VPN. Turn off Private DNS in Android settings for it to work.",
                    icon = Icons.Rounded.VpnLock,
                )
                var dns by remember(s.upstreamDns) { mutableStateOf(s.upstreamDns) }
                OutlinedTextField(
                    dns, { dns = it.trim() }, label = { Text("Upstream resolver") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    trailingIcon = { if (dns != s.upstreamDns && dns.matches(Regex("^\\d{1,3}(\\.\\d{1,3}){3}$"))) IconButton(onClick = { vm.setUpstreamDns(dns) }) { Icon(Icons.Rounded.Check, "Save") } },
                )
            }
        }

        // ---- Backup -------------------------------------------------------------------------------
        item { SectionHeader("Backup & data", arrow = true) }
        item {
            BentoCard(Modifier.fillMaxWidth()) {
                NavRow("Export backup", "Rules, profiles, schedules and preferences as JSON", Icons.Rounded.Backup) { exportLauncher.launch("shieldhero-backup.json") }
                NavRow("Import backup", "Replaces current rules, profiles and schedules", Icons.Rounded.Restore) { importLauncher.launch(arrayOf("application/json", "text/plain", "*/*")) }
                NavRow("Permission diagnostics", "Check every permission ShieldHero uses", Icons.Rounded.HealthAndSafety, Modifier.testTag("open_diagnostics"), onOpenPermissions)
                NavRow("Clear block history", "Deletes analytics logs. Streaks and journal stay.", Icons.Rounded.Delete) { confirmClear = true }
            }
        }
        item {
            Column(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("ShieldHero ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.labelLarge)
                Text("Every feature included. No ads, no accounts, no tracking.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    }

    if (showPin) PinDialog(onDismiss = { showPin = false }) { pin ->
        vm.setPin(pin)
        showPin = false
        scope.launch { snackbar.showSnackbar("PIN saved") }
    }

    if (showAddPartner) AddPartnerDialog(onDismiss = { showAddPartner = false }) { name, email ->
        showAddPartner = false
        scope.launch {
            val code = vm.addPartner(name, email)
            newCode = null to code
            newCodeFor = name to email
            vm.setPartnerLock(true)
        }
    }

    newCode?.let { (_, code) ->
        val (name, email) = newCodeFor ?: ("" to "")
        AlertDialog(
            onDismissRequest = { newCode = null },
            title = { Text("Approval code for $name") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(code, style = MaterialTheme.typography.headlineMedium.copy(fontFamily = com.shieldhero.app.ui.theme.JetBrainsMono), modifier = Modifier.testTag("partner_code"))
                    Text("Send this to $name now. ShieldHero only stores a salted hash, so it can't show this code again. Rotate it to issue a new one.", style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                Button(onClick = {
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(Intent.EXTRA_EMAIL, arrayOf(email))
                        .putExtra(Intent.EXTRA_SUBJECT, "Your ShieldHero approval code")
                        .putExtra(Intent.EXTRA_TEXT, "Hi $name, you're my accountability partner. Only give me this code if you agree I should change my blocking settings: $code")
                    context.startActivity(Intent.createChooser(send, "Send code"))
                    newCode = null
                }) { Text("Send to partner") }
            },
            dismissButton = { TextButton(onClick = { newCode = null }) { Text("Done") } },
        )
    }

    SafeAppDialogs(show = showSafePicker, onDismiss = { showSafePicker = false }, s = s, vm = pvm, repo = c.installedApps)

    if (showDate) {
        val state = rememberDatePickerState(initialSelectedDateMillis = System.currentTimeMillis() + 86_400_000L)
        DatePickerDialog(
            onDismissRequest = { showDate = false },
            confirmButton = {
                TextButton(onClick = {
                    state.selectedDateMillis?.let { picked ->
                        val end = picked + 86_399_000L // end of that day (UTC date from picker)
                        if (end > s.commitmentUntil && end > System.currentTimeMillis()) vm.setCommitmentUntil(com.shieldhero.app.domain.StrictModePolicy.clampLockUntil(end, System.currentTimeMillis()))
                    }
                    showDate = false
                }) { Text("Lock until then") }
            },
            dismissButton = { TextButton(onClick = { showDate = false }) { Text("Cancel") } },
        ) { DatePicker(state) }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear block history?") },
            text = { Text("Charts and top-blocked lists will start from zero.") },
            confirmButton = { Button(onClick = { vm.clearLogs(); confirmClear = false }) { Text("Clear") } },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun PinDialog(onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var pin by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    val valid = com.shieldhero.app.data.security.PinStore.isValidPin(pin) && pin == confirm
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("App PIN") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(pin, { v -> pin = v.filter(Char::isDigit).take(12) }, label = { Text("New PIN (4–12 digits)") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword), modifier = Modifier.testTag("pin_new"))
                OutlinedTextField(confirm, { v -> confirm = v.filter(Char::isDigit).take(12) }, label = { Text("Confirm PIN") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword), modifier = Modifier.testTag("pin_confirm"))
            }
        },
        confirmButton = { Button(onClick = { onSave(pin) }, enabled = valid, modifier = Modifier.testTag("pin_save")) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun AddPartnerDialog(onDismiss: () -> Unit, onAdd: (String, String) -> Unit) {
    var name by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    val valid = name.isNotBlank() && email.matches(Regex("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$"))
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add accountability partner") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it.take(60) }, label = { Text("Name") }, singleLine = true, modifier = Modifier.testTag("partner_name"))
                OutlinedTextField(email, { email = it.trim().take(120) }, label = { Text("Email") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email), modifier = Modifier.testTag("partner_email"))
                Text("A one-time approval code is generated for them. Everything stays on this device.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { Button(onClick = { onAdd(name, email) }, enabled = valid, modifier = Modifier.testTag("partner_save")) { Text("Create code") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Small white widget with a big value, like the stat tiles of the reference. */
@Composable
private fun StatTile(title: String, value: String, caption: String, modifier: Modifier = Modifier, highlight: Boolean = false) {
    val w = LocalWidgetColors.current
    Surface(shape = MaterialTheme.shapes.large, color = w.tile, modifier = modifier) {
        Column(Modifier.padding(14.dp)) {
            Text(title, style = MaterialTheme.typography.labelMedium, color = w.muted, maxLines = 1)
            Text(value, style = MaterialTheme.typography.headlineMedium, color = if (highlight) w.accent else w.onTile)
            Text(caption, style = MaterialTheme.typography.labelSmall, color = w.muted, maxLines = 1)
        }
    }
}
