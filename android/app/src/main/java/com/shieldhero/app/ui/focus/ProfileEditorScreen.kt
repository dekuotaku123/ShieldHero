package com.shieldhero.app.ui.focus

import com.shieldhero.app.domain.Undo
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Rule
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.shieldhero.app.domain.ScheduleEvaluator
import com.shieldhero.app.domain.model.AccentPreset
import com.shieldhero.app.domain.model.RuleType
import com.shieldhero.app.ui.common.BentoCard
import com.shieldhero.app.ui.common.LocalUnlockGate
import com.shieldhero.app.ui.common.SectionHeader
import com.shieldhero.app.ui.common.SwitchRow
import com.shieldhero.app.ui.navigation.LocalContainer

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfileEditorScreen(profileId: Long, onBack: () -> Unit, onManageRules: (Long) -> Unit) {
    val c = LocalContainer.current
    val vm: FocusViewModel = viewModel(key = "profile_editor") { FocusViewModel(c) }
    val profiles by vm.profiles.collectAsStateWithLifecycle()
    val rules by vm.rules.collectAsStateWithLifecycle()
    val schedules by vm.schedules.collectAsStateWithLifecycle()
    val gate = LocalUnlockGate.current
    val profile = profiles.firstOrNull { it.id == profileId }
    var name by remember(profile?.id) { mutableStateOf(profile?.name.orEmpty()) }
    LaunchedEffect(profiles.isNotEmpty(), profile) { if (profiles.isNotEmpty() && profile == null) onBack() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(profile?.name ?: "Profile") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") } },
                actions = {
                    if (profile != null) {
                        IconButton(onClick = { gate.protect("Delete ${profile.name}") { vm.deleteProfile(profile); onBack() } }, modifier = Modifier.testTag("profile_delete")) {
                            Icon(Icons.Rounded.Delete, "Delete profile")
                        }
                    }
                },
            )
        },
    ) { padding ->
        val p = profile ?: return@Scaffold
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(
                value = name, onValueChange = { name = it.take(40) }, label = { Text("Name") }, singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("profile_name_edit"),
                trailingIcon = {
                    if (name.isNotBlank() && name != p.name) IconButton(onClick = { vm.updateProfile(p.copy(name = name.trim())) }) { Icon(Icons.Rounded.Check, "Save name") }
                },
            )
            Text("Colour", style = MaterialTheme.typography.labelLarge)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                AccentPreset.entries.forEachIndexed { i, a ->
                    Box(
                        Modifier.size(36.dp).clip(CircleShape).clickable { vm.updateProfile(p.copy(colorIndex = i)) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Canvas(Modifier.size(36.dp)) { drawCircle(Color(a.seed)) }
                        if (p.colorIndex == i) Icon(Icons.Rounded.Check, null, tint = Color.White)
                    }
                }
            }
            BentoCard(Modifier.fillMaxWidth()) {
                SwitchRow(
                    "Active now", p.manualActive,
                    { on -> if (on) gate.strengthen("profileon:${p.id}") { vm.updateProfile(p.copy(manualActive = true)) } else gate.protect("Deactivate ${p.name}", Undo("profileon:${p.id}")) { vm.updateProfile(p.copy(manualActive = false)) } },
                    subtitle = "Turn on manually, in addition to its schedules and focus sessions",
                )
                SwitchRow(
                    "Strict profile", p.strict,
                    { on -> if (on) gate.strengthen("profilestrict:${p.id}") { vm.updateProfile(p.copy(strict = true)) } else gate.protect("Make ${p.name} non-strict", Undo("profilestrict:${p.id}")) { vm.updateProfile(p.copy(strict = false)) } },
                    subtitle = "While this profile is active, Strict Mode protections apply",
                )
            }
            SectionHeader("Rules")
            val mine = rules.filter { it.profileId == p.id }
            BentoCard(Modifier.fillMaxWidth()) {
                Text("${mine.count { it.type == RuleType.APP }} apps · ${mine.count { it.type == RuleType.DOMAIN }} sites · ${mine.count { it.type == RuleType.KEYWORD }} keywords · ${mine.count { it.type == RuleType.ALLOW_DOMAIN }} allowed")
                Button(onClick = { onManageRules(p.id) }, modifier = Modifier.padding(top = 12.dp).testTag("profile_manage_rules")) {
                    Icon(Icons.Rounded.Rule, null); Text("  Manage rules")
                }
            }
            SectionHeader("Schedules")
            val mySchedules = schedules.filter { it.profileId == p.id }
            if (mySchedules.isEmpty()) Text("No schedules. Add one from the Focus tab.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            mySchedules.forEach { sc ->
                Text("• ${ScheduleEvaluator.formatMinute(sc.startMinute)}–${ScheduleEvaluator.formatMinute(sc.endMinute)}  ${ScheduleEvaluator.describeDays(sc.daysMask)}" + if (!sc.enabled) " (off)" else "")
            }
        }
    }
}
