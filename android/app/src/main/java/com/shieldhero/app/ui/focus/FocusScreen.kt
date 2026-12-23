package com.shieldhero.app.ui.focus

import com.shieldhero.app.domain.Undo
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.shieldhero.app.data.db.ProfileEntity
import com.shieldhero.app.data.db.ScheduleEntity
import com.shieldhero.app.domain.ScheduleEvaluator
import com.shieldhero.app.domain.model.AccentPreset
import com.shieldhero.app.ui.common.BentoCard
import com.shieldhero.app.ui.common.EmptyState
import com.shieldhero.app.ui.common.Format
import com.shieldhero.app.ui.common.LocalUnlockGate
import com.shieldhero.app.ui.common.RingProgress
import com.shieldhero.app.ui.common.SectionHeader
import com.shieldhero.app.ui.common.StatusPill
import com.shieldhero.app.ui.navigation.LocalContainer
import com.shieldhero.app.ui.theme.JetBrainsMono
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.DayOfWeek

fun profileColor(index: Int) = androidx.compose.ui.graphics.Color(AccentPreset.entries[index.mod(AccentPreset.entries.size)].seed)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FocusScreen(onEditProfile: (Long) -> Unit) {
    val c = LocalContainer.current
    val vm: FocusViewModel = viewModel { FocusViewModel(c) }
    val settings by vm.settings.collectAsStateWithLifecycle()
    val profiles by vm.profiles.collectAsStateWithLifecycle()
    val schedules by vm.schedules.collectAsStateWithLifecycle()
    val rules by vm.rules.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val gate = LocalUnlockGate.current
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()

    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    com.shieldhero.app.ui.common.VisibleTicker(500) { now = System.currentTimeMillis() }
    var minutes by remember { mutableFloatStateOf(25f) }
    var sessionProfile by remember { mutableStateOf<Long?>(null) }
    var newProfile by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<ScheduleEntity?>(null) }

    val s = settings ?: return
    LazyColumn(
        Modifier.fillMaxSize().statusBarsPadding().testTag("screen_focus"),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { Text("Focus", style = MaterialTheme.typography.headlineLarge, modifier = Modifier.padding(4.dp)) }
        item {
            BentoCard(Modifier.fillMaxWidth().testTag("focus_session_card"), container = MaterialTheme.colorScheme.secondaryContainer) {
                AnimatedContent(s.hasFocusSession(now), label = "session") { running ->
                    if (running) {
                        val total = s.focusPlannedMinutes * 60_000L
                        val remaining = if (s.focusPaused()) s.focusPausedRemainingMs else (s.focusEndsAt - now).coerceAtLeast(0)
                        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(contentAlignment = Alignment.Center) {
                                RingProgress(1f - remaining / total.coerceAtLeast(1).toFloat(), MaterialTheme.colorScheme.secondary, Modifier.size(200.dp), stroke = 14.dp)
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text(Format.clock(remaining), style = MaterialTheme.typography.displaySmall.copy(fontFamily = JetBrainsMono), modifier = Modifier.testTag("focus_remaining"))
                                    Text(if (s.focusPaused()) "Paused" else profiles.firstOrNull { it.id == s.focusProfileId }?.name ?: "Focus", style = MaterialTheme.typography.labelLarge)
                                }
                            }
                            Row(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                if (s.focusPaused()) {
                                    Button(onClick = { vm.resume(context) }) { Text("Resume") }
                                } else {
                                    FilledTonalButton(onClick = { gate.protect("Pause focus session", Undo("focus"), key = com.shieldhero.app.services.FocusSessionService.KEY_PAUSE) { vm.pause(context) } }) { Text("Pause") }
                                }
                                OutlinedButton(onClick = { gate.protect("Stop focus session", Undo("focus"), key = com.shieldhero.app.services.FocusSessionService.KEY_STOP) { vm.stop(context) } }, modifier = Modifier.testTag("focus_stop")) { Text("Stop") }
                            }
                        }
                    } else {
                        Column {
                            Text("Start a session", style = MaterialTheme.typography.titleLarge)
                            Text(Format.minutesLabel(minutes.toInt()), style = MaterialTheme.typography.displaySmall.copy(fontFamily = JetBrainsMono), modifier = Modifier.padding(vertical = 8.dp))
                            Slider(value = minutes, onValueChange = { minutes = (it / 5).toInt() * 5f }, valueRange = 15f..180f, modifier = Modifier.testTag("focus_slider"))
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(listOf(25 to "Pomodoro", 50 to "Deep work", 90 to "Flow")) { (m, label) ->
                                    AssistChip(onClick = { minutes = m.toFloat() }, label = { Text("$label · $m") })
                                }
                            }
                            Text("Block with profile", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                item { FilterChip(sessionProfile == null, { sessionProfile = null }, { Text("Always-on rules") }) }
                                items(profiles, key = { it.id }) { p -> FilterChip(sessionProfile == p.id, { sessionProfile = p.id }, { Text(p.name) }) }
                            }
                            Button(
                                onClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    gate.strengthen("focus") { vm.start(context, minutes.toInt(), sessionProfile) }
                                },
                                modifier = Modifier.fillMaxWidth().padding(top = 12.dp).testTag("focus_start"),
                            ) { Text("Start focus") }
                        }
                    }
                }
            }
        }
        item {
            SectionHeader("Blocking profiles") {
                TextButton(onClick = { newProfile = true }, modifier = Modifier.testTag("new_profile")) {
                    Icon(Icons.Rounded.Add, null); Spacer(Modifier.width(4.dp)); Text("New")
                }
            }
        }
        item {
            if (profiles.isEmpty()) {
                EmptyState(Icons.Rounded.Lock, "No profiles yet", "Bundle apps, sites and keywords into profiles like \"Deep Work\" or \"No Reels\". You can create as many as you like.")
            } else {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(profiles, key = { it.id }) { p ->
                        val count = rules.count { it.profileId == p.id }
                        BentoCard(Modifier.width(200.dp).testTag("profile_card_${p.name}"), container = MaterialTheme.colorScheme.surfaceContainerHigh, onClick = { onEditProfile(p.id) }) {
                            Box(Modifier.size(12.dp).padding(0.dp)) { androidx.compose.foundation.Canvas(Modifier.size(12.dp)) { drawCircle(profileColor(p.colorIndex)) } }
                            Text(p.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))
                            Text("$count rules · ${schedules.count { it.profileId == p.id }} schedules", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (p.strict) StatusPill("Strict", MaterialTheme.colorScheme.error, Modifier.padding(top = 6.dp))
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
                                Text("Active now", style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                                Switch(p.manualActive, { on ->
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    if (on) gate.strengthen("profileon:${p.id}") { vm.setManualActive(p, true) } else gate.protect("Deactivate ${p.name}", Undo("profileon:${p.id}")) { vm.setManualActive(p, false) }
                                }, modifier = Modifier.testTag("profile_active_${p.name}"))
                            }
                        }
                    }
                }
            }
        }
        item {
            SectionHeader("Weekly schedules") {
                TextButton(
                    onClick = { editing = ScheduleEntity(profileId = profiles.firstOrNull()?.id ?: 0, startMinute = 9 * 60, endMinute = 17 * 60, daysMask = ScheduleEvaluator.WEEKDAYS) },
                    enabled = profiles.isNotEmpty(), modifier = Modifier.testTag("add_schedule"),
                ) { Icon(Icons.Rounded.Add, null); Spacer(Modifier.width(4.dp)); Text("Add") }
            }
        }
        if (schedules.isEmpty()) {
            item { EmptyState(Icons.Rounded.CalendarMonth, "No schedules", if (profiles.isEmpty()) "Create a profile first, then schedule it." else "Schedules switch a profile on automatically, including overnight ranges like 22:00–06:00.") }
        } else {
            items(schedules, key = { it.id }) { sc ->
                val profile = profiles.firstOrNull { it.id == sc.profileId }
                val activeNow = ScheduleEvaluator.isActive(sc.toDomain(), java.time.LocalDateTime.now())
                BentoCard(Modifier.fillMaxWidth().testTag("schedule_row_${sc.id}"), onClick = { editing = sc }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(width = 4.dp, height = 44.dp)) { androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) { drawRect(profileColor(profile?.colorIndex ?: 0)) } }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text("${ScheduleEvaluator.formatMinute(sc.startMinute)} – ${ScheduleEvaluator.formatMinute(sc.endMinute)}", style = MaterialTheme.typography.titleMedium.copy(fontFamily = JetBrainsMono))
                            Text("${profile?.name ?: "?"} · ${ScheduleEvaluator.describeDays(sc.daysMask)}" + (if (sc.label.isNotBlank()) " · ${sc.label}" else ""), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (activeNow) StatusPill("Running now", MaterialTheme.colorScheme.primary, Modifier.padding(top = 4.dp))
                        }
                        Switch(sc.enabled, { on -> if (on) gate.strengthen("schedon:${sc.id}") { vm.setScheduleEnabled(sc, true) } else gate.protect("Disable schedule", Undo("schedon:${sc.id}")) { vm.setScheduleEnabled(sc, false) } })
                    }
                }
            }
        }
    }

    if (newProfile) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { newProfile = false },
            title = { Text("New profile") },
            text = {
                OutlinedTextField(name, { name = it.take(40) }, label = { Text("Name, e.g. Deep Work") }, singleLine = true, modifier = Modifier.testTag("profile_name_input"))
            },
            confirmButton = {
                Button(onClick = { scope.launch { vm.createProfile(name); newProfile = false } }, enabled = name.isNotBlank(), modifier = Modifier.testTag("profile_create")) { Text("Create") }
            },
            dismissButton = { TextButton(onClick = { newProfile = false }) { Text("Cancel") } },
        )
    }

    editing?.let { sc ->
        ScheduleSheet(
            initial = sc, profiles = profiles,
            onDismiss = { editing = null },
            onSave = { updated ->
                val weaker = sc.id != 0L && (updated.daysMask != sc.daysMask || updated.startMinute != sc.startMinute || updated.endMinute != sc.endMinute || updated.profileId != sc.profileId)
                if (weaker) gate.protect("Change schedule") { vm.saveSchedule(updated) } else vm.saveSchedule(updated)
                editing = null
            },
            onDelete = if (sc.id != 0L) ({ gate.protect("Delete schedule") { vm.deleteSchedule(sc) }; editing = null }) else null,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ScheduleSheet(
    initial: ScheduleEntity,
    profiles: List<ProfileEntity>,
    onDismiss: () -> Unit,
    onSave: (ScheduleEntity) -> Unit,
    onDelete: (() -> Unit)?,
) {
    var profileId by remember { mutableLongStateOf(initial.profileId) }
    var start by remember { mutableIntStateOf(initial.startMinute) }
    var end by remember { mutableIntStateOf(initial.endMinute) }
    var mask by remember { mutableIntStateOf(initial.daysMask) }
    var label by remember { mutableStateOf(initial.label) }
    var picking by remember { mutableStateOf<String?>(null) }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 24.dp).navigationBarsPadding(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(if (initial.id == 0L) "New schedule" else "Edit schedule", style = MaterialTheme.typography.titleLarge)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(profiles, key = { it.id }) { p -> FilterChip(profileId == p.id, { profileId = p.id }, { Text(p.name) }) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = { picking = "start" }, modifier = Modifier.weight(1f)) { Text("From " + ScheduleEvaluator.formatMinute(start), fontFamily = JetBrainsMono) }
                OutlinedButton(onClick = { picking = "end" }, modifier = Modifier.weight(1f)) { Text("To " + ScheduleEvaluator.formatMinute(end), fontFamily = JetBrainsMono) }
            }
            if (end <= start) Text(if (end == start) "Runs all day" else "Overnight: ends the next morning", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
                DayOfWeek.entries.forEach { d ->
                    val on = ScheduleEvaluator.hasDay(mask, d)
                    FilterChip(on, { mask = mask xor ScheduleEvaluator.bit(d) }, { Text(d.name.take(1)) }, modifier = Modifier.weight(1f))
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AssistChip({ mask = ScheduleEvaluator.WEEKDAYS }, { Text("Weekdays") })
                AssistChip({ mask = ScheduleEvaluator.WEEKEND }, { Text("Weekends") })
                AssistChip({ mask = ScheduleEvaluator.ALL_DAYS }, { Text("Every day") })
            }
            OutlinedTextField(label, { label = it.take(40) }, label = { Text("Label (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Button(
                onClick = { onSave(initial.copy(profileId = profileId, startMinute = start, endMinute = end, daysMask = mask, label = label.trim())) },
                enabled = mask != 0 && profiles.any { it.id == profileId }, modifier = Modifier.fillMaxWidth().testTag("schedule_save"),
            ) { Text("Save") }
            if (onDelete != null) {
                TextButton(onClick = onDelete, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Rounded.Delete, null); Spacer(Modifier.width(4.dp)); Text("Delete schedule", color = MaterialTheme.colorScheme.error)
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }

    picking?.let { which ->
        val initialMin = if (which == "start") start else end
        val state = rememberTimePickerState(initialHour = initialMin / 60, initialMinute = initialMin % 60, is24Hour = true)
        AlertDialog(
            onDismissRequest = { picking = null },
            text = { TimePicker(state) },
            confirmButton = {
                Button(onClick = {
                    val v = state.hour * 60 + state.minute
                    if (which == "start") start = v else end = v
                    picking = null
                }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { picking = null }) { Text("Cancel") } },
        )
    }
}
