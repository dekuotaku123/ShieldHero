package com.shieldhero.app.ui.common

import android.content.Context
import android.content.ContextWrapper
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import android.view.WindowManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Rect
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.platform.LocalTextToolbar
import androidx.compose.ui.platform.TextToolbar
import androidx.compose.ui.platform.TextToolbarStatus
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.shieldhero.app.data.prefs.SettingsRepository
import com.shieldhero.app.domain.StrictModePolicy
import com.shieldhero.app.domain.UnlockDecision
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import com.shieldhero.app.engine.ProtectionGuard
import com.shieldhero.app.ui.theme.JetBrainsMono
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

/**
 * Runs "protected" actions. If Strict Mode allows the change right now the action runs at once;
 * otherwise the unlock dialog is shown and the action runs only after the user satisfies it.
 */
class UnlockGateController(private val guard: ProtectionGuard, private val scope: CoroutineScope) {
    /** [key]: which change this is; a request (typed text + one-day wait) unlocks only that change. */
    data class Pending(val label: String, val key: String, val action: () -> Unit)

    var pending by mutableStateOf<Pending?>(null)
        private set

    /**
     * [undo]: when this change only undoes one made in the last few minutes (see UndoWindow), it runs
     * at once without the unlock (not in Strict Mode).
     * [key]: the change's own request; by default its label, so each different change needs its own.
     */
    fun protect(label: String, undo: com.shieldhero.app.domain.Undo? = null, key: String = label, action: () -> Unit) {
        scope.launch {
            if (undo != null && guard.undoOpen(undo, key, label)) { action(); return@launch }
            if (guard.decision(key) == UnlockDecision.Allowed) {
                if (guard.needsGrant(key)) guard.grant(key) // use up this change's finished request
                action()
            } else {
                pending = Pending(label, key, action)
            }
        }
    }

    /** Runs a change that makes protection stronger and notes it, so it can be undone for a few minutes. */
    fun strengthen(vararg changes: Pair<String, String>, action: () -> Unit) {
        scope.launch {
            changes.forEach { (key, value) -> guard.recordChange(key, value) }
            action()
        }
    }

    fun strengthen(key: String, action: () -> Unit) = strengthen(key to "", action = action)

    fun dismiss() {
        pending = null
    }

    fun complete() {
        val p = pending ?: return
        pending = null
        p.action()
    }
}

val LocalUnlockGate = staticCompositionLocalOf<UnlockGateController> { error("UnlockGateController not provided") }

