package com.shieldhero.app.ui.shield

import android.content.Context
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.shieldhero.app.data.prefs.AppSettings
import com.shieldhero.app.di.AppContainer
import com.shieldhero.app.domain.StreakCalculator
import com.shieldhero.app.services.FocusSessionService
import com.shieldhero.app.services.Permissions
import com.shieldhero.app.services.SetupItem
import com.shieldhero.app.ui.common.BentoCard
import com.shieldhero.app.ui.common.Days
import com.shieldhero.app.ui.common.Format
import com.shieldhero.app.ui.common.LocalUnlockGate
import com.shieldhero.app.ui.common.PastelCard
import com.shieldhero.app.ui.common.RingProgress
import com.shieldhero.app.ui.common.SectionHeader
import com.shieldhero.app.ui.common.SeeAll
import com.shieldhero.app.ui.common.Sparkline
import com.shieldhero.app.ui.common.TagPill
import com.shieldhero.app.ui.navigation.LocalContainer
import com.shieldhero.app.ui.theme.JetBrainsMono
import com.shieldhero.app.ui.theme.LocalPastels
import com.shieldhero.app.ui.theme.LocalStatusColors
import com.shieldhero.app.ui.theme.MorphBadge
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.temporal.TemporalAdjusters

class ShieldViewModel(private val c: AppContainer) : ViewModel() {
    private val monday: LocalDate = LocalDate.now().with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))

    val settings = c.settings.settings.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val streakStart = c.db.streakDao().observeAll()
        .map { list -> list.lastOrNull { it.endedAt == null }?.startedAt }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val last7 = c.db.eventDao().observeSince(Days.startOfDaysAgo(6))
        .map { Days.buckets(it, 7, { e -> e.timestamp }) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, List(7) { 0 })
    /** Blocked attempts per weekday of the current week (Mon..Sun). */
    val thisWeek = c.db.eventDao().observeSince(Days.startOfDay(monday))
        .map { events -> DayOfWeek.entries.map { d -> events.count { Days.dateOf(it.timestamp).dayOfWeek == d } } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, List(7) { 0 })
    val focusToday = c.db.focusDao().observeSince(Days.startOfToday())
        .map { list -> list.sumOf { it.focusedMinutes } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, 0)
    val engineInputs = c.engine.inputs

    fun weekDates(): List<LocalDate> = (0L..6L).map { monday.plusDays(it) }
    fun setProtection(enabled: Boolean) = viewModelScope.launch { c.settings.setProtectionEnabled(enabled) }
    fun pause(minutes: Int) = viewModelScope.launch { c.settings.setPausedUntil(System.currentTimeMillis() + minutes * 60_000L) }
    fun resume() = viewModelScope.launch { c.settings.setPausedUntil(0) }
    fun startFocus(context: Context, minutes: Int) = FocusSessionService.start(context, minutes, null)
}

