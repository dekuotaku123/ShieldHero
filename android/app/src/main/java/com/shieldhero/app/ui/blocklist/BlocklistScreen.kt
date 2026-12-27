package com.shieldhero.app.ui.blocklist

import androidx.compose.ui.text.style.TextAlign

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.SwitchDefaults
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import com.shieldhero.app.ui.theme.LocalPastels
import com.shieldhero.app.ui.theme.TaskCards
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
import com.shieldhero.app.domain.Undo
import com.shieldhero.app.domain.UndoWindow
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

/** [LIMITS] ("Scroll limit"): apps usable for a set time each day; [APPS] holds apps that are always blocked. */
enum class BlockTab(val label: String) { APPS("Apps"), LIMITS("Scroll limit"), WEBSITES("Websites"), KEYWORDS("Keywords"), FEEDS("Feeds") }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BlocklistScreen(initialProfileId: Long, onPickApps: (profileId: Long, limits: Boolean) -> Unit) {
    val c = LocalContainer.current
    val vm: BlocklistViewModel = viewModel(key = "blocklist") { BlocklistViewModel(c, initialProfileId) }
    LaunchedEffect(initialProfileId) { vm.profileId.value = initialProfileId }
    val rules by vm.rules.collectAsStateWithLifecycle()
    // Today's use of every app with a daily limit (ShieldHero's own count, which survives reinstalls).
    val limitedApps = rules.filter { it.type == RuleType.APP && it.quotaMinutes > 0 }.map { it.value }.distinct()
    val chatsFree = vm.settings.collectAsStateWithLifecycle().value?.messagesFreeLimits ?: emptySet()
    // Shared allowance: every version of the app plus its website (and only feed time when chats are free).
    val usedToday by androidx.compose.runtime.produceState(emptyMap<String, Int>(), limitedApps, chatsFree) {
        while (true) {
            value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { limitedApps.associateWith { c.usage.limitMinutesToday(it, it in chatsFree) } }
            kotlinx.coroutines.delay(30_000)
        }
    }
    val profiles by vm.profiles.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val profileId by vm.profileId.collectAsStateWithLifecycle()
    val sharedState by c.sharedLists.state.collectAsStateWithLifecycle()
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
    // A rule added (or switched on) in the last 10 minutes can be removed (or switched off) without the unlock.
    fun deleteRule(r: RuleEntity) = if (isAllow(r)) vm.delete(r) else gate.protect("Remove ${r.label ?: r.value}", Undo(createdAt = r.createdAt)) { vm.delete(r) }
    fun toggleRule(r: RuleEntity, enabled: Boolean) {
        val weakening = if (isAllow(r)) enabled else !enabled
        val key = if (isAllow(r)) "allowoff:${r.id}" else "enable:${r.id}"
        if (!weakening) gate.strengthen(key) { vm.setEnabled(r, enabled) }
        else gate.protect("${if (enabled) "Enable" else "Disable"} ${r.label ?: r.value}", Undo(listOf(key), r.createdAt)) { vm.setEnabled(r, enabled) }
    }
    // Ticks so "undo for N min" hints count down and disappear.
    val now by androidx.compose.runtime.produceState(System.currentTimeMillis()) {
        while (true) { kotlinx.coroutines.delay(30_000); value = System.currentTimeMillis() }
    }

    fun countFor(t: BlockTab) = when (t) {
        BlockTab.APPS -> inProfile.count { it.type == RuleType.APP && it.quotaMinutes == 0 }
        BlockTab.LIMITS -> inProfile.count { it.type == RuleType.APP && it.quotaMinutes > 0 }
        BlockTab.WEBSITES -> inProfile.count { it.type == RuleType.DOMAIN }
        BlockTab.KEYWORDS -> inProfile.count { it.type == RuleType.KEYWORD }
        BlockTab.FEEDS -> settings?.enabledFeeds?.size ?: 0
    }

