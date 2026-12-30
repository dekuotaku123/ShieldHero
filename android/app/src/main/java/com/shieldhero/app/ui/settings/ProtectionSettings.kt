package com.shieldhero.app.ui.settings

import com.shieldhero.app.domain.Undo
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material.icons.rounded.Web
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.shieldhero.app.data.prefs.AppSettings
import com.shieldhero.app.domain.SafeApps
import com.shieldhero.app.domain.model.ContentSensitivity
import com.shieldhero.app.services.InstalledApp
import com.shieldhero.app.services.InstalledAppsRepository
import com.shieldhero.app.services.PaymentPause
import com.shieldhero.app.ui.blocklist.BlocklistViewModel
import com.shieldhero.app.ui.common.AppIcon
import com.shieldhero.app.ui.common.BentoCard
import com.shieldhero.app.ui.common.Format
import com.shieldhero.app.ui.common.SectionHeader
import com.shieldhero.app.ui.common.StatusPill
import com.shieldhero.app.ui.common.SwitchRow
import com.shieldhero.app.ui.common.UnlockGateController
import com.shieldhero.app.ui.theme.LocalStatusColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * "Web & app protection" block shown at the top of Settings: page-text scanning, SafeSearch,
 * unfilterable-browser blocking (with the installed-browser list), the Reddit NSFW guard and
 * Safe apps. Weakening changes go through the strict-mode unlock gate.
 */
