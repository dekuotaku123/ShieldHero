package com.shieldhero.app.ui.overlay

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.shieldhero.app.container
import com.shieldhero.app.domain.StreakCalculator
import com.shieldhero.app.domain.UnlockDecision
import com.shieldhero.app.domain.UnlockRequests
import com.shieldhero.app.domain.model.BlockHit
import com.shieldhero.app.domain.model.BlockKind
import com.shieldhero.app.ui.MainActivity
import com.shieldhero.app.ui.theme.LocalPastels
import com.shieldhero.app.ui.theme.MorphBadge
import com.shieldhero.app.ui.theme.ShieldTheme
import kotlinx.coroutines.launch

/** Full-screen block screen shown on top of a blocked app, site, keyword or short-video feed. */
class BlockOverlayActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            // Web blocks: the browser underneath is already on a safe page, so just reveal it.
            override fun handleOnBackPressed() = if (intent.getBooleanExtra(EXTRA_WEB, false)) finish() else goHome()
        })
        render(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        render(intent)
    }

    private fun render(intent: Intent) {
        val kind = intent.getStringExtra(EXTRA_KIND)?.let { k -> BlockKind.entries.firstOrNull { it.name == k } } ?: BlockKind.APP
        val target = intent.getStringExtra(EXTRA_TARGET).orEmpty()
        val detail = intent.getStringExtra(EXTRA_DETAIL).orEmpty()
        val web = intent.getBooleanExtra(EXTRA_WEB, false)
        val chatsPkg = intent.getStringExtra(EXTRA_CHATS)
        setContent {
            val settings by container.settings.settings.collectAsStateWithLifecycle(initialValue = null)
            val s = settings ?: return@setContent
            ShieldTheme(s.themeMode, s.dynamicColor, s.accent) {
                BlockScreen(
                    kind, target, detail, s.customMessage, s.allowEmergencyPause, web,
                    onHome = { if (web) finish() else goHome() },
                    onSafety = {
                        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
                        finish()
                    },
                    onPaused = { finish() },
                    onOpenChats = chatsPkg?.let { pkg -> { openChats(pkg) } },
                )
            }
        }
    }

    /** Scroll limit with "messages don't count": open the app's chats (it may pass its feed on the way). */
    private fun openChats(pkg: String) {
        com.shieldhero.app.services.ShieldAccessibilityService.chatsGraceUntil = System.currentTimeMillis() + CHATS_GRACE_MS
        val inbox = Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://www.instagram.com/direct/inbox/")).setPackage(pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val opened = runCatching { startActivity(inbox) }.isSuccess ||
            runCatching { packageManager.getLaunchIntentForPackage(pkg)?.let { startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } != null }.getOrDefault(false)
        if (opened) finish()
    }

    private fun goHome() {
        startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }

    companion object {
        private const val EXTRA_KIND = "kind"
        private const val EXTRA_TARGET = "target"
        private const val EXTRA_DETAIL = "detail"
        private const val EXTRA_WEB = "web"
        private const val EXTRA_CHATS = "chats"
        private const val CHATS_GRACE_MS = 4_000L

        /** [web]: the block happened in a browser that has already been navigated to a safe page. */
        /** [chatsPkg]: the limit leaves this app's chats open, so the block screen offers "Open chats". */
        fun intent(context: Context, hit: BlockHit, web: Boolean = false, chatsPkg: String? = null): Intent = Intent(context, BlockOverlayActivity::class.java)
            .putExtra(EXTRA_WEB, web)
            .putExtra(EXTRA_CHATS, chatsPkg)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
            .putExtra(EXTRA_KIND, hit.kind.name)
            .putExtra(EXTRA_TARGET, hit.target)
            .putExtra(EXTRA_DETAIL, hit.detail)
    }
}