    // Ink accent (black in light mode, white in dark) for switches and icons on this screen.
    val baseScheme = MaterialTheme.colorScheme
    MaterialTheme(colorScheme = baseScheme.copy(primary = baseScheme.inverseSurface, onPrimary = baseScheme.inverseOnSurface)) {
    // Tablets / wide windows: everything on this screen is centred.
    val wide = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp >= com.shieldhero.app.ui.navigation.WIDE_LAYOUT_MIN.value
    val rowArrangement = if (wide) Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally) else Arrangement.spacedBy(8.dp)
    Column(Modifier.fillMaxSize().statusBarsPadding().testTag("screen_blocklist")) {
        // Fixed header: "add" pill on the left (like "Create new task"), rule count bubble on the right.
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = if (wide) Arrangement.Center else Arrangement.Start,
        ) {
            Surface(
                onClick = { if (tab == BlockTab.APPS || tab == BlockTab.LIMITS) onPickApps(profileId, tab == BlockTab.LIMITS) else showAdd = true },
                shape = CircleShape, color = MaterialTheme.colorScheme.inverseSurface,
                modifier = Modifier.testTag("add_fab"),
            ) {
                Row(Modifier.padding(start = 6.dp, end = 18.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(30.dp).clip(CircleShape).background(TaskCards.Yellow), contentAlignment = Alignment.Center) {
                        Icon(Icons.Rounded.Add, null, tint = TaskCards.Ink, modifier = Modifier.size(18.dp))
                    }
                    Spacer(Modifier.width(10.dp))
                    Text(
                        if (tab == BlockTab.APPS || tab == BlockTab.LIMITS) "Choose apps" else "Add new rule",
                        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.inverseOnSurface,
                    )
                }
            }
            if (!wide) {
                Spacer(Modifier.weight(1f))
                Box(
                    Modifier.size(44.dp).clip(CircleShape).background(LocalPastels.current.card),
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Rounded.Block, null, tint = MaterialTheme.colorScheme.onSurface) }
            }
        }
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                if (wide) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("Manage your blocklist", style = MaterialTheme.typography.headlineLarge, textAlign = TextAlign.Center)
                        Text("${inProfile.size} rules", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp), verticalAlignment = Alignment.Bottom) {
                        Text("Manage your\nblocklist", style = MaterialTheme.typography.headlineLarge, modifier = Modifier.weight(1f))
                        Text("${inProfile.size} rules", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            item {
                // Capsule tabs, like the date strip in the reference; the selected one is yellow.
                LazyRow(Modifier.fillMaxWidth(), horizontalArrangement = rowArrangement) {
                    items(BlockTab.entries.toList(), key = { it.name }) { t ->
                        val sel = tab == t
                        Surface(
                            onClick = { tab = t }, shape = CircleShape,
                            color = if (sel) TaskCards.Yellow else Color.Transparent,
                            border = if (sel) null else BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.18f)),
                            modifier = Modifier.testTag("blocklist_tab_${t.name}"),
                        ) {
                            Column(Modifier.padding(horizontal = 18.dp, vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(
                                    t.label, style = MaterialTheme.typography.labelLarge,
                                    color = if (sel) TaskCards.Ink else MaterialTheme.colorScheme.onSurface,
                                    fontWeight = if (sel) FontWeight.Bold else FontWeight.Medium,
                                )
                                Text(
                                    "${countFor(t)}", style = MaterialTheme.typography.labelSmall,
                                    color = if (sel) TaskCards.Ink.copy(alpha = 0.7f) else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
            item {
                LazyRow(Modifier.fillMaxWidth(), horizontalArrangement = rowArrangement) {
                    item { ProfileCapsule("Always on", profileId == GLOBAL_PROFILE_ID) { vm.profileId.value = GLOBAL_PROFILE_ID } }
                    items(profiles, key = { it.id }) { p -> ProfileCapsule(p.name, profileId == p.id) { vm.profileId.value = p.id } }
                }
            }
            item {
                OutlinedTextField(
                    value = query, onValueChange = { query = it }, singleLine = true,
                    leadingIcon = { Icon(Icons.Rounded.Search, null) }, placeholder = { Text("Search ${tab.label.lowercase()}") },
                    modifier = Modifier.fillMaxWidth().testTag("search_field"), shape = CircleShape,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = LocalPastels.current.card, unfocusedContainerColor = LocalPastels.current.card,
                        unfocusedBorderColor = Color.Transparent, focusedBorderColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f),
                    ),
                )
            }
            when (tab) {
                BlockTab.APPS -> {
                    appsSection(
                        inProfile.filter { it.type == RuleType.APP && it.quotaMinutes == 0 && matches(it) }, limits = false,
                        c.installedApps, usedToday, chatsFree, now, settings?.legacyLimitGraceUntil ?: 0L, ::toggleRule, ::deleteRule, onQuota = { quotaRule = it }, onBlockFully = {},
                    )
                }
                BlockTab.LIMITS -> {
                    item {
                        Text(
                            "These apps open normally until today's time is used up, then they are blocked until midnight. " +
                                "Lowering a limit or blocking an app fully works at once; raising a limit or removing an app needs an unlock.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 4.dp).testTag("limits_hint"),
                        )
                    }
                    appsSection(
                        inProfile.filter { it.type == RuleType.APP && it.quotaMinutes > 0 && matches(it) }, limits = true,
                        c.installedApps, usedToday, chatsFree, now, settings?.legacyLimitGraceUntil ?: 0L, ::toggleRule, ::deleteRule, onQuota = { quotaRule = it },
                        onBlockFully = { r -> gate.strengthen("quota:${r.id}" to "${r.quotaMinutes}") { vm.setQuota(r, 0) } }, // stronger: no unlock, undoable
                    )
                }
                BlockTab.WEBSITES -> {
                    item { BlockAllowSwitch(showAllowlist, "filter_blocked", "filter_allow") { showAllowlist = it } }
                    val type = if (showAllowlist) RuleType.ALLOW_DOMAIN else RuleType.DOMAIN
                    ruleList(inProfile.filter { it.type == type && matches(it) }, Icons.Rounded.Language, if (showAllowlist) "Allowlist is empty" else "No blocked websites yet", ::toggleRule, ::deleteRule, now)
                    if (!showAllowlist && profileId == GLOBAL_PROFILE_ID) {
                        sharedBlockedSection(sharedState.blocked.filter { query.isBlank() || it.contains(query, true) }, c.sharedLists)
                    }
                    if (!showAllowlist) {
                        item { SectionHeader("Built-in categories") }
                        item {
                            BentoCard(Modifier.fillMaxWidth()) {
                                BuiltInLists.categories.forEach { cat ->
                                    val on = settings?.enabledCategories?.contains(cat.id) == true
                                    SwitchRow(
                                        title = cat.title, subtitle = "${cat.description} · ${cat.domains.size} sites", checked = on,
                                        onCheckedChange = { v -> if (v) gate.strengthen("cat:${cat.id}") { vm.setCategory(cat.id, true) } else gate.protect("Disable ${cat.title}", Undo("cat:${cat.id}")) { vm.setCategory(cat.id, false) } },
                                        tag = "category_${cat.id}",
                                    )
                                }
                            }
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
                    item { BlockAllowSwitch(showAllowlist, "kw_filter_blocked", "kw_filter_allow") { showAllowlist = it } }
                    if (showAllowlist) {
                        item {
                            Text(
                                "Allowlisted words never block, even built-in ones. A phrase here also protects text that contains it.",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 4.dp),
                            )
                        }
                        ruleList(inProfile.filter { it.type == RuleType.ALLOW_KEYWORD && matches(it) }, Icons.Rounded.TextFields, "No allowlisted words", ::toggleRule, ::deleteRule, now)
                    } else {
                        ruleList(inProfile.filter { it.type == RuleType.KEYWORD && matches(it) }, Icons.Rounded.TextFields, "No keywords yet", ::toggleRule, ::deleteRule, now)
                    }
                }
                BlockTab.FEEDS -> {
                    item { SectionHeader("Short-video feeds") }
                    item {
                        BentoCard(Modifier.fillMaxWidth()) {
                            BuiltInFeeds.all.forEach { feed ->
                                val on = settings?.enabledFeeds?.contains(feed.id) == true
                                SwitchRow(
                                    title = feed.title, subtitle = feed.packageName, checked = on, icon = Icons.Rounded.VideoLibrary,
                                    onCheckedChange = { v -> if (v) gate.strengthen("feed:${feed.id}") { vm.setFeed(feed.id, true) } else gate.protect("Allow ${feed.title}", Undo("feed:${feed.id}")) { vm.setFeed(feed.id, false) } },
                                    tag = "feed_${feed.id}",
                                )
                            }
                        }
                    }
                    item { SectionHeader("Custom view-id rules") }
                    ruleList(inProfile.filter { it.type == RuleType.FEED_CUSTOM && matches(it) }, Icons.Rounded.VideoLibrary, "Add a package + view id to block any in-app feed", ::toggleRule, ::deleteRule, now)
                }
            }
        }
    }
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
        val name = rule.label ?: rule.value
        val wasFree = rule.value in chatsFree
        LimitDialog(
            name, rule.quotaMinutes, moving = rule.quotaMinutes == 0, packageName = rule.value, chatsFree = wasFree,
            onDismiss = { quotaRule = null },
        ) { minutes, free ->
            quotaRule = null
            // Any time at all for an always-blocked app, more time, or freeing chats weakens protection.
            val moreTime = rule.quotaMinutes == 0 || minutes > rule.quotaMinutes
            val freesChats = free && !wasFree
            val label = if (rule.quotaMinutes == 0) "Move $name to Scroll limit" else "Loosen the limit for $name"
            val apply = { vm.setMessagesFree(rule.value, free); vm.setQuota(rule, minutes) }
            // Undo without the unlock: back to a limit set in the last 10 minutes (or giving time to an app
            // just added to the blocklist), or freeing chats again right after counting them.
            // A block made before Scroll limit existed may become a limit of up to an hour, once (see UndoWindow).
            val legacy = if (rule.quotaMinutes == 0) minutes else 0
            val undo = when {
                moreTime && freesChats -> Undo(createdAt = rule.createdAt, legacyMinutes = legacy)
                moreTime -> Undo(listOf("quota:${rule.id}"), rule.createdAt, legacy) { old -> minutes <= (old.toIntOrNull() ?: 0) }
                else -> Undo("chats:${rule.value}")
            }
            if (moreTime || freesChats) gate.protect(label, undo) { apply() }
            else {
                val notes = buildList {
                    if (minutes < rule.quotaMinutes) add("quota:${rule.id}" to "${rule.quotaMinutes}")
                    if (wasFree && !free) add("chats:${rule.value}" to "")
                }
                gate.strengthen(*notes.toTypedArray()) { apply() }
            }
        }
    }
}

private fun LazyListScope.appsSection(
    rules: List<RuleEntity>,
    limits: Boolean,
    repo: com.shieldhero.app.services.InstalledAppsRepository,
    usedToday: Map<String, Int>,
    chatsFree: Set<String>,
    now: Long,
    legacyUntil: Long,
    onToggle: (RuleEntity, Boolean) -> Unit,
    onDelete: (RuleEntity) -> Unit,
    onQuota: (RuleEntity) -> Unit,
    onBlockFully: (RuleEntity) -> Unit,
) {
    if (rules.isEmpty()) {
        item {
            if (limits) EmptyState(Icons.Rounded.Timer, "No scroll limits", "Tap \"Choose apps\" to give an app like Instagram a daily time allowance.")
            else EmptyState(Icons.Rounded.Apps, "No blocked apps", "Tap \"Choose apps\" to block apps. For a daily time allowance, use the Scroll limit tab.")
        }
        return
    }
    itemsIndexed(rules, key = { _, r -> r.id }) { i, r ->
        // Big task-style card: title + black round button, a meta line, then a light pill with the controls.
        Surface(shape = RoundedCornerShape(28.dp), color = TaskCards.at(i), modifier = Modifier.fillMaxWidth().testTag("rule_row_${r.value}")) {
            Column(Modifier.padding(18.dp)) {
                Row(verticalAlignment = Alignment.Top) {
                    Text(
                        r.label ?: r.value, style = MaterialTheme.typography.headlineSmall, color = TaskCards.Ink,
                        maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(end = 8.dp),
                    )
                    InkCircleButton(Icons.Rounded.Delete, "Delete", Modifier.testTag("rule_delete_${r.value}")) { onDelete(r) }
                }
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Timer, null, tint = TaskCards.Ink, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        if (r.quotaMinutes > 0) {
                            val used = usedToday[r.value]
                            if (used == null) "${minutesLabel(r.quotaMinutes)} a day"
                            else if (used >= r.quotaMinutes) "Time's up: ${minutesLabel(r.quotaMinutes)} used today · resets at midnight"
                            else "${minutesLabel(used)} of ${minutesLabel(r.quotaMinutes)} used today · resets at midnight"
                        } else "Always blocked",
                        style = MaterialTheme.typography.labelLarge, color = TaskCards.Ink,
                    )
                }
                legacyHint(r, legacyUntil, now)?.let { hint ->
                    Text(hint, style = MaterialTheme.typography.labelSmall, color = TaskCards.Ink, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 4.dp).testTag("rule_legacy_${r.value}"))
                }
                undoHint(r, now)?.let { hint ->
                    Text(hint, style = MaterialTheme.typography.labelSmall, color = TaskCards.Ink.copy(alpha = 0.7f), modifier = Modifier.padding(top = 4.dp).testTag("rule_undo_${r.value}"))
                }
                coverageNote(r.value, r.quotaMinutes > 0 && r.value in chatsFree)?.let { note ->
                    Text(note, style = MaterialTheme.typography.labelSmall, color = TaskCards.Ink.copy(alpha = 0.7f), modifier = Modifier.padding(top = 4.dp).testTag("rule_coverage_${r.value}"))
                }
                Spacer(Modifier.height(14.dp))
                ControlPill {
                    AppIcon(r.value, repo, size = 32.dp)
                    Spacer(Modifier.width(10.dp))
                    Text(
                        when {
                            !r.enabled -> "Paused"
                            limits -> "Limited"
                            else -> "Blocking"
                        },
                        style = MaterialTheme.typography.labelLarge, color = TaskCards.Ink, modifier = Modifier.weight(1f),
                    )
                    if (limits) {
                        CardPill("Block fully", TaskCards.at(i), Modifier.testTag("rule_block_fully_${r.value}")) { onBlockFully(r) }
                        Spacer(Modifier.width(6.dp))
                        CardPill("Change", TaskCards.at(i), Modifier.testTag("rule_limit_${r.value}")) { onQuota(r) }
                    } else {
                        CardPill("Give time", TaskCards.at(i), Modifier.testTag("rule_limit_${r.value}")) { onQuota(r) }
                    }
                    Spacer(Modifier.width(6.dp))
                    InkSwitch(r.enabled, { onToggle(r, it) }, Modifier.testTag("rule_toggle_${r.value}"))
                }
            }
        }
    }
}

