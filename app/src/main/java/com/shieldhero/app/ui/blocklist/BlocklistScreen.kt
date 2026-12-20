package com.shieldhero.app.ui.blocklist

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.shieldhero.app.data.db.RuleEntity
import com.shieldhero.app.domain.BuiltInFeeds
import com.shieldhero.app.domain.BuiltInLists
import com.shieldhero.app.domain.model.GLOBAL_PROFILE_ID
import com.shieldhero.app.domain.model.KeywordMode
import com.shieldhero.app.domain.model.RuleType
import com.shieldhero.app.ui.common.AppIcon
import com.shieldhero.app.ui.common.BentoCard
import com.shieldhero.app.ui.common.EmptyState
import com.shieldhero.app.ui.common.LocalUnlockGate
import com.shieldhero.app.ui.common.SectionHeader
import com.shieldhero.app.ui.common.SwitchRow
import com.shieldhero.app.ui.navigation.LocalContainer
import com.shieldhero.app.ui.navigation.LocalSnackbar
import kotlinx.coroutines.launch

enum class BlockTab(val label: String) { APPS("Apps"), WEBSITES("Websites"), KEYWORDS("Keywords"), FEEDS("Feeds") }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BlocklistScreen(initialProfileId: Long, onPickApps: (Long) -> Unit) {
    val c = LocalContainer.current
    val vm: BlocklistViewModel = viewModel(key = "blocklist") { BlocklistViewModel(c, initialProfileId) }
    LaunchedEffect(initialProfileId) { vm.profileId.value = initialProfileId }
    val rules by vm.rules.collectAsStateWithLifecycle()
    val profiles by vm.profiles.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val profileId by vm.profileId.collectAsStateWithLifecycle()
    val gate = LocalUnlockGate.current
    val snackbar = LocalSnackbar.current
    val scope = rememberCoroutineScope()

    var tab by rememberSaveable { mutableStateOf(BlockTab.APPS) }
    var query by rememberSaveable { mutableStateOf("") }
    var showAllowlist by rememberSaveable { mutableStateOf(false) }
    var showAdd by remember { mutableStateOf(false) }
    var quotaRule by remember { mutableStateOf<RuleEntity?>(null) }

    val inProfile = rules.filter { it.profileId == profileId }
    fun matches(r: RuleEntity) = query.isBlank() || r.value.contains(query, true) || (r.label?.contains(query, true) == true)

    // Allowlist rules weaken protection when *enabled* and strengthen it when removed, so the gate flips.
    fun isAllow(r: RuleEntity) = r.type == RuleType.ALLOW_DOMAIN || r.type == RuleType.ALLOW_KEYWORD
    fun deleteRule(r: RuleEntity) = if (isAllow(r)) vm.delete(r) else gate.protect("Remove ${r.label ?: r.value}") { vm.delete(r) }
    fun toggleRule(r: RuleEntity, enabled: Boolean) {
        val weakening = if (isAllow(r)) enabled else !enabled
        if (!weakening) vm.setEnabled(r, enabled) else gate.protect("${if (enabled) "Enable" else "Disable"} ${r.label ?: r.value}") { vm.setEnabled(r, enabled) }
    }
    var showBuiltInWords by rememberSaveable { mutableStateOf(false) }

