package com.shieldhero.app.ui.common

import android.content.Context
import android.content.ContextWrapper
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import com.shieldhero.app.domain.UnlockDecision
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
    data class Pending(val label: String, val action: () -> Unit)

    var pending by mutableStateOf<Pending?>(null)
        private set

    fun protect(label: String, action: () -> Unit) {
        scope.launch {
            if (guard.decision() == UnlockDecision.Allowed) {
                if (guard.isStrictActive()) guard.grant() // consume a finished cooldown / open the window
                action()
            } else {
                pending = Pending(label, action)
            }
        }
    }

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
fun UnlockDialogHost(gate: UnlockGateController, guard: ProtectionGuard, settings: SettingsRepository) {
    val pending = gate.pending ?: return
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var decision by remember(pending) { mutableStateOf<UnlockDecision?>(null) }
    var input by remember(pending) { mutableStateOf("") }
    var error by remember(pending) { mutableStateOf<String?>(null) }
    val challenge by produceState("", pending) { value = guard.challengeText() }
    val biometricEnabled by produceState(false, pending) { value = settings.current().biometric && canUseBiometric(context) }

    LaunchedEffect(pending) {
        while (true) {
            decision = guard.decision()
            delay(1_000)
        }
    }

    fun succeed() = scope.launch { guard.grant(); gate.complete() }

    val d = decision
    AlertDialog(
        modifier = Modifier.testTag("unlock_dialog"),
        onDismissRequest = { gate.dismiss() },
        icon = { Icon(Icons.Rounded.Lock, null, tint = MaterialTheme.colorScheme.error) },
        title = { Text("Strict Mode is on") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("\"${pending.label}\" needs to be unlocked first.", style = MaterialTheme.typography.bodyMedium)
                when (d) {
                    null -> Text("Checking…")
                    UnlockDecision.Allowed -> Text("You can go ahead now.", color = MaterialTheme.colorScheme.primary)
                    is UnlockDecision.CooldownRequired -> Text("Start a ${Format.duration(d.totalMs)} cooldown. When it finishes you'll have 15 minutes to make the change.")
                    is UnlockDecision.CooldownRunning -> CountdownText("Cooldown", d.remainingMs)
                    is UnlockDecision.LockedUntil -> Text(
                        "Your commitment lock holds until ${DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(d.until))}. It can't be undone early.",
                        color = MaterialTheme.colorScheme.error,
                    )
                    UnlockDecision.ChallengeRequired -> {
                        Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerHighest) {
                            Text(challenge, Modifier.padding(12.dp).testTag("challenge_text"), style = MaterialTheme.typography.bodyMedium)
                        }
                        OutlinedTextField(
                            value = input, onValueChange = { input = it },
                            label = { Text("Type every line exactly") },
                            minLines = 5, maxLines = 10,
                            modifier = Modifier.fillMaxWidth().testTag("challenge_input"),
                        )
                    }
                    UnlockDecision.PinRequired -> {
                        OutlinedTextField(
                            value = input, onValueChange = { v -> input = v.filter { it.isDigit() }.take(12) },
                            label = { Text("App PIN") }, singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                            modifier = Modifier.fillMaxWidth().testTag("pin_input"),
                        )
                        if (biometricEnabled) {
                            TextButton(onClick = {
                                context.findActivity()?.let { showBiometric(it, "Unlock Strict Mode", onSuccess = { succeed() }) }
                            }) { Text("Use biometrics") }
                        }
                    }
                    is UnlockDecision.PartnerRequired -> {
                        Text("Ask your accountability partner for their approval code.")
                        OutlinedTextField(
                            value = input, onValueChange = { input = it.uppercase().take(9) },
                            label = { Text("Approval code") }, singleLine = true,
                            modifier = Modifier.fillMaxWidth().testTag("partner_input"),
                        )
                        if (d.emergencyRemainingMs == null) {
                            TextButton(onClick = { scope.launch { guard.startPartnerEmergency() } }) {
                                Text("Start emergency cooldown (${Format.duration(d.emergencyMs)})")
                            }
                        } else {
                            CountdownText("Emergency cooldown", d.emergencyRemainingMs)
                        }
                    }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            when (d) {
                UnlockDecision.Allowed -> Button(onClick = { succeed() }, modifier = Modifier.testTag("unlock_confirm")) { Text("Continue") }
                is UnlockDecision.CooldownRequired -> Button(onClick = { scope.launch { guard.startCooldown() } }, modifier = Modifier.testTag("unlock_confirm")) { Text("Start cooldown") }
                UnlockDecision.ChallengeRequired -> Button(
                    onClick = { scope.launch { if (guard.tryChallenge(challenge, input)) gate.complete() else error = "That doesn't match." } },
                    enabled = challenge.isNotEmpty() && com.shieldhero.app.domain.StrictModePolicy.isChallengeSatisfied(challenge, input),
                    modifier = Modifier.testTag("unlock_confirm"),
                ) { Text("Unlock") }
                UnlockDecision.PinRequired -> Button(
                    onClick = { scope.launch { if (guard.tryPin(input)) gate.complete() else { error = "Wrong PIN"; input = "" } } },
                    enabled = input.length >= 4, modifier = Modifier.testTag("unlock_confirm"),
                ) { Text("Unlock") }
                is UnlockDecision.PartnerRequired -> Button(
                    onClick = { scope.launch { if (guard.tryPartnerCode(input)) gate.complete() else error = "Code not recognised" } },
                    enabled = input.count { it.isLetterOrDigit() } == 8, modifier = Modifier.testTag("unlock_confirm"),
                ) { Text("Unlock") }
                else -> Unit
            }
        },
        dismissButton = {
            Row2 {
                if (d is UnlockDecision.CooldownRunning) {
                    TextButton(onClick = { scope.launch { guard.cancelCooldown() } }) { Text("Cancel request") }
                }
                TextButton(onClick = { gate.dismiss() }, modifier = Modifier.testTag("unlock_dismiss")) { Text("Keep protection") }
            }
        },
    )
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