@Composable
private fun CardPill(text: String, color: Color, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = CircleShape, color = color.copy(alpha = 0.55f), modifier = modifier) {
        Text(text, style = MaterialTheme.typography.labelMedium, color = TaskCards.Ink, modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
    }
}

/** For a block made before Scroll limit existed, during the one-time window after updating. */
internal fun legacyHint(r: RuleEntity, graceUntil: Long, now: Long): String? {
    if (r.quotaMinutes != 0 || !UndoWindow.legacyLimitAllowed(r.createdAt, UndoWindow.LEGACY_MAX_MINUTES, graceUntil, now)) return null
    val left = ((graceUntil - now) / 3_600_000L).coerceAtLeast(0)
    val time = if (left >= 1) "$left more hours" else "less than an hour"
    return "Blocked before time limits existed: tap \"Give time\" to set up to ${UndoWindow.LEGACY_MAX_MINUTES} min a day without unlocking ($time)"
}

/** "Just added: you can remove it without unlocking for 8 more min" while the undo window is open. */
internal fun undoHint(r: RuleEntity, now: Long): String? {
    val left = UndoWindow.minutesLeft(r.createdAt, now)
    return if (left > 0) "Just added: remove it without unlocking for $left more min" else null
}

/** What a rule on [pkg] also covers: "Also covers instagram.com and other Instagram apps. Chats don't count." */
internal fun coverageNote(pkg: String, chatsFree: Boolean): String? {
    val f = com.shieldhero.app.domain.AppFamilies.forPackage(pkg) ?: return null
    val site = f.domains.firstOrNull()
    return buildString {
        append("Also covers ")
        if (site != null) append("$site and ")
        append("other ${f.title} apps")
        if (chatsFree) append(". Chats don't count")
    }
}