@Composable
fun UnlockDialogHost(gate: UnlockGateController, guard: ProtectionGuard, @Suppress("UNUSED_PARAMETER") settings: SettingsRepository) {
    val pending = gate.pending ?: return
    val scope = rememberCoroutineScope()
    var decision by remember(pending) { mutableStateOf<UnlockDecision?>(null) }
    var input by remember(pending) { mutableStateOf("") }
    var error by remember(pending) { mutableStateOf<String?>(null) }
    val challenge = remember(pending) { guard.challengeText() }

    VisibleTicker(1_000, pending) { decision = guard.decision(pending.key) }

    fun succeed() = scope.launch { guard.grant(pending.key); gate.complete() }

    val d = decision
    // While the keyboard is up, only what is needed for typing stays on screen (see UnlockDialogFrame).
    val typing = d == UnlockDecision.ChallengeRequired && rememberImeOpen()
    UnlockDialogFrame(
        modifier = Modifier.testTag("unlock_dialog"),
        onDismissRequest = { gate.dismiss() },
        icon = { Icon(Icons.Rounded.Lock, null, tint = MaterialTheme.colorScheme.error) },
        title = { Text(if (d is UnlockDecision.LockedUntil) "Strict Mode is on" else "Protection is locked") },
        compact = typing,
        bottom = if (d != UnlockDecision.ChallengeRequired) null else ({
            // No copy/paste menu, no keyboard clipboard (password-type field, shown as plain
            // text) and any insert longer than a swiped word is refused.
            CompositionLocalProvider(LocalTextToolbar provides NoTextToolbar) {
                OutlinedTextField(
                    value = input,
                    onValueChange = { v ->
                        val kept = StrictModePolicy.acceptChallengeEdit(input, v)
                        if (kept === input && v != input) error = "Pasting isn't allowed. Type it."
                        else if (error != null && kept != input) error = null
                        input = kept
                    },
                    label = { Text("Type the text exactly") },
                    // Fixed height (it scrolls inside): a growing box changes the dialog's height while typing.
                    minLines = if (typing) 3 else 5, maxLines = if (typing) 3 else 5,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                    modifier = Modifier.fillMaxWidth().testTag("challenge_input"),
                )
            }
            val total = remember(challenge) { StrictModePolicy.wordCount(challenge) }
            val correct = StrictModePolicy.correctWordsSoFar(challenge, input)
            // Always exactly one line, so the dialog keeps its height whatever it says.
            val problem = error ?: if (correct < 0) "Mistake in the last few words" else null
            Text(
                problem ?: "$correct of $total words correct",
                style = MaterialTheme.typography.labelMedium,
                color = if (problem != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                modifier = Modifier.testTag("challenge_progress"),
            )
        }),
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (!typing) Text("\"${pending.label}\" weakens your protection.", style = MaterialTheme.typography.bodyMedium)
                when (d) {
                    null -> Text("Checking…")
                    UnlockDecision.Allowed -> Text("Your one-day wait is over. You can go ahead now.", color = MaterialTheme.colorScheme.primary)
                    is UnlockDecision.CooldownRunning -> {
                        Text("You typed the text for this change. It unlocks once a full day has passed, and stays available for one more day after that. Other changes need their own request.")
                        CountdownText("Unlocks in", d.remainingMs)
                    }
                    is UnlockDecision.LockedUntil -> Text(
                        "Strict Mode holds until ${DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(d.until))}. " +
                            "Until then protection can't be turned off, weakened or uninstalled. There is no way around it.",
                        color = MaterialTheme.colorScheme.error,
                    )
                    UnlockDecision.ChallengeRequired -> {
                        val total = remember(challenge) { StrictModePolicy.wordCount(challenge) }
                        if (!typing) Text("Type the whole text below by hand, exactly as written ($total words). Copying and pasting are off. Finishing it starts a one-day wait for this change only; every other change needs its own request.")
                        ChallengeReader(challenge, input)
                    }
                }
                // While typing, errors show in the challenge's status line instead (fixed height).
                if (d != UnlockDecision.ChallengeRequired) error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            when (d) {
                UnlockDecision.Allowed -> Button(onClick = { succeed() }, modifier = Modifier.testTag("unlock_confirm")) { Text("Continue") }
                UnlockDecision.ChallengeRequired -> Button(
                    onClick = { scope.launch { if (guard.tryChallenge(pending.key, pending.label, challenge, input)) { input = ""; error = null } else error = "That doesn't match." } },
                    enabled = StrictModePolicy.isChallengeSatisfied(challenge, input),
                    modifier = Modifier.testTag("unlock_confirm"),
                ) { Text("Start 1-day wait") }
                else -> Unit
            }
        },
        dismissButton = {
            Row2 {
                if (d is UnlockDecision.CooldownRunning) {
                    TextButton(onClick = { scope.launch { guard.cancelCooldown(pending.key) } }) { Text("Cancel request") }
                }
                TextButton(onClick = { gate.dismiss() }, modifier = Modifier.testTag("unlock_dismiss")) { Text("Keep protection") }
            }
        },
    )
}

/**
 * The text to copy, in a box that scrolls by itself to where the typing is up to: typed words are
 * faded, the next word is highlighted and kept in view. Plain Text, so nothing can be selected or copied.
 */
@Composable
private fun ChallengeReader(challenge: String, typed: String) {
    val words = remember(challenge) { StrictModePolicy.wordRanges(challenge) }
    val done = StrictModePolicy.matchedWords(challenge, typed).coerceAtMost(words.size)
    val next = words.getOrNull(done)
    val faded = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    val highlight = MaterialTheme.colorScheme.tertiaryContainer
    val annotated = remember(challenge, done, faded, highlight) {
        buildAnnotatedString {
            append(challenge)
            val doneEnd = if (done > 0) words[done - 1].last + 1 else 0
            if (doneEnd > 0) addStyle(SpanStyle(color = faded), 0, doneEnd)
            next?.let { addStyle(SpanStyle(background = highlight, fontWeight = FontWeight.Bold), it.first, it.last + 1) }
        }
    }
    val scroll = rememberScrollState()
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val density = LocalDensity.current
    LaunchedEffect(done, layout) {
        val l = layout ?: return@LaunchedEffect
        val offset = (next?.first ?: challenge.length).coerceIn(0, challenge.length)
        val line = l.getLineForOffset(offset)
        // Keep the current line about a line below the top, so the line before it stays visible for context.
        val target = (l.getLineTop(line) - l.getLineBottom(0) - with(density) { 4.dp.toPx() }).toInt().coerceAtLeast(0)
        scroll.animateScrollTo(target.coerceAtMost(scroll.maxValue))
    }
    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerHighest) {
        Text(
            annotated,
            Modifier.heightIn(max = 180.dp).verticalScroll(scroll).padding(12.dp).testTag("challenge_text"),
            style = MaterialTheme.typography.bodyMedium,
            onTextLayout = { layout = it },
        )
    }
}