    Box(Modifier.fillMaxSize().statusBarsPadding().testTag("screen_blocklist")) {
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item { Text("Blocklist", style = MaterialTheme.typography.headlineLarge, modifier = Modifier.padding(4.dp)) }
            item {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    BlockTab.entries.forEachIndexed { i, t ->
                        SegmentedButton(
                            selected = tab == t, onClick = { tab = t },
                            shape = SegmentedButtonDefaults.itemShape(i, BlockTab.entries.size),
                            modifier = Modifier.testTag("blocklist_tab_${t.name}"),
                        ) { Text(t.label, maxLines = 1) }
                    }
                }
            }
            item {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        FilterChip(selected = profileId == GLOBAL_PROFILE_ID, onClick = { vm.profileId.value = GLOBAL_PROFILE_ID }, label = { Text("Always on") })
                    }
                    items(profiles, key = { it.id }) { p ->
                        FilterChip(selected = profileId == p.id, onClick = { vm.profileId.value = p.id }, label = { Text(p.name) })
                    }
                }
            }
            item {
                OutlinedTextField(
                    value = query, onValueChange = { query = it }, singleLine = true,
                    leadingIcon = { Icon(Icons.Rounded.Search, null) }, placeholder = { Text("Search ${tab.label.lowercase()}") },
                    modifier = Modifier.fillMaxWidth().testTag("search_field"), shape = MaterialTheme.shapes.extraLarge,
                )
            }
            when (tab) {
                BlockTab.APPS -> {
                    appsSection(inProfile.filter { it.type == RuleType.APP && matches(it) }, c.installedApps, ::toggleRule, ::deleteRule) { quotaRule = it }
                }
                BlockTab.WEBSITES -> {
                    item {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(selected = !showAllowlist, onClick = { showAllowlist = false }, label = { Text("Blocked") }, modifier = Modifier.testTag("filter_blocked"))
                            FilterChip(selected = showAllowlist, onClick = { showAllowlist = true }, label = { Text("Allowlist") }, modifier = Modifier.testTag("filter_allow"))
                        }
                    }
                    val type = if (showAllowlist) RuleType.ALLOW_DOMAIN else RuleType.DOMAIN
                    ruleList(inProfile.filter { it.type == type && matches(it) }, Icons.Rounded.Language, if (showAllowlist) "Allowlist is empty" else "No blocked websites yet", ::toggleRule, ::deleteRule)
                    if (!showAllowlist) {
                        item { SectionHeader("Built-in categories") }
                        items(BuiltInLists.categories, key = { it.id }) { cat ->
                            val on = settings?.enabledCategories?.contains(cat.id) == true
                            SwitchRow(
                                title = cat.title, subtitle = "${cat.description} · ${cat.domains.size} sites", checked = on,
                                onCheckedChange = { v -> if (v) vm.setCategory(cat.id, true) else gate.protect("Disable ${cat.title}") { vm.setCategory(cat.id, false) } },
                                tag = "category_${cat.id}",
                            )
                        }
                        item {
                            Text(
                                "Page scanning, SafeSearch, browser blocking, Reddit NSFW and Safe apps are in Settings → Web & app protection.",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp).testTag("protection_moved_hint"),
                            )
                        }
                    }
                }
                BlockTab.KEYWORDS -> {
                    item {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(selected = !showAllowlist, onClick = { showAllowlist = false }, label = { Text("Blocked") }, modifier = Modifier.testTag("kw_filter_blocked"))
                            FilterChip(selected = showAllowlist, onClick = { showAllowlist = true }, label = { Text("Allowlist") }, modifier = Modifier.testTag("kw_filter_allow"))
                        }
                    }
                    if (showAllowlist) {
                        item {
                            Text(
                                "Allowlisted words never block, even built-in ones. A phrase here also protects text that contains it.",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        ruleList(inProfile.filter { it.type == RuleType.ALLOW_KEYWORD && matches(it) }, Icons.Rounded.TextFields, "No allowlisted words", ::toggleRule, ::deleteRule)
                    } else {
                        ruleList(inProfile.filter { it.type == RuleType.KEYWORD && matches(it) }, Icons.Rounded.TextFields, "No keywords yet", ::toggleRule, ::deleteRule)
                        val allowedSet = inProfile.filter { it.type == RuleType.ALLOW_KEYWORD && it.enabled }.map { it.value.lowercase() }.toSet()
                        val builtIn = vm.builtInWords(settings?.enabledCategories ?: emptySet()).filter { query.isBlank() || it.contains(query, true) }
                        item {
                            com.shieldhero.app.ui.common.NavRow(
                                title = "Built-in words (${builtIn.size})",
                                subtitle = if (showBuiltInWords) "Tap Allow to stop a built-in word from blocking" else "From your enabled categories. Tap to show",
                                modifier = Modifier.testTag("builtin_words_toggle"),
                                onClick = { showBuiltInWords = !showBuiltInWords },
                            )
                        }
                        if (showBuiltInWords) items(builtIn, key = { "bw_$it" }) { w ->
                            val allowed = w in allowedSet || w.replace(" ", "") in allowedSet.map { it.replace(" ", "") }
                            Row(Modifier.fillMaxWidth().padding(start = 8.dp).testTag("builtin_word_$w"), verticalAlignment = Alignment.CenterVertically) {
                                Text(w, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                                if (allowed) Text("Allowed", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.tertiary)
                                else TextButton(
                                    onClick = { gate.protect("Allow \"$w\"") { scope.launch { vm.allowKeywords(w) } } },
                                    modifier = Modifier.testTag("allow_word_$w"),
                                ) { Text("Allow") }
                            }
                        }
                    }
                }
                BlockTab.FEEDS -> {
                    item { SectionHeader("Short-video feeds") }
                    items(BuiltInFeeds.all, key = { it.id }) { feed ->
                        val on = settings?.enabledFeeds?.contains(feed.id) == true
                        SwitchRow(
                            title = feed.title, subtitle = feed.packageName, checked = on, icon = Icons.Rounded.VideoLibrary,
                            onCheckedChange = { v -> if (v) vm.setFeed(feed.id, true) else gate.protect("Allow ${feed.title}") { vm.setFeed(feed.id, false) } },
                            tag = "feed_${feed.id}",
                        )
                    }
                    item { SectionHeader("Custom view-id rules") }
                    ruleList(inProfile.filter { it.type == RuleType.FEED_CUSTOM && matches(it) }, Icons.Rounded.VideoLibrary, "Add a package + view id to block any in-app feed", ::toggleRule, ::deleteRule)
                }
            }
        }
        ExtendedFloatingActionButton(
            onClick = { if (tab == BlockTab.APPS) onPickApps(profileId) else showAdd = true },
            icon = { Icon(Icons.Rounded.Add, null) },
            text = { Text(if (tab == BlockTab.APPS) "Choose apps" else "Add") },
            modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp).testTag("add_fab"),
        )
    }

    if (showAdd) {
        AddRuleSheet(
            tab = tab, allowlist = showAllowlist,
            onDismiss = { showAdd = false },
            onAddDomains = { text, allow ->
                val run = {
                    scope.launch {
                        val r = vm.addDomains(text, allow)
                        snackbar.showSnackbar(buildString {
                            append("Added ${r.added}")
                            if (r.duplicates > 0) append(", ${r.duplicates} already listed")
                            if (r.invalid.isNotEmpty()) append(", ignored: ${r.invalid.take(3).joinToString()}")
                        })
                    }
                    showAdd = false
                }
                // Allowlisting weakens protection, so it is gated by Strict Mode.
                if (allow) gate.protect("Add to allowlist") { run() } else run()
            },
            onAddKeyword = { p, mode -> vm.addKeyword(p, mode).also { if (it == null) showAdd = false } },
            onAllowKeywords = { p ->
                // Allowlisting weakens protection: run it behind the strict-mode gate.
                showAdd = false
                gate.protect("Allowlist words") { scope.launch { vm.allowKeywords(p)?.let { snackbar.showSnackbar(it) } } }
                null
            },
            onAddFeed = { pkg, id -> vm.addCustomFeed(pkg, id).also { if (it == null) showAdd = false } },
        )
    }

    quotaRule?.let { rule ->
        QuotaDialog(rule, onDismiss = { quotaRule = null }) { minutes ->
            quotaRule = null
            val weaker = rule.quotaMinutes == 0 && minutes > 0 || minutes > rule.quotaMinutes && rule.quotaMinutes > 0
            if (weaker) gate.protect("Raise the limit for ${rule.label ?: rule.value}") { vm.setQuota(rule, minutes) } else vm.setQuota(rule, minutes)
        }
    }
}