@Composable
private fun BlockScreen(
    kind: BlockKind,
    target: String,
    detail: String,
    customMessage: String,
    allowPause: Boolean,
    web: Boolean,
    onHome: () -> Unit,
    onSafety: () -> Unit,
    onPaused: () -> Unit,
    onOpenChats: (() -> Unit)? = null,
) {
    val activity = androidx.compose.ui.platform.LocalContext.current
    val c = activity.container
    val scope = rememberCoroutineScope()
    val pastels = LocalPastels.current
    val streakDays by produceState(0L) {
        val start = c.db.streakDao().getCurrent()?.startedAt
        value = start?.let { StreakCalculator.breakdown(StreakCalculator.elapsed(it, System.currentTimeMillis())).days } ?: 0L
    }
    // Emergency pause is only offered when Strict Mode would allow turning protection off right now.
    // Pausing has its own request (key "pause"): a request made for another change doesn't count.
    val canPause by produceState(false) { value = allowPause && c.guard.decision(UnlockRequests.PAUSE_KEY) == UnlockDecision.Allowed }

    val scale = if (com.shieldhero.app.ui.common.rememberScreenVisible()) {
        val breath = rememberInfiniteTransition(label = "breath")
        breath.animateFloat(0.85f, 1.15f, infiniteRepeatable(tween(4000, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "scale").value
    } else 1f

    // Centred, at most a phone's width (tablets), and scrollable when the window is short
    // (landscape, split screen, pop-up window).
    Box(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding().testTag("block_overlay"),
        contentAlignment = Alignment.Center,
    ) {
    Column(
        Modifier.widthIn(max = 520.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
    ) {
        Box(contentAlignment = Alignment.Center) {
            Box(Modifier.size(180.dp).scale(scale).clip(CircleShape).background(pastels.yellow.container.copy(alpha = 0.35f)))
            MorphBadge(active = true, color = MaterialTheme.colorScheme.primary, size = 110.dp, iconTint = MaterialTheme.colorScheme.onPrimary)
        }
        Spacer(Modifier.height(16.dp))
        Text(if (scale > 1f) "Breathe in…" else "Breathe out…", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(24.dp))
        Text(
            when (kind) {
                BlockKind.APP -> if (detail.startsWith("Daily limit")) "Time's up for $target today" else "$target is blocked"
                BlockKind.DOMAIN, BlockKind.DNS -> "$target is blocked"
                BlockKind.CONTENT -> "$target looks explicit"
                BlockKind.KEYWORD -> "Blocked keyword: \"$target\""
                BlockKind.REEL -> "$target is blocked"
                BlockKind.SETTINGS_TAMPER -> "Strict Mode is protecting this screen"
            },
            style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center, modifier = Modifier.testTag("block_title"),
        )
        if (detail.isNotBlank() && detail != target) {
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center, maxLines = 2, modifier = Modifier.padding(top = 4.dp))
        }
        Spacer(Modifier.height(20.dp))
        Surface(shape = MaterialTheme.shapes.large, color = pastels.lavender.container, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("$streakDays-day clean streak", style = MaterialTheme.typography.titleMedium, color = pastels.lavender.content)
                Text(
                    customMessage.ifBlank { "You set this up for a reason. The urge passes in a few minutes, so let it." },
                    style = MaterialTheme.typography.bodyMedium, color = pastels.lavender.content, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 6.dp),
                )
            }
        }
        Spacer(Modifier.height(28.dp))
        Button(onClick = onHome, modifier = Modifier.fillMaxWidth().height(56.dp).testTag("block_home")) { Text(if (web) "Continue browsing" else "Go home") }
        if (onOpenChats != null) {
            Spacer(Modifier.height(10.dp))
            OutlinedButton(onClick = onOpenChats, modifier = Modifier.fillMaxWidth().height(52.dp).testTag("block_open_chats")) { Text("Open chats (they don't count)") }
        }
        Spacer(Modifier.height(10.dp))
        OutlinedButton(onClick = onSafety, modifier = Modifier.fillMaxWidth().height(52.dp)) { Text("Back to safety") }
        if (canPause) {
            TextButton(onClick = {
                scope.launch {
                    // Uses up the finished pause request (it is checked again: it may have run out meanwhile).
                    if (!c.guard.useIfAllowed(UnlockRequests.PAUSE_KEY)) return@launch
                    c.settings.setPausedUntil(System.currentTimeMillis() + 5 * 60_000L)
                    onPaused()
                }
            }, modifier = Modifier.padding(top = 8.dp)) { Text("Emergency pause (5 min)") }
        }
    }
    }
}
