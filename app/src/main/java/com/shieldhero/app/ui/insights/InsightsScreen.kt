package com.shieldhero.app.ui.insights

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.EmojiEvents
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.shieldhero.app.data.db.JournalEntity
import com.shieldhero.app.di.AppContainer
import com.shieldhero.app.domain.StreakCalculator
import com.shieldhero.app.domain.StreakPeriod
import com.shieldhero.app.domain.model.BlockKind
import com.shieldhero.app.ui.common.BarChart
import com.shieldhero.app.ui.common.BentoCard
import com.shieldhero.app.ui.common.Days
import com.shieldhero.app.ui.common.EmptyState
import com.shieldhero.app.ui.common.Format
import com.shieldhero.app.ui.common.LineChart
import com.shieldhero.app.ui.common.PillBar
import com.shieldhero.app.ui.common.PillBarChart
import com.shieldhero.app.ui.common.SectionHeader
import com.shieldhero.app.ui.navigation.LocalContainer
import com.shieldhero.app.ui.theme.LocalPastels
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

class InsightsViewModel(private val c: AppContainer) : ViewModel() {
    private val since = Days.startOfDaysAgo(29)
    val events = c.db.eventDao().observeSince(since).stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val focus = c.db.focusDao().observeSince(since).stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val streaks = c.db.streakDao().observeAll().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val top = c.db.eventDao().observeTopTargets(since, 5).stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val journal = c.db.journalDao().observeAll().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    fun relapse(mood: Int, trigger: String, note: String) = viewModelScope.launch {
        val now = System.currentTimeMillis()
        c.db.streakDao().relapse(now)
        c.db.journalDao().insert(JournalEntity(timestamp = now, mood = mood, trigger = trigger, note = note, relapse = true))
    }

    fun addEntry(mood: Int, trigger: String, note: String) = viewModelScope.launch {
        c.db.journalDao().insert(JournalEntity(timestamp = System.currentTimeMillis(), mood = mood, trigger = trigger, note = note))
    }

    fun delete(entry: JournalEntity) = viewModelScope.launch { c.db.journalDao().delete(entry) }

    suspend fun screenTimeToday(): List<Pair<String, Long>> = withContext(Dispatchers.IO) {
        c.usage.foregroundMsToday().entries.filter { it.key != c.appContext.packageName }
            .sortedByDescending { it.value }.take(5).map { c.installedApps.label(it.key) to it.value }
    }
}

