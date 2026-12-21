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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.shieldhero.app.domain.model.RuleType
import com.shieldhero.app.services.AppCategory
import com.shieldhero.app.ui.common.AppIcon
import com.shieldhero.app.ui.common.LocalUnlockGate
import com.shieldhero.app.ui.navigation.LocalContainer

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppPickerScreen(profileId: Long, onBack: () -> Unit) {
    val c = LocalContainer.current
    val vm: BlocklistViewModel = viewModel(key = "picker_$profileId") { BlocklistViewModel(c, profileId) }
    val apps by vm.apps.collectAsStateWithLifecycle()
    val rules by vm.rules.collectAsStateWithLifecycle()
    val gate = LocalUnlockGate.current
    var query by rememberSaveable { mutableStateOf("") }
    var category by rememberSaveable { mutableStateOf(AppCategory.ALL) }
    LaunchedEffect(Unit) { vm.loadApps() }

    val blocked = rules.filter { it.type == RuleType.APP && it.profileId == profileId }.map { it.value }.toSet()
    val shown = apps.filter {
        (category == AppCategory.ALL || it.category == category) &&
            (query.isBlank() || it.label.contains(query, true) || it.packageName.contains(query, true))
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Choose apps · ${blocked.size} blocked") },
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
                        val isBlocked = app.packageName in blocked
                        Row(
                            Modifier.fillMaxWidth().clickable {
                                if (isBlocked) gate.protect("Unblock ${app.label}") { vm.unblockApp(app.packageName) } else vm.blockApp(app)
                            }.padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            AppIcon(app.packageName, c.installedApps)
                            Spacer(Modifier.width(16.dp))
                            Column(Modifier.weight(1f)) {
                                Text(app.label, style = MaterialTheme.typography.bodyLarge)
                                Text(app.category.label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Checkbox(checked = isBlocked, onCheckedChange = null)
                        }
                    }
                }
            }
        }
    }
}