fun LazyListScope.protectionSection(
    s: AppSettings,
    vm: BlocklistViewModel,
    browsers: List<com.shieldhero.app.ui.blocklist.BrowserInfo>,
    repo: InstalledAppsRepository,
    gate: UnlockGateController,
    now: Long,
    onAddSafeApp: () -> Unit,
) {
    item { SectionHeader("Web & app protection", arrow = true) }
    item {
        BentoCard(Modifier.fillMaxWidth().testTag("protection_card")) {
            val adultOn = "adult" in s.enabledCategories
            SwitchRow(
                title = "Scan pages for explicit content",
                subtitle = if (adultOn) "Blocks sites whose text is explicit even if no list knows them. Runs on your device; detected sites are added to your blocklist."
                else "Turn on the Adult content category (Blocklist → Websites) to use this.",
                checked = s.contentScan && adultOn,
                onCheckedChange = { v -> if (v) gate.strengthen("scan") { vm.setContentScan(true) } else gate.protect("Turn off page scanning", Undo("scan")) { vm.setContentScan(false) } },
                icon = Icons.Rounded.Search,
                tag = "content_scan_switch",
            )
            if (s.contentScan) {
                Row(Modifier.padding(start = 8.dp, top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ContentSensitivity.entries.forEach { level ->
                        FilterChip(
                            selected = level == s.contentSensitivity,
                            onClick = {
                                // Making detection less strict weakens protection: gate it.
                                if (level.ordinal >= s.contentSensitivity.ordinal) gate.strengthen("sens" to "${s.contentSensitivity.ordinal}") { vm.setContentSensitivity(level) }
                                else gate.protect("Lower scan sensitivity", Undo("sens") { old -> level.ordinal >= (old.toIntOrNull() ?: Int.MAX_VALUE) }) { vm.setContentSensitivity(level) }
                            },
                            label = { Text(level.label) },
                            modifier = Modifier.testTag("sensitivity_${level.name}"),
                        )
                    }
                }
                Text(
                    s.contentSensitivity.description, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 8.dp),
                )
            }
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 10.dp).testTag("safesearch_locked"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.Lock, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Text("SafeSearch", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        "Locked on for Google, Bing, DuckDuckGo, Yahoo and Brave Search. With the DNS filter on, Google and Bing are forced to safe mode at network level too.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.width(8.dp))
                StatusPill("Always on", LocalStatusColors.current.success)
            }
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            SwitchRow(
                title = "Hide NSFW posts on Reddit",
                subtitle = "In the Reddit app and on reddit.com: keeps Safe Search on and mature content off, scrolls past posts tagged NSFW, closes NSFW posts, videos, search results and 18+ communities, and blocks explicit searches.",
                checked = s.redditNsfwGuard,
                onCheckedChange = { v -> if (v) gate.strengthen("reddit") { vm.setRedditNsfwGuard(true) } else gate.protect("Allow NSFW on Reddit", Undo("reddit")) { vm.setRedditNsfwGuard(false) } },
                icon = Icons.Rounded.VideoLibrary,
                tag = "reddit_nsfw_switch",
            )
        }
    }

    // ---- Browsers ----------------------------------------------------------------------------
    item {
        BentoCard(Modifier.fillMaxWidth().testTag("browsers_card")) {
            SwitchRow(
                title = "Block browsers that can't be filtered",
                subtitle = "A browser ShieldHero can't read would bypass website blocking, so it is blocked like an app. This includes supported browsers whose address bar can't be read.",
                checked = s.blockUnsupportedBrowsers,
                onCheckedChange = { v -> if (v) gate.strengthen("browsers") { vm.setBlockUnsupportedBrowsers(true) } else gate.protect("Allow unfiltered browsers", Undo("browsers")) { vm.setBlockUnsupportedBrowsers(false) } },
                icon = Icons.Rounded.Web,
                tag = "unsupported_browsers_switch",
            )
            if (browsers.isNotEmpty()) {
                Text(
                    "Browsers on this device", style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(start = 8.dp, top = 8.dp, bottom = 4.dp),
                )
            }
            val colors = LocalStatusColors.current
            browsers.forEach { b ->
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp).testTag("browser_${b.packageName}"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AppIcon(b.packageName, repo, 32.dp)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(b.label, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(b.packageName, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    StatusPill(
                        when {
                            b.supported -> "Filtered"
                            s.blockUnsupportedBrowsers -> "Blocked"
                            else -> "Not filtered"
                        },
                        when {
                            b.supported -> colors.success
                            s.blockUnsupportedBrowsers -> colors.warning
                            else -> colors.danger
                        },
                    )
                }
            }
        }
    }

    // ---- Payment apps -------------------------------------------------------------------------
    item { PaymentAppsCard(repo, now) }

    // ---- Safe apps ----------------------------------------------------------------------------
    item {
        BentoCard(Modifier.fillMaxWidth().testTag("safe_apps_card")) {
            Text("Safe apps", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(start = 8.dp))
            Text(
                "Never filtered: no page scanning, feed or DNS filtering. An app you also put on your blocklist or Scroll limit is still blocked or limited. A new safe app only takes effect after a 2-day cooldown, or immediately with an accountability partner's code.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 8.dp, top = 2.dp, bottom = 4.dp),
            )
            val colors = LocalStatusColors.current
            SafeApps.parse(s.safeApps).forEach { e ->
                Row(
                    Modifier.fillMaxWidth().padding(start = 8.dp, top = 4.dp, bottom = 4.dp).testTag("safe_app_row_${e.packageName}"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AppIcon(e.packageName, repo, 32.dp)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(repo.label(e.packageName), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    val active = e.isActive(now)
                    StatusPill(if (active) "Unfiltered" else "In " + Format.duration(e.remainingMs(now)), if (active) colors.warning else colors.focus)
                    IconButton(onClick = { vm.removeSafeApp(e.packageName) }, modifier = Modifier.testTag("safe_remove_${e.packageName}")) {
                        Icon(Icons.Rounded.Delete, "Remove safe app")
                    }
                }
            }
            OutlinedButton(onClick = onAddSafeApp, modifier = Modifier.fillMaxWidth().padding(top = 4.dp).testTag("safe_add")) {
                Icon(Icons.Rounded.Add, null)
                Spacer(Modifier.width(8.dp))
                Text("Add safe app")
            }
        }
    }
}

/** Payment apps ShieldHero makes way for, or the one-time setup that needs. */
@Composable
private fun PaymentAppsCard(repo: InstalledAppsRepository, now: Long) {
    val context = LocalContext.current
    val granted = remember(now) { PaymentPause.hasGrant(context) }
    val ready = remember(now) { PaymentPause.canPause(context) }
    val apps by produceState(emptyList<String>()) { value = withContext(Dispatchers.IO) { PaymentPause.packages(context).sortedBy { repo.label(it).lowercase() } } }
    val colors = LocalStatusColors.current
    BentoCard(Modifier.fillMaxWidth().testTag("payment_apps_card")) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Payment apps", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            StatusPill(if (ready) "Automatic" else "Needs setup", if (ready) colors.success else colors.warning)
        }
        Text(
            when {
                ready -> "UPI and bank apps don't run while an accessibility service is on. ShieldHero switches its own off while one is open, and back on as soon as you leave. If an app still complains, open it from here."
                granted -> "Turn on Usage access for ShieldHero: it shows when you leave a payment app, so protection can come back on."
                else -> "UPI and bank apps don't run while an accessibility service is on. ShieldHero can switch its own off just for them. This needs one command, once, from a computer with USB debugging:"
            },
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 8.dp, top = 2.dp, bottom = 4.dp),
        )
        if (!granted) SelectionContainer {
            Text(PaymentPause.grantCommand(context), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(8.dp).testTag("payment_command"))
        }
        if (ready) apps.forEach { pkg ->
            Row(
                Modifier.fillMaxWidth().clickable { PaymentPause.open(context, pkg) }.padding(8.dp).testTag("payment_open_$pkg"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AppIcon(pkg, repo, 32.dp)
                Spacer(Modifier.width(12.dp))
                Text(repo.label(pkg), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("Open", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

/** App picker + approval (partner code or 2-day cooldown) for a new safe app. */
@Composable
fun SafeAppDialogs(
    show: Boolean,
    onDismiss: () -> Unit,
    s: AppSettings,
    vm: BlocklistViewModel,
    repo: InstalledAppsRepository,
) {
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf<InstalledApp?>(null) }
    if (show) {
        val apps by vm.apps.collectAsStateWithLifecycle()
        val existing = SafeApps.parse(s.safeApps).map { it.packageName }.toSet()
        var q by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("Choose a safe app") },
            text = {
                Column {
                    OutlinedTextField(q, { q = it }, singleLine = true, label = { Text("Search apps") }, modifier = Modifier.fillMaxWidth().testTag("safe_search"))
                    LazyColumn(Modifier.fillMaxWidth().height(360.dp)) {
                        val list = apps.filter {
                            SafeApps.canBeSafe(it.packageName, vm.ownPackage) && it.packageName !in existing &&
                                (q.isBlank() || it.label.contains(q, true) || it.packageName.contains(q, true))
                        }
                        items(list, key = { it.packageName }) { app ->
                            Row(
                                Modifier.fillMaxWidth().clickable { pending = app; onDismiss() }.padding(vertical = 8.dp).testTag("safe_pick_${app.packageName}"),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                AppIcon(app.packageName, repo, 32.dp)
                                Spacer(Modifier.width(12.dp))
                                Text(app.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        )
    }
    pending?.let { app ->
        val hasPartners by vm.hasPartners.collectAsStateWithLifecycle()
        var code by remember { mutableStateOf("") }
        var error by remember { mutableStateOf<String?>(null) }
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text("Make ${app.label} a safe app?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("${app.label} won't be filtered at all. So this isn't an impulse decision, it takes effect after a 2-day cooldown.")
                    if (hasPartners) {
                        Text("Or ask your accountability partner for their code to approve it now.", style = MaterialTheme.typography.bodySmall)
                        OutlinedTextField(
                            code, { code = it.uppercase().take(9); error = null }, singleLine = true, label = { Text("Partner code") },
                            isError = error != null, supportingText = { error?.let { Text(it) } },
                            modifier = Modifier.fillMaxWidth().testTag("safe_partner_code"),
                        )
                    }
                }
            },
            confirmButton = {
                Row {
                    if (hasPartners) {
                        TextButton(
                            onClick = { scope.launch { error = vm.requestSafeApp(app.packageName, code); if (error == null) pending = null } },
                            enabled = code.count { it.isLetterOrDigit() } == 8,
                            modifier = Modifier.testTag("safe_approve"),
                        ) { Text("Approve now") }
                    }
                    Button(
                        onClick = { scope.launch { vm.requestSafeApp(app.packageName, null); pending = null } },
                        modifier = Modifier.testTag("safe_cooldown"),
                    ) { Text("Start 2-day cooldown") }
                }
            },
            dismissButton = { TextButton(onClick = { pending = null }) { Text("Cancel") } },
        )
    }
}

