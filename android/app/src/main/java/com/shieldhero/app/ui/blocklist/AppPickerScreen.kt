package com.shieldhero.app.ui.blocklist

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.shieldhero.app.domain.Undo
import com.shieldhero.app.domain.model.RuleType
import com.shieldhero.app.services.AppCategory
import com.shieldhero.app.ui.common.AppIcon
import com.shieldhero.app.ui.common.LocalUnlockGate
import com.shieldhero.app.ui.navigation.LocalContainer

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppPickerScreen(profileId: Long, limits: Boolean = false, onBack: () -> Unit) {
    val c = LocalContainer.current
    val vm: BlocklistViewModel = viewModel(key = "picker_$profileId") { BlocklistViewModel(c, profileId) }
    val apps by vm.apps.collectAsStateWithLifecycle()
    val rules by vm.rules.collectAsStateWithLifecycle()
    val gate = LocalUnlockGate.current
    var query by rememberSaveable { mutableStateOf("") }
    var category by rememberSaveable { mutableStateOf(AppCategory.ALL) }
    LaunchedEffect(Unit) { vm.loadApps() }

    // Package -> daily limit in minutes (0 = always blocked) for this profile.
    val listed = rules.filter { it.type == RuleType.APP && it.profileId == profileId }.associate { it.value to it.quotaMinutes }
    val blocked = listed.filterValues { it == 0 }.keys
    val limited = listed.filterValues { it > 0 }.keys
    var limitFor by remember { mutableStateOf<com.shieldhero.app.services.InstalledApp?>(null) }
    val shown = apps.filter {
        (category == AppCategory.ALL || it.category == category) &&
            (query.isBlank() || it.label.contains(query, true) || it.packageName.contains(query, true))
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (limits) "Scroll limit · ${limited.size} apps" else "Choose apps · ${blocked.size} blocked") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") } },
                actions = { IconButton(onClick = { vm.loadApps(refresh = true) }) { Icon(Icons.Rounded.Refresh, "Refresh") } },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).testTag("screen_app_picker")) {
            OutlinedTextField(
                value = query, onValueChange = { query = it }, singleLine = true,
                leadingIcon = { Icon(Icons.Rounded.Search, null) }, placeholder = { Text("Search apps") },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp), shape = MaterialTheme.shapes.extraLarge,
            )
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp, 8.dp)) {
                items(AppCategory.entries.filter { it != AppCategory.OTHER }) { cat ->
                    FilterChip(category == cat, { category = cat }, { Text(cat.label) })
                }
            }
            if (apps.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            } else {
                LazyColumn(contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 24.dp)) {
                    items(shown, key = { it.packageName }) { app ->
                        val quota = listed[app.packageName]
                        val rule = rules.firstOrNull { it.type == RuleType.APP && it.value == app.packageName && it.profileId == profileId }
                        val checked = if (limits) quota != null && quota > 0 else quota == 0
                        Row(
                            Modifier.fillMaxWidth().clickable {
                                when {
                                    // Scroll limit picker: new app or one from the blocklist -> choose its daily time.
                                    limits && !checked -> limitFor = app
                                    limits -> gate.protect("Remove the limit for ${app.label}", Undo(createdAt = rule?.createdAt ?: 0L)) { vm.unblockApp(app.packageName) }
                                    // Blocklist picker: an app with a scroll limit moves to the blocklist (stronger, no unlock).
                                    quota != null && quota > 0 -> gate.strengthen("quota:${rule?.id}" to "$quota") { vm.setQuotaFor(app.packageName, 0) }
                                    // Added in the last 10 minutes: can be taken off again without the unlock.
                                    checked -> gate.protect("Unblock ${app.label}", Undo(createdAt = rule?.createdAt ?: 0L)) { vm.unblockApp(app.packageName) }
                                    else -> vm.blockApp(app)
                                }
                            }.padding(horizontal = 16.dp, vertical = 8.dp).testTag("pick_${app.packageName}"),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            AppIcon(app.packageName, c.installedApps)
                            Spacer(Modifier.width(16.dp))
                            Column(Modifier.weight(1f)) {
                                Text(app.label, style = MaterialTheme.typography.bodyLarge)
                                Text(
                                    when {
                                        quota == null -> coveredBy(app.packageName, app.label, listed)?.let { "Covered by the $it rule" } ?: app.category.label
                                        quota == 0 -> if (limits) "On the blocklist · tap to give it daily time" else "Always blocked"
                                        else -> if (limits) "${minutesLabel(quota)} a day" else "Scroll limit ${minutesLabel(quota)} a day · tap to block fully"
                                    },
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Checkbox(checked = checked, onCheckedChange = null)
                        }
                    }
                }
            }
        }
    }

    limitFor?.let { app ->
        val current = listed[app.packageName]
        LimitDialog(
            app.label, current ?: 0, moving = current == 0, packageName = app.packageName, chatsFree = false,
            onDismiss = { limitFor = null },
        ) { minutes, free ->
            limitFor = null
            // Giving a blocklisted app any time weakens protection, so it needs an unlock; a new app doesn't.
            val rule = rules.firstOrNull { it.type == RuleType.APP && it.value == app.packageName && it.profileId == profileId }
            val undo = Undo(listOf("quota:${rule?.id}"), rule?.createdAt ?: 0L, if (current == 0) minutes else 0) { old -> minutes <= (old.toIntOrNull() ?: 0) }
            if (current == 0) gate.protect("Move ${app.label} to Scroll limit", undo) { vm.setMessagesFree(app.packageName, free); vm.setQuotaFor(app.packageName, minutes) }
            else { vm.setMessagesFree(app.packageName, free); vm.limitApp(app, minutes) }
        }
    }
}

/** Name of the app family whose rule already covers [pkg] (Instagram Lite under Instagram's rule), if any. */
private fun coveredBy(pkg: String, label: String, listed: Map<String, Int>): String? {
    val f = com.shieldhero.app.domain.AppFamilies.forPackage(pkg, label) ?: return null
    return f.title.takeIf { f.packages.any { it != pkg && it in listed } }
}