/**
 * The unlock dialog's window and card. Not an AlertDialog: there the system panned the whole window
 * to keep the cursor above the keyboard while Compose scrolled the content to show the field, and
 * the two fought on every keystroke (the dialog jumped up and down while typing).
 *
 * Here the dialog window is edge to edge and never panned: the card sits above the keyboard
 * (imePadding), the field and buttons are pinned at the bottom of the card, and only the middle
 * part ([text]) shrinks and scrolls. The layout changes when the keyboard opens or closes, never
 * while typing. [compact] (keyboard up) drops the icon to leave room for the text to copy.
 */
@Composable
private fun UnlockDialogFrame(
    modifier: Modifier,
    onDismissRequest: () -> Unit,
    icon: @Composable () -> Unit,
    title: @Composable () -> Unit,
    compact: Boolean,
    bottom: (@Composable () -> Unit)?,
    text: @Composable () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: @Composable () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismissRequest,
        // Not on an outside tap: one stray tap would throw away a long typed text.
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false, dismissOnClickOutside = false),
    ) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect {
            // Resize (insets), never pan: with the window edge to edge nothing is moved by the system.
            @Suppress("DEPRECATION")
            window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        Box(
            Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 20.dp, vertical = 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                modifier = modifier.widthIn(max = 560.dp).fillMaxWidth(),
                shape = MaterialTheme.shapes.extraLarge,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                tonalElevation = 6.dp,
            ) {
                Column(Modifier.padding(start = 24.dp, end = 24.dp, top = if (compact) 16.dp else 24.dp, bottom = 16.dp)) {
                    if (!compact) {
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { icon() }
                        Spacer(Modifier.height(16.dp))
                    }
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        ProvideTextStyle(MaterialTheme.typography.headlineSmall) { title() }
                    }
                    Spacer(Modifier.height(if (compact) 8.dp else 16.dp))
                    // The only part that gives way when space is short.
                    Box(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                        ProvideTextStyle(MaterialTheme.typography.bodyMedium) {
                            CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides MaterialTheme.colorScheme.onSurfaceVariant) { text() }
                        }
                    }
                    if (bottom != null) {
                        Spacer(Modifier.height(8.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) { bottom() }
                    }
                    Spacer(Modifier.height(if (compact) 8.dp else 16.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                        dismissButton()
                        Spacer(Modifier.width(8.dp))
                        confirmButton()
                    }
                }
            }
        }
    }
}

/** True while the soft keyboard is on screen. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun rememberImeOpen(): Boolean = WindowInsets.isImeVisible

/** Text toolbar that never shows: no Copy, Cut, Paste or Select all in the challenge box. */
private object NoTextToolbar : TextToolbar {
    override val status: TextToolbarStatus get() = TextToolbarStatus.Hidden
    override fun hide() = Unit
    override fun showMenu(
        rect: Rect,
        onCopyRequested: (() -> Unit)?,
        onPasteRequested: (() -> Unit)?,
        onCutRequested: (() -> Unit)?,
        onSelectAllRequested: (() -> Unit)?,
    ) = Unit
}

@Composable
private fun Row2(content: @Composable () -> Unit) = androidx.compose.foundation.layout.Row { content() }

@Composable
fun CountdownText(label: String, remainingMs: Long) {
    Column {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.tertiary)
        Text(Format.clock(remainingMs), style = MaterialTheme.typography.headlineMedium.copy(fontFamily = JetBrainsMono), color = MaterialTheme.colorScheme.tertiary)
    }
}

fun Context.findActivity(): FragmentActivity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is FragmentActivity) return c
        c = c.baseContext
    }
    return null
}

fun canUseBiometric(context: Context): Boolean =
    BiometricManager.from(context).canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK) == BiometricManager.BIOMETRIC_SUCCESS

fun showBiometric(activity: FragmentActivity, title: String, onSuccess: () -> Unit, onError: (String) -> Unit = {}) {
    val prompt = BiometricPrompt(
        activity, ContextCompat.getMainExecutor(activity),
        object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = onSuccess()
            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) = onError(errString.toString())
        },
    )
    val info = BiometricPrompt.PromptInfo.Builder()
        .setTitle(title)
        .setNegativeButtonText("Use PIN")
        .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_WEAK)
        .build()
    prompt.authenticate(info)
}
