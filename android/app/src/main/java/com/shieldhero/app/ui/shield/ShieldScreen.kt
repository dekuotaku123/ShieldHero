package com.shieldhero.app.ui.shield

import com.shieldhero.app.domain.Undo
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
import androidx.compose.foundation.border
import androidx.compose.ui.graphics.Color
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Star
import com.shieldhero.app.ui.common.RoundIconButton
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
    com.shieldhero.app.ui.common.VisibleTicker(1_000) { now = System.currentTimeMillis() }
    var missing by remember { mutableStateOf(emptyList<SetupItem>()) }
    LifecycleResumeEffect(Unit) {
        val excused = com.shieldhero.app.services.PermissionWatchdog.excusedAfterUpdate(context)
        missing = Permissions.applicableItems().filter {
            (it.required || it == SetupItem.AUTOSTART) && it.name !in excused && !Permissions.isGranted(context, it)
        }
        onPauseOrDispose { }
    }

    val s = settings ?: return
    val active = s.protectionActive(now)
    val policy = inputs?.let { c.engine.policyFor(it, now) }
    val strict = s.strictActive(now) || policy?.activeProfiles?.any { it.strict } == true
    val activeProfiles = policy?.activeProfiles?.map { it.name }.orEmpty()

    LazyColumn(
        Modifier.fillMaxSize().statusBarsPadding().testTag("screen_shield"),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // Header: status avatar, centred greeting + date, round settings button.
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                MorphBadge(active = active, color = statusColor(s, now), size = 46.dp, iconTint = MaterialTheme.colorScheme.onPrimary)
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(greeting(), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    Text(
                        "Today " + LocalDate.now().format(java.time.format.DateTimeFormatter.ofPattern("d MMM")),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                RoundIconButton(Icons.Rounded.Settings, "Settings", onClick = onOpenSettings)
            }
        }
        // Hero: lavender "daily challenge" card with the 3D flower.
        item {
            HeroCard(
                s, active, now, strict, activeProfiles, Modifier.fillMaxWidth(),
                onToggle = { enable ->
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    if (enable) gate.strengthen("protection") { vm.setProtection(true) } else gate.protect("Turn off protection", Undo("protection")) { vm.setProtection(false) }
                },
                onPause = { m -> gate.protect("Pause protection", key = com.shieldhero.app.domain.UnlockRequests.PAUSE_KEY) { vm.pause(m) } },
                onResume = { vm.resume() },
                allowPause = s.allowEmergencyPause || !strict,
                onOpenSettings = onOpenSettings,
            )
        }
        // Unlock requests that are waiting or ready (only when there are some).
        if (com.shieldhero.app.domain.UnlockRequests.visible(s.unlockRequests, now).isNotEmpty()) {
            item { com.shieldhero.app.ui.common.UnlockRequestsCard(s.unlockRequests, Modifier.fillMaxWidth()) }
        }
        // Week capsules
        item { WeekStrip(vm.weekDates(), thisWeek) }

        item {
            AnimatedVisibility(missing.isNotEmpty(), enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                Surface(
                    onClick = onOpenPermissions, shape = MaterialTheme.shapes.large, color = pastels.pink.container,
                    modifier = Modifier.fillMaxWidth().testTag("permission_strip"),
                ) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Warning, null, tint = pastels.pink.content)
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

        // "Your plan" grid: tall orange card, periwinkle card and a small pink card.
        item { SectionHeader("Your shield") { SeeAll("Focus", onClick = onOpenFocus) } }
        item {
            Row(Modifier.fillMaxWidth().height(268.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                StreakCard(streakStart, now, Modifier.weight(1f).fillMaxHeight())
                Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    TodayCard(last7, Modifier.fillMaxWidth().weight(1.35f))
                    FocusMiniCard(focusToday, Modifier.fillMaxWidth().weight(1f), onOpenFocus)
                }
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
    Row(Modifier.fillMaxWidth().testTag("week_strip"), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        dates.forEachIndexed { i, d ->
            val isToday = d == today
            val future = d.isAfter(today)
            val blocked = counts.getOrElse(i) { 0 }
            val bg by animateColorAsState(if (isToday) MaterialTheme.colorScheme.inverseSurface else Color.Transparent, label = "day")
            val fg = if (isToday) MaterialTheme.colorScheme.inverseOnSurface else MaterialTheme.colorScheme.onSurface
            Column(
                Modifier.weight(1f).height(84.dp).clip(CircleShape).background(bg)
                    .border(1.dp, if (isToday) Color.Transparent else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.16f), CircleShape)
                    .padding(vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    d.dayOfWeek.name.take(1), style = MaterialTheme.typography.labelMedium,
                    color = if (isToday) fg else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text("${d.dayOfMonth}", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = fg.copy(alpha = if (future) 0.45f else 1f))
                // Star = clean day (nothing blocked); dot = something was blocked.
                when {
                    future -> Spacer(Modifier.size(14.dp))
                    blocked == 0 -> Icon(Icons.Rounded.Star, "Clean day", tint = if (isToday) LocalPastels.current.yellow.container else LocalPastels.current.yellow.tag, modifier = Modifier.size(14.dp))
                    else -> Box(Modifier.padding(4.dp).size(6.dp).clip(CircleShape).background(LocalStatusColors.current.danger))
                }
            }
        }
    }
}

@Composable
private fun HeroCard(
    s: AppSettings,
    active: Boolean,
    now: Long,
    strict: Boolean,
    activeProfiles: List<String>,
    modifier: Modifier,
    onToggle: (Boolean) -> Unit,
    onPause: (Int) -> Unit,
    onResume: () -> Unit,
    allowPause: Boolean,
    onOpenSettings: () -> Unit,
) {
    val pastels = LocalPastels.current
    val pastel = if (active) pastels.lavender else pastels.sand
    val container by animateColorAsState(pastel.container, label = "hero")
    val ink = pastel.content
    Surface(shape = MaterialTheme.shapes.extraLarge, color = container, modifier = modifier.testTag("hero_card")) {
        Box {
            // 3D flower, bleeding off the right edge like the reference.
            MorphBadge(
                active = active,
                color = if (active) Color(0xFFF08A24) else pastels.sand.tag,
                size = 132.dp,
                modifier = Modifier.align(Alignment.TopEnd).padding(top = 18.dp, end = 10.dp),
            )
            Column(Modifier.padding(20.dp)) {
                Text(
                    if (activeProfiles.isEmpty()) "Daily shield" else activeProfiles.joinToString(),
                    style = MaterialTheme.typography.labelLarge, color = ink.copy(alpha = 0.7f), maxLines = 1,
                )
                Spacer(Modifier.height(4.dp))
                AnimatedContent(
                    when {
                        active -> "Protection\nis on"
                        s.isPaused(now) -> "Taking a\nbreather"
                        else -> "Protection\nis off"
                    },
                    label = "heroTitle",
                ) { Text(it, style = MaterialTheme.typography.headlineLarge, color = ink, modifier = Modifier.testTag("hero_status")) }
                Spacer(Modifier.height(6.dp))
                Text(
                    when {
                        active -> "Blocking what you chose\nto keep away."
                        s.isPaused(now) -> "Resumes in " + Format.clock(s.pausedUntil - now)
                        else -> "Flip the switch to start\nblocking again."
                    },
                    style = MaterialTheme.typography.bodySmall, color = ink.copy(alpha = 0.75f),
                )
                Spacer(Modifier.height(18.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    // Strict pill (ink), opens Settings.
                    Surface(onClick = onOpenSettings, shape = CircleShape, color = Ink, modifier = Modifier.testTag("strict_side_card")) {
                        Text(
                            if (strict) "Strict on" else "Strict off", style = MaterialTheme.typography.labelMedium, color = Color.White,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                        )
                    }
                    Spacer(Modifier.width(6.dp))
                    if (s.protectionEnabled && s.isPaused(now)) {
                        Surface(onClick = onResume, shape = CircleShape, color = Color.White.copy(alpha = 0.75f)) {
                            Text("Resume", style = MaterialTheme.typography.labelMedium, color = Ink, modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp))
                        }
                    } else if (s.protectionEnabled && allowPause) {
                        Surface(onClick = { onPause(15) }, shape = CircleShape, color = Color.White.copy(alpha = 0.75f)) {
                            Text("Pause 15m", style = MaterialTheme.typography.labelMedium, color = Ink, modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp))
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    Switch(
                        checked = s.protectionEnabled, onCheckedChange = onToggle,
                        colors = SwitchDefaults.colors(
                            checkedTrackColor = Ink, checkedThumbColor = pastels.yellow.container, checkedBorderColor = Ink,
                            uncheckedTrackColor = Color.White.copy(alpha = 0.6f), uncheckedThumbColor = Ink.copy(alpha = 0.6f), uncheckedBorderColor = Ink.copy(alpha = 0.6f),
                        ),
                        modifier = Modifier.testTag("protection_switch"),
                    )
                }
            }
        }
    }
}

private val Ink = Color(0xFF111114)

@Composable
private fun StreakCard(start: Long?, now: Long, modifier: Modifier) {
    val p = LocalPastels.current.yellow
    val elapsed = start?.let { StreakCalculator.elapsed(it, now) } ?: 0L
    val b = StreakCalculator.breakdown(elapsed)
    val next = StreakCalculator.nextMilestone(elapsed)
    Surface(shape = MaterialTheme.shapes.extraLarge, color = p.container, modifier = modifier.testTag("streak_card")) {
        Column(Modifier.padding(18.dp)) {
            TagPill("Clean streak", p.tag)
            Spacer(Modifier.weight(1f))
            Text("${b.days}", style = MaterialTheme.typography.displayLarge, color = p.content)
            Text(if (b.days == 1L) "day clean" else "days clean", style = MaterialTheme.typography.titleMedium, color = p.content)
            Spacer(Modifier.height(10.dp))
            Box(Modifier.fillMaxWidth().height(6.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.5f))) {
                Box(Modifier.fillMaxWidth(StreakCalculator.progressToNext(elapsed).coerceIn(0f, 1f)).height(6.dp).clip(CircleShape).background(p.content))
            }
            Spacer(Modifier.height(10.dp))
            Text("%02d:%02d:%02d".format(b.hours, b.minutes, b.seconds), style = MaterialTheme.typography.titleMedium.copy(fontFamily = JetBrainsMono), color = p.content)
            Text(next?.let { "Next: $it-day milestone" } ?: "All milestones reached!", style = MaterialTheme.typography.bodySmall, color = p.content.copy(alpha = 0.75f))
        }
    }
}

@Composable
private fun TodayCard(week: List<Int>, modifier: Modifier) {
    val p = LocalPastels.current.blue
    Surface(shape = MaterialTheme.shapes.extraLarge, color = p.container, modifier = modifier.testTag("today_card")) {
        Column(Modifier.padding(16.dp)) {
            Text("Blocked today", style = MaterialTheme.typography.titleSmall, color = p.content)
            AnimatedContent(week.lastOrNull() ?: 0, transitionSpec = { (slideInVertically { -it } + fadeIn()) togetherWith (slideOutVertically { it } + fadeOut()) }, label = "count") {
                Text("$it", style = MaterialTheme.typography.displaySmall, color = p.content)
            }
            Spacer(Modifier.weight(1f))
            Sparkline(week, p.content, Modifier.fillMaxWidth().height(30.dp))
            Text("Last 7 days", style = MaterialTheme.typography.labelSmall, color = p.content.copy(alpha = 0.7f))
        }
    }
}

@Composable
private fun FocusMiniCard(focusToday: Int, modifier: Modifier, onClick: () -> Unit) {
    val p = LocalPastels.current.pink
    Surface(onClick = onClick, shape = MaterialTheme.shapes.extraLarge, color = p.container, modifier = modifier.testTag("focus_mini_card")) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.Center) {
            Text("Focus today", style = MaterialTheme.typography.titleSmall, color = p.content)
            Text(Format.minutesLabel(focusToday), style = MaterialTheme.typography.headlineSmall, color = p.content)
        }
    }
}