private fun LazyListScope.appsSection(
    rules: List<RuleEntity>,
    repo: com.shieldhero.app.services.InstalledAppsRepository,
    onToggle: (RuleEntity, Boolean) -> Unit,
    onDelete: (RuleEntity) -> Unit,
    onQuota: (RuleEntity) -> Unit,
) {
    if (rules.isEmpty()) {
        item { EmptyState(Icons.Rounded.Apps, "No blocked apps", "Tap \"Choose apps\" to block apps or give them a daily time limit.") }
        return
    }
    items(rules, key = { it.id }) { r ->
        BentoCard(Modifier.fillMaxWidth().testTag("rule_row_${r.value}")) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AppIcon(r.value, repo)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(r.label ?: r.value, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(if (r.quotaMinutes > 0) "Limit: ${r.quotaMinutes} min/day" else "Always blocked", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconButton(onClick = { onQuota(r) }) { Icon(Icons.Rounded.Timer, "Daily limit") }
                Switch(r.enabled, { onToggle(r, it) }, modifier = Modifier.testTag("rule_toggle_${r.value}"))
                IconButton(onClick = { onDelete(r) }, modifier = Modifier.testTag("rule_delete_${r.value}")) { Icon(Icons.Rounded.Delete, "Delete") }
            }
        }
    }
}