internal fun minutesLabel(minutes: Int): String = when {
    minutes <= 0 -> "0 min"
    minutes % 60 == 0 -> if (minutes == 60) "1 hour" else "${minutes / 60} hours"
    minutes > 60 -> "${minutes / 60} h ${minutes % 60} min"
    else -> "$minutes min"
}

private fun LazyListScope.ruleList(
    rules: List<RuleEntity>,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    empty: String,
    onToggle: (RuleEntity, Boolean) -> Unit,
    onDelete: (RuleEntity) -> Unit,
    now: Long = 0L,
) {
    if (rules.isEmpty()) {
        item { EmptyState(icon, empty, "Use the Add button to create rules. There's no limit on how many.") }
        return
    }
    itemsIndexed(rules, key = { _, r -> r.id }) { i, r ->
        // Compact task card (lists can be long): title on the left, a light pill with the switch, black delete button.
        Surface(shape = RoundedCornerShape(24.dp), color = TaskCards.at(i), modifier = Modifier.fillMaxWidth().testTag("rule_row_${r.value}")) {
            Row(Modifier.padding(start = 18.dp, end = 10.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        if (r.type == RuleType.FEED_CUSTOM) r.value.replace("|", " · ") else r.value,
                        style = MaterialTheme.typography.titleMedium, color = TaskCards.Ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(icon, null, tint = TaskCards.Ink.copy(alpha = 0.7f), modifier = Modifier.size(13.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(
                            when (r.type) {
                                RuleType.KEYWORD -> r.keywordMode.label
                                RuleType.ALLOW_KEYWORD, RuleType.ALLOW_DOMAIN -> "Allowed"
                                RuleType.FEED_CUSTOM -> "Feed rule"
                                else -> "Incl. subdomains"
                            },
                            style = MaterialTheme.typography.labelSmall, color = TaskCards.Ink.copy(alpha = 0.7f),
                        )
                    }
                    // Allowlist entries can always be removed, so the hint is only for blocking rules.
                    if (r.type != RuleType.ALLOW_DOMAIN && r.type != RuleType.ALLOW_KEYWORD) undoHint(r, now)?.let { hint ->
                        Text(hint, style = MaterialTheme.typography.labelSmall, color = TaskCards.Ink.copy(alpha = 0.7f), maxLines = 2, modifier = Modifier.testTag("rule_undo_${r.value}"))
                    }
                }
                Surface(shape = CircleShape, color = Color.White.copy(alpha = 0.72f)) {
                    Box(Modifier.padding(horizontal = 6.dp, vertical = 2.dp)) {
                        InkSwitch(r.enabled, { onToggle(r, it) }, Modifier.testTag("rule_toggle_${r.value}"))
                    }
                }
                Spacer(Modifier.width(8.dp))
                InkCircleButton(Icons.Rounded.Delete, "Delete", Modifier.testTag("rule_delete_${r.value}")) { onDelete(r) }
            }
        }
    }
}

/**
 * Sites from the shared GitHub blocklist: read-only here (no switch, no delete). Removing a line on
 * GitHub removes the site at the next check.
 */
private fun LazyListScope.sharedBlockedSection(sites: List<String>, repo: com.shieldhero.app.services.lists.SharedListsRepository) {
    item { SectionHeader("From your shared list (GitHub)") }
    item { BentoCard(Modifier.fillMaxWidth()) { com.shieldhero.app.ui.common.SharedListsRow(repo) } }
    itemsIndexed(sites, key = { _, s -> "shared:$s" }) { i, site ->
        Surface(shape = RoundedCornerShape(24.dp), color = TaskCards.at(i).copy(alpha = 0.55f), modifier = Modifier.fillMaxWidth().testTag("shared_row_$site")) {
            Row(Modifier.padding(horizontal = 18.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(site, style = MaterialTheme.typography.titleMedium, color = TaskCards.Ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Language, null, tint = TaskCards.Ink.copy(alpha = 0.7f), modifier = Modifier.size(13.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(
                            "From your shared list (GitHub) · incl. subdomains · remove it on GitHub",
                            style = MaterialTheme.typography.labelSmall, color = TaskCards.Ink.copy(alpha = 0.7f),
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

/** Light pill row placed on a coloured card (the "avatars + Medium" pill of the reference). */
@Composable
private fun ControlPill(content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
    Surface(shape = CircleShape, color = Color.White.copy(alpha = 0.72f), modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = 8.dp, end = 8.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically, content = content)
    }
}

/** Black round icon button (the "share" button of the reference). */
@Composable
private fun InkCircleButton(icon: androidx.compose.ui.graphics.vector.ImageVector, description: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = CircleShape, color = TaskCards.Ink, modifier = modifier.size(42.dp)) {
        Box(contentAlignment = Alignment.Center) { Icon(icon, description, tint = Color.White, modifier = Modifier.size(20.dp)) }
    }
}

/** Switch drawn in ink so it reads on the coloured cards in both light and dark mode. */
@Composable
private fun InkSwitch(checked: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    Switch(
        checked, onChange, modifier = modifier,
        colors = SwitchDefaults.colors(
            checkedTrackColor = TaskCards.Ink, checkedThumbColor = Color.White, checkedBorderColor = TaskCards.Ink,
            uncheckedTrackColor = Color.White, uncheckedThumbColor = TaskCards.Ink.copy(alpha = 0.55f), uncheckedBorderColor = TaskCards.Ink.copy(alpha = 0.55f),
        ),
    )
}

@Composable
private fun ProfileCapsule(label: String, selected: Boolean, onClick: () -> Unit) {
    Surface(
        onClick = onClick, shape = CircleShape,
        color = if (selected) MaterialTheme.colorScheme.inverseSurface else LocalPastels.current.card,
    ) {
        Text(
            label, style = MaterialTheme.typography.labelLarge,
            color = if (selected) MaterialTheme.colorScheme.inverseOnSurface else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
    }
}

/** Two-way "Blocked / Allowlist" switch drawn as a pill with an ink thumb. */
@Composable
private fun BlockAllowSwitch(allow: Boolean, blockedTag: String, allowTag: String, onChange: (Boolean) -> Unit) {
    Surface(shape = CircleShape, color = LocalPastels.current.card) {
        Row(Modifier.padding(4.dp)) {
            listOf(false to "Blocked", true to "Allowlist").forEach { (value, label) ->
                val sel = allow == value
                Surface(
                    onClick = { onChange(value) }, shape = CircleShape,
                    color = if (sel) MaterialTheme.colorScheme.inverseSurface else Color.Transparent,
                    modifier = Modifier.testTag(if (value) allowTag else blockedTag),
                ) {
                    Text(
                        label, style = MaterialTheme.typography.labelLarge,
                        color = if (sel) MaterialTheme.colorScheme.inverseOnSurface else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp),
                    )
                }
            }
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
                        BlockTab.WEBSITES, BlockTab.APPS, BlockTab.LIMITS -> {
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
                        BlockTab.WEBSITES, BlockTab.APPS, BlockTab.LIMITS -> onAddDomains(text, allow)
                        BlockTab.KEYWORDS -> scope.launch { error = if (allow) onAllowKeywords(text) else onAddKeyword(text, mode) }
                        BlockTab.FEEDS -> scope.launch { error = onAddFeed(text, text2) }
                    }
                },
                enabled = text.isNotBlank(), modifier = Modifier.fillMaxWidth().testTag("add_confirm"),
            ) { Text("Add") }
        }
    }
}

/**
 * Daily time allowance for an app (Scroll limit). [current] 0 = the app is on the blocklist now
 * ([moving]: it is being given time for the first time).
 */
@Composable
internal fun LimitDialog(
    appName: String,
    current: Int,
    moving: Boolean,
    packageName: String,
    chatsFree: Boolean,
    onDismiss: () -> Unit,
    onSave: (minutes: Int, chatsFree: Boolean) -> Unit,
) {
    var minutes by remember { mutableFloatStateOf((if (current > 0) current else 30).toFloat()) }
    val family = remember(packageName) { com.shieldhero.app.domain.AppFamilies.forPackage(packageName) }
    // New limits on apps whose chats can be told apart start with chats free (the point is the feed).
    var free by remember { mutableStateOf(if (current > 0) chatsFree else family?.messagesCanBeFree == true) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (moving) "Scroll limit for $appName" else "Daily limit for $appName") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${minutesLabel(minutes.toInt())} a day", style = MaterialTheme.typography.titleMedium, modifier = Modifier.testTag("limit_value"))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(listOf(15, 30, 45, 60, 90, 120)) { m ->
                        FilterChip(minutes.toInt() == m, { minutes = m.toFloat() }, { Text(minutesLabel(m)) }, modifier = Modifier.testTag("limit_chip_$m"))
                    }
                }
                Slider(value = minutes, onValueChange = { minutes = ((it / 5).toInt() * 5).coerceAtLeast(5).toFloat() }, valueRange = 5f..240f)
                if (family?.messagesCanBeFree == true) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable { free = !free }.testTag("limit_chats_free")) {
                        androidx.compose.material3.Checkbox(checked = free, onCheckedChange = { free = it })
                        Column {
                            Text("Chats don't count", style = MaterialTheme.typography.bodyMedium)
                            Text("Only feed and reels time uses the limit. When it runs out, chats stay open.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                Text(
                    buildString {
                        append("Once the time is used up, the app is blocked until midnight. ")
                        if (family != null) append("The limit is shared with ${family.domains.firstOrNull() ?: "its website"} and other ${family.title} apps. ")
                        if (moving) append("It leaves the blocklist and moves to the Scroll limit tab. ")
                        append("Usage access is needed.")
                    },
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = { Button(onClick = { onSave(minutes.toInt(), free && family?.messagesCanBeFree == true) }, modifier = Modifier.testTag("limit_save")) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