@Composable
fun ShieldScreen(onOpenPermissions: () -> Unit, onOpenFocus: () -> Unit, onOpenSettings: () -> Unit = {}) {
    val c = LocalContainer.current
    val vm: ShieldViewModel = viewModel { ShieldViewModel(c) }
    val settings by vm.settings.collectAsStateWithLifecycle()
    val streakStart by vm.streakStart.collectAsStateWithLifecycle()
    val last7 by vm.last7.collectAsStateWithLifecycle()
    val thisWeek by vm.thisWeek.collectAsStateWithLifecycle()
    val focusToday by vm.focusToday.collectAsStateWithLifecycle()
    val inputs by vm.engineInputs.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val gate = LocalUnlockGate.current
    val haptics = LocalHapticFeedback.current
    val pastels = LocalPastels.current

    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            delay(1_000)
        }
    }
    var missing by remember { mutableStateOf(emptyList<SetupItem>()) }
    LifecycleResumeEffect(Unit) {
        missing = Permissions.applicableItems().filter {
            (it.required || it == SetupItem.AUTOSTART) && !Permissions.isGranted(context, it)
        }
        onPauseOrDispose { }
    }

    val s = settings ?: return
    val active = s.protectionActive(now)
    val policy = inputs?.let { c.engine.policyFor(it, now) }
    val strict = s.strictEnabled || policy?.activeProfiles?.any { it.strict } == true
    val activeProfiles = policy?.activeProfiles?.map { it.name }.orEmpty()

    LazyColumn(
        Modifier.fillMaxSize().statusBarsPadding().testTag("screen_shield"),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // Greeting + status avatar
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(greeting(), style = MaterialTheme.typography.headlineLarge)
                    Text(
                        if (activeProfiles.isEmpty()) "Your shield is watching your back" else "Active: " + activeProfiles.joinToString(),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                MorphBadge(active = active, color = statusColor(s, now), size = 52.dp, iconTint = MaterialTheme.colorScheme.onPrimary)
            }
        }
        // Week strip
        item { WeekStrip(vm.weekDates(), thisWeek) }

        item {
            AnimatedVisibility(missing.isNotEmpty(), enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                Surface(
                    onClick = onOpenPermissions, shape = MaterialTheme.shapes.large, color = pastels.pink.container,
                    modifier = Modifier.fillMaxWidth().testTag("permission_strip"),
                ) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Warning, null, tint = pastels.pink.tag)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text("${missing.size} ${if (missing.size == 1) "permission needs" else "permissions need"} setup", style = MaterialTheme.typography.titleSmall, color = pastels.pink.content)
                            Text(missing.joinToString { it.title }, style = MaterialTheme.typography.bodySmall, color = pastels.pink.content.copy(alpha = 0.8f))
                        }
                        TagPill("Fix", pastels.pink.tag)
                    }
                }
            }
        }

        item { SectionHeader("My shield") { SeeAll("Settings", onClick = onOpenSettings) } }
        item {
            Row(Modifier.fillMaxWidth().height(236.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                HeroCard(
                    s, active, now, Modifier.weight(1f).fillMaxHeight(),
                    onToggle = { enable ->
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        if (enable) vm.setProtection(true) else gate.protect("Turn off protection") { vm.setProtection(false) }
                    },
                    onPause = { m -> gate.protect("Pause protection for $m min") { vm.pause(m) } },
                    onResume = { vm.resume() },
                    allowPause = s.allowEmergencyPause || !strict,
                )
                StrictSideCard(strict, Modifier.width(64.dp).fillMaxHeight(), onOpenSettings)
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                StreakCard(streakStart, now, Modifier.weight(1f))
                TodayCard(last7, focusToday, Modifier.weight(1f))
            }
        }

        item { SectionHeader("Quick focus") { SeeAll(onClick = onOpenFocus) } }
        item {
            AnimatedContent(
                s.hasFocusSession(now),
                transitionSpec = { (slideInVertically { it } + fadeIn()) togetherWith (slideOutVertically { -it } + fadeOut()) },
                label = "focus",
            ) { running ->
                if (running) {
                    val remaining = if (s.focusPaused()) s.focusPausedRemainingMs else s.focusEndsAt - now
                    PastelCard(
                        pastels.lavender, title = if (s.focusPaused()) "Session paused" else "Focus session running",
                        body = Format.clock(remaining) + " left. Stay with it.",
                        caption = "Now", tag = "Open", modifier = Modifier.fillMaxWidth(), onClick = onOpenFocus,
                    )
                } else {
                    val presets = listOf(
                        Triple(25, "Pomodoro", pastels.pink) to "Study",
                        Triple(50, "Deep work", pastels.lavender) to "Work",
                        Triple(90, "Flow state", pastels.sand) to "Create",
                        Triple(15, "Quick reset", pastels.olive) to "Break",
                    )
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(presets) { (p, tag) ->
                            val (m, title, pastel) = p
                            PastelCard(
                                pastel, title = title, body = "Block distractions for $m minutes.",
                                caption = "$m min", tag = tag,
                                modifier = Modifier.width(168.dp).testTag("quick_focus_$m"),
                                onClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    vm.startFocus(context, m)
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun greeting(): String = when (LocalTime.now().hour) {
    in 5..11 -> "Good morning"
    in 12..16 -> "Good afternoon"
    in 17..21 -> "Good evening"
    else -> "Hi, night owl"
}

@Composable
private fun statusColor(s: AppSettings, now: Long) = when {
    s.protectionActive(now) -> MaterialTheme.colorScheme.primary
    s.isPaused(now) -> LocalStatusColors.current.warning
    else -> LocalStatusColors.current.danger
}

@Composable
private fun WeekStrip(dates: List<LocalDate>, counts: List<Int>) {
    val today = LocalDate.now()
    val pastels = LocalPastels.current
    Row(Modifier.fillMaxWidth().testTag("week_strip"), horizontalArrangement = Arrangement.SpaceBetween) {
        dates.forEachIndexed { i, d ->
            val isToday = d == today
            val future = d.isAfter(today)
            val bg by animateColorAsState(if (isToday) MaterialTheme.colorScheme.primary else pastels.card, label = "day")
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    d.dayOfWeek.name.take(1) + d.dayOfWeek.name.substring(1, 3).lowercase(),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (isToday) FontWeight.Bold else FontWeight.Medium,
                    color = if (isToday) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                Box(
                    Modifier.size(42.dp).clip(CircleShape).background(if (future) bg.copy(alpha = 0.5f) else bg),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "${d.dayOfMonth}", style = MaterialTheme.typography.titleSmall,
                        color = if (isToday) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                    )
                }
                Spacer(Modifier.height(4.dp))
                // Dot = something was blocked that day.
                Box(
                    Modifier.size(5.dp).clip(CircleShape)
                        .background(if (counts.getOrElse(i) { 0 } > 0) LocalStatusColors.current.danger else androidx.compose.ui.graphics.Color.Transparent),
                )
            }
        }
    }
}

@Composable
private fun HeroCard(
    s: AppSettings,
    active: Boolean,
    now: Long,
    modifier: Modifier,
    onToggle: (Boolean) -> Unit,
    onPause: (Int) -> Unit,
    onResume: () -> Unit,
    allowPause: Boolean,
) {
    val pastels = LocalPastels.current
    val pastel = if (active) pastels.yellow else pastels.sand
    val container by animateColorAsState(pastel.container, label = "hero")
    Surface(shape = MaterialTheme.shapes.extraLarge, color = container, modifier = modifier.testTag("hero_card")) {
        Column(Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            AnimatedContent(
                when {
                    active -> "Protection is on"
                    s.isPaused(now) -> "Taking a breather"
                    else -> "Protection is off"
                },
                label = "heroTitle",
            ) { Text(it, style = MaterialTheme.typography.titleLarge, color = pastel.content, modifier = Modifier.testTag("hero_status")) }
            Text(
                when {
                    active -> "Blocking what you chose to keep away."
                    s.isPaused(now) -> "Resumes in " + Format.clock(s.pausedUntil - now)
                    else -> "Flip the switch to start blocking again."
                },
                style = MaterialTheme.typography.bodySmall, color = pastel.content.copy(alpha = 0.8f), textAlign = TextAlign.Center,
            )
            Spacer(Modifier.weight(1f))
            MorphBadge(
                active = active,
                color = if (active) androidx.compose.ui.graphics.Color(0xFFF08A24) else pastels.sand.tag,
                size = 76.dp,
            )
            Spacer(Modifier.weight(1f))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (s.protectionEnabled && s.isPaused(now)) {
                    Surface(onClick = onResume, shape = CircleShape, color = pastels.card) {
                        Text("Resume", style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
                    }
                } else if (s.protectionEnabled && allowPause) {
                    Surface(onClick = { onPause(15) }, shape = CircleShape, color = pastels.card) {
                        Text("Pause 15m", style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
                    }
                }
                Spacer(Modifier.weight(1f))
                Switch(
                    checked = s.protectionEnabled, onCheckedChange = onToggle,
                    colors = SwitchDefaults.colors(checkedTrackColor = MaterialTheme.colorScheme.onPrimary, checkedThumbColor = pastels.yellow.container),
                    modifier = Modifier.testTag("protection_switch"),
                )
            }
        }
    }
}

@Composable
private fun StrictSideCard(strict: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val pastels = LocalPastels.current
    val pastel = if (strict) pastels.pink else pastels.sand
    Surface(onClick = onClick, shape = MaterialTheme.shapes.extraLarge, color = pastel.container, modifier = modifier.testTag("strict_side_card")) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                if (strict) "Strict on" else "Strict off",
                style = MaterialTheme.typography.titleMedium, color = pastel.content,
                modifier = Modifier.rotate(-90f), maxLines = 1, softWrap = false,
            )
        }
    }
}

@Composable
private fun StreakCard(start: Long?, now: Long, modifier: Modifier) {
    val status = LocalStatusColors.current
    val elapsed = start?.let { StreakCalculator.elapsed(it, now) } ?: 0L
    val b = StreakCalculator.breakdown(elapsed)
    val next = StreakCalculator.nextMilestone(elapsed)
    BentoCard(modifier.testTag("streak_card")) {
        Text("Clean streak", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
            RingProgress(StreakCalculator.progressToNext(elapsed), status.success, Modifier.size(92.dp))
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("${b.days}", style = MaterialTheme.typography.headlineMedium.copy(fontFamily = JetBrainsMono))
                Text(if (b.days == 1L) "day" else "days", style = MaterialTheme.typography.labelSmall)
            }
        }
        Text("%02d:%02d:%02d".format(b.hours, b.minutes, b.seconds), style = MaterialTheme.typography.titleMedium.copy(fontFamily = JetBrainsMono), modifier = Modifier.align(Alignment.CenterHorizontally))
        Text(next?.let { "Next: $it-day milestone" } ?: "All milestones reached!", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.align(Alignment.CenterHorizontally))
    }
}

@Composable
private fun TodayCard(week: List<Int>, focusToday: Int, modifier: Modifier) {
    BentoCard(modifier.testTag("today_card")) {
        Text("Blocked today", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        AnimatedContent(week.lastOrNull() ?: 0, transitionSpec = { (slideInVertically { -it } + fadeIn()) togetherWith (slideOutVertically { it } + fadeOut()) }, label = "count") {
            Text("$it", style = MaterialTheme.typography.displaySmall)
        }
        Sparkline(week, MaterialTheme.colorScheme.primary, Modifier.fillMaxWidth().height(40.dp).padding(vertical = 4.dp))
        Text("Last 7 days", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(12.dp))
        Text("Focus today", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(Format.minutesLabel(focusToday), style = MaterialTheme.typography.titleLarge.copy(fontFamily = JetBrainsMono), color = MaterialTheme.colorScheme.secondary)
    }
}