private val MOODS = listOf("Awful", "Low", "Okay", "Good", "Great")
private val TRIGGERS = listOf("Boredom", "Stress", "Loneliness", "Late night", "Tired", "Social media", "Other")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InsightsScreen() {
    val c = LocalContainer.current
    val vm: InsightsViewModel = viewModel { InsightsViewModel(c) }
    val events by vm.events.collectAsStateWithLifecycle()
    val focus by vm.focus.collectAsStateWithLifecycle()
    val streaks by vm.streaks.collectAsStateWithLifecycle()
    val top by vm.top.collectAsStateWithLifecycle()
    val journal by vm.journal.collectAsStateWithLifecycle()
    val pastels = LocalPastels.current

    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); delay(1_000) } }
    var range by rememberSaveable { mutableIntStateOf(7) }
    var sheet by remember { mutableStateOf<Boolean?>(null) } // true = relapse, false = journal entry
    val screenTime by produceState(emptyList<Pair<String, Long>>()) { value = vm.screenTimeToday() }

    val periods = streaks.map { StreakPeriod(it.id, it.startedAt, it.endedAt) }
    val current = StreakCalculator.current(periods)
    val elapsed = current?.let { StreakCalculator.elapsed(it.startedAt, now) } ?: 0L
    val b = StreakCalculator.breakdown(elapsed)
    val longest = StreakCalculator.longest(periods, now)
    val reached = StreakCalculator.reachedMilestones(elapsed)

    val ranged = events.filter { it.timestamp >= Days.startOfDaysAgo(range - 1L) }
    val byKind = BlockKind.entries.associateWith { k -> ranged.count { it.kind == k } }

    LazyColumn(
        Modifier.fillMaxSize().statusBarsPadding().testTag("screen_insights"),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item { Text("Insights", style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth()) }
        // Big hero number
        item {
            Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                AnimatedContent(b.days, label = "days") {
                    Text("$it", style = MaterialTheme.typography.displayLarge.copy(fontSize = 72.sp), modifier = Modifier.testTag("streak_days"))
                }
                Text(
                    "%s clean. %02d:%02d:%02d and counting.".format(if (b.days == 1L) "day" else "days", b.hours, b.minutes, b.seconds),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text("Longest streak: ${Format.duration(longest)}", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 4.dp))
            }
        }
        // Milestones
        item {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.testTag("milestones")) {
                items(StreakCalculator.MILESTONE_DAYS) { d ->
                    val got = d in reached
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(
                            Modifier.size(52.dp).clip(CircleShape).background(if (got) MaterialTheme.colorScheme.primary else pastels.card),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (got) Icon(Icons.Rounded.EmojiEvents, null, tint = MaterialTheme.colorScheme.onPrimary)
                            else Text("$d", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Text("${d}d", style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 4.dp))
                    }
                }
            }
        }
        // Pill chart by type
        item {
            BentoCard(Modifier.fillMaxWidth().testTag("by_type_card")) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("What got blocked", style = MaterialTheme.typography.titleLarge)
                        Text("${ranged.size} attempts in the last $range days", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
                    listOf(7, 30).forEachIndexed { i, d ->
                        SegmentedButton(range == d, { range = d }, SegmentedButtonDefaults.itemShape(i, 2), modifier = Modifier.testTag("range_$d")) { Text("$d days") }
                    }
                }
                androidx.compose.material3.HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Spacer(Modifier.height(12.dp))
                val colors = pastels.chart
                PillBarChart(
                    listOf(
                        PillBar("Apps", byKind.getValue(BlockKind.APP), colors[0]),
                        PillBar("Sites", byKind.getValue(BlockKind.DOMAIN) + byKind.getValue(BlockKind.DNS) + byKind.getValue(BlockKind.CONTENT), colors[1]),
                        PillBar("Words", byKind.getValue(BlockKind.KEYWORD), colors[2]),
                        PillBar("Reels", byKind.getValue(BlockKind.REEL) + byKind.getValue(BlockKind.SETTINGS_TAMPER), colors[3]),
                    ),
                )
            }
        }
        // Daily trend
        item {
            BentoCard(Modifier.fillMaxWidth()) {
                Text("Daily attempts", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(12.dp))
                BarChart(Days.buckets(events, range, { it.timestamp }), Days.labels(range), MaterialTheme.colorScheme.primary, height = 140.dp)
            }
        }
        item {
            BentoCard(Modifier.fillMaxWidth()) {
                val minutes = Days.buckets(focus, range, { it.startedAt }, { it.focusedMinutes })
                Text("Focus minutes", style = MaterialTheme.typography.titleMedium)
                Text("${minutes.sum()} min in $range days", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(12.dp))
                LineChart(minutes, MaterialTheme.colorScheme.secondary)
            }
        }
        // Top triggers
        item {
            BentoCard(Modifier.fillMaxWidth().testTag("top_blocked")) {
                Text("Top blocked", style = MaterialTheme.typography.titleMedium)
                if (top.isEmpty()) Text("Nothing blocked yet, nice.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
                val max = top.maxOfOrNull { it.count }?.coerceAtLeast(1) ?: 1
                top.forEach { t ->
                    Column(Modifier.padding(top = 10.dp)) {
                        Row {
                            Text(t.target, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${t.count} · ${t.kind.label}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        LinearProgressIndicator(progress = { t.count / max.toFloat() }, modifier = Modifier.fillMaxWidth().padding(top = 4.dp).height(8.dp).clip(CircleShape))
                    }
                }
            }
        }
        if (screenTime.isNotEmpty()) {
            item {
                BentoCard(Modifier.fillMaxWidth()) {
                    Text("Screen time today", style = MaterialTheme.typography.titleMedium)
                    screenTime.forEach { (label, ms) ->
                        Row(Modifier.padding(top = 8.dp)) {
                            Text(label, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(Format.duration(ms), style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }
        }
        // Journal
        item {
            Button(
                onClick = { sheet = false },
                modifier = Modifier.fillMaxWidth().height(56.dp).testTag("journal_new"),
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary),
            ) { Text("Write a journal entry", style = MaterialTheme.typography.titleSmall) }
        }
        item {
            OutlinedButton(onClick = { sheet = true }, modifier = Modifier.fillMaxWidth().height(52.dp).testTag("relapse_button")) {
                Text("I slipped up: reset my streak")
            }
        }
        item { SectionHeader("Recovery journal") }
        if (journal.isEmpty()) {
            item { EmptyState(Icons.Rounded.MenuBook, "Your journal is empty", "Notes stay on this device. Writing down triggers helps you spot patterns.") }
        } else {
            items(journal, key = { it.id }) { e ->
                val pastel = if (e.relapse) pastels.pink else pastels.lavender
                androidx.compose.material3.Surface(shape = MaterialTheme.shapes.large, color = pastel.container, modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.Top) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                (if (e.relapse) "Reset · " else "") + MOODS.getOrElse(e.mood - 1) { "" } + (if (e.trigger.isNotBlank()) " · ${e.trigger}" else ""),
                                style = MaterialTheme.typography.titleSmall, color = pastel.content,
                            )
                            if (e.note.isNotBlank()) Text(e.note, style = MaterialTheme.typography.bodyMedium, color = pastel.content, modifier = Modifier.padding(top = 4.dp))
                            Text(DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(e.timestamp)), style = MaterialTheme.typography.labelSmall, color = pastel.content.copy(alpha = 0.7f), modifier = Modifier.padding(top = 6.dp))
                        }
                        IconButton(onClick = { vm.delete(e) }) { Icon(Icons.Rounded.Delete, "Delete entry", tint = pastel.tag) }
                    }
                }
            }
        }
    }

    sheet?.let { relapse ->
        JournalSheet(
            relapse = relapse,
            onDismiss = { sheet = null },
            onSave = { mood, trigger, note ->
                if (relapse) vm.relapse(mood, trigger, note) else vm.addEntry(mood, trigger, note)
                sheet = null
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun JournalSheet(relapse: Boolean, onDismiss: () -> Unit, onSave: (Int, String, String) -> Unit) {
    var mood by remember { mutableIntStateOf(3) }
    var trigger by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 24.dp).navigationBarsPadding(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(if (relapse) "Reset streak" else "New journal entry", style = MaterialTheme.typography.titleLarge)
            if (relapse) Text("It happens. Your longest streak is kept, and a fresh one starts now. A quick private note can help next time.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("How are you feeling?", style = MaterialTheme.typography.labelLarge)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                MOODS.forEachIndexed { i, m -> FilterChip(mood == i + 1, { mood = i + 1 }, { Text(m) }, modifier = Modifier.weight(1f)) }
            }
            Text("Trigger", style = MaterialTheme.typography.labelLarge)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(TRIGGERS) { t -> FilterChip(trigger == t, { trigger = if (trigger == t) "" else t }, { Text(t) }) }
            }
            OutlinedTextField(note, { note = it.take(2000) }, label = { Text("Private note (optional)") }, minLines = 3, modifier = Modifier.fillMaxWidth().testTag("journal_note"))
            Button(onClick = { onSave(mood, trigger, note.trim()) }, modifier = Modifier.fillMaxWidth().height(52.dp).testTag("journal_save")) {
                Text(if (relapse) "Reset and start again" else "Save entry")
            }
            Spacer(Modifier.width(1.dp))
        }
    }
}