private fun LazyListScope.ruleList(
    rules: List<RuleEntity>,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    empty: String,
    onToggle: (RuleEntity, Boolean) -> Unit,
    onDelete: (RuleEntity) -> Unit,
) {
    if (rules.isEmpty()) {
        item { EmptyState(icon, empty, "Use the Add button to create rules. There's no limit on how many.") }
        return
    }
    items(rules, key = { it.id }) { r ->
        Row(
            Modifier.fillMaxWidth().padding(vertical = 2.dp).testTag("rule_row_${r.value}"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(if (r.type == RuleType.FEED_CUSTOM) r.value.replace("|", " · ") else r.value, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (r.type == RuleType.KEYWORD) Text(r.keywordMode.label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(r.enabled, { onToggle(r, it) }, modifier = Modifier.testTag("rule_toggle_${r.value}"))
            IconButton(onClick = { onDelete(r) }, modifier = Modifier.testTag("rule_delete_${r.value}")) { Icon(Icons.Rounded.Delete, "Delete") }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddRuleSheet(
    tab: BlockTab,
    allowlist: Boolean,
    onDismiss: () -> Unit,
    onAddDomains: (String, Boolean) -> Unit,
    onAddKeyword: suspend (String, KeywordMode) -> String?,
    onAllowKeywords: suspend (String) -> String?,
    onAddFeed: suspend (String, String) -> String?,
) {
    val scope = rememberCoroutineScope()
    var text by remember { mutableStateOf("") }
    var text2 by remember { mutableStateOf("") }
    var mode by remember { mutableStateOf(KeywordMode.WORD) }
    var allow by remember { mutableStateOf(allowlist) }
    var error by remember { mutableStateOf<String?>(null) }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 24.dp).navigationBarsPadding(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            AnimatedContent(tab, label = "sheet") { t ->
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    when (t) {
                        BlockTab.WEBSITES, BlockTab.APPS -> {
                            Text("Add websites", style = MaterialTheme.typography.titleLarge)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilterChip(!allow, { allow = false }, { Text("Block") })
                                FilterChip(allow, { allow = true }, { Text("Allow") })
                            }
                            OutlinedTextField(
                                value = text, onValueChange = { text = it }, minLines = 3,
                                label = { Text("Domains or URLs, one per line") },
                                supportingText = { Text("Subdomains are included. Use .xxx to block a whole TLD.") },
                                modifier = Modifier.fillMaxWidth().testTag("add_input"),
                            )
                        }
                        BlockTab.KEYWORDS -> {
                            Text(if (allow) "Allowlist words" else "Add keyword", style = MaterialTheme.typography.titleLarge)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilterChip(!allow, { allow = false }, { Text("Block") }, modifier = Modifier.testTag("kw_mode_block"))
                                FilterChip(allow, { allow = true }, { Text("Allow") }, modifier = Modifier.testTag("kw_mode_allow"))
                            }
                            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                                KeywordMode.entries.forEachIndexed { i, m ->
                                    SegmentedButton(mode == m, { mode = m }, SegmentedButtonDefaults.itemShape(i, KeywordMode.entries.size)) { Text(m.label) }
                                }
                            }
                            OutlinedTextField(
                                value = text, onValueChange = { text = it; error = null },
                                singleLine = mode == KeywordMode.REGEX, minLines = 1, maxLines = 8,
                                label = { Text(if (mode == KeywordMode.REGEX) "Regular expression" else "Keywords or names, one per line") },
                                isError = error != null,
                                supportingText = { Text(error ?: if (mode == KeywordMode.REGEX) "" else "Paste a whole list to add many at once. Whole word matches names like \"First Last\" exactly.") },
                                modifier = Modifier.fillMaxWidth().testTag("add_input"),
                            )
                        }
                        BlockTab.FEEDS -> {
                            Text("Custom feed rule", style = MaterialTheme.typography.titleLarge)
                            OutlinedTextField(text, { text = it; error = null }, Modifier.fillMaxWidth().testTag("add_input"), label = { Text("App package (e.g. com.example.app)") }, singleLine = true)
                            OutlinedTextField(text2, { text2 = it; error = null }, Modifier.fillMaxWidth().testTag("add_input2"), label = { Text("View id (e.g. reel_viewer)") }, singleLine = true, isError = error != null, supportingText = { error?.let { Text(it) } })
                        }
                    }
                }
            }
            Button(
                onClick = {
                    when (tab) {
                        BlockTab.WEBSITES, BlockTab.APPS -> onAddDomains(text, allow)
                        BlockTab.KEYWORDS -> scope.launch { error = if (allow) onAllowKeywords(text) else onAddKeyword(text, mode) }
                        BlockTab.FEEDS -> scope.launch { error = onAddFeed(text, text2) }
                    }
                },
                enabled = text.isNotBlank(), modifier = Modifier.fillMaxWidth().testTag("add_confirm"),
            ) { Text("Add") }
        }
    }
}

@Composable
private fun QuotaDialog(rule: RuleEntity, onDismiss: () -> Unit, onSave: (Int) -> Unit) {
    var minutes by remember { mutableFloatStateOf(rule.quotaMinutes.toFloat()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Daily limit for ${rule.label ?: rule.value}") },
        text = {
            Column {
                Text(if (minutes < 1f) "Always blocked" else "${minutes.toInt()} minutes per day", style = MaterialTheme.typography.titleMedium)
                Slider(value = minutes, onValueChange = { minutes = (it / 5).toInt() * 5f }, valueRange = 0f..240f)
                Text("Usage access is needed for limits.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { Button(onClick = { onSave(minutes.toInt()) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
