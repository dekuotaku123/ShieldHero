package com.shieldhero.app.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Backspace
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.shieldhero.app.ui.common.canUseBiometric
import com.shieldhero.app.ui.common.findActivity
import com.shieldhero.app.ui.common.showBiometric
import com.shieldhero.app.ui.navigation.LocalContainer
import com.shieldhero.app.ui.theme.LocalPastels
import com.shieldhero.app.ui.theme.MorphBadge

@Composable
fun AppLockScreen(onUnlocked: () -> Unit) {
    val c = LocalContainer.current
    val context = LocalContext.current
    val pastels = LocalPastels.current
    var pin by remember { mutableStateOf("") }
    var error by remember { mutableStateOf(false) }
    val biometric by produceState(false) { value = c.settings.current().biometric && canUseBiometric(context) }

    fun tryBio() = context.findActivity()?.let { showBiometric(it, "Unlock ShieldHero", onSuccess = onUnlocked) }
    LaunchedEffect(biometric) { if (biometric) tryBio() }

    Column(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).padding(32.dp).testTag("app_lock"),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
    ) {
        MorphBadge(active = true, color = MaterialTheme.colorScheme.primary, size = 88.dp, iconTint = MaterialTheme.colorScheme.onPrimary)
        Spacer(Modifier.height(20.dp))
        Text("Enter your PIN", style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            repeat(maxOf(4, pin.length)) { i ->
                Box(Modifier.size(14.dp).clip(CircleShape).background(if (i < pin.length) MaterialTheme.colorScheme.onSurface else pastels.sand.container))
            }
        }
        if (error) Text("Wrong PIN", color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp))
        Spacer(Modifier.height(24.dp))
        val keys = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "bio", "0", "del")
        keys.chunked(3).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(20.dp), modifier = Modifier.padding(vertical = 8.dp)) {
                row.forEach { k ->
                    Surface(
                        onClick = {
                            error = false
                            when (k) {
                                "del" -> pin = pin.dropLast(1)
                                "bio" -> if (biometric) tryBio()
                                else -> {
                                    pin = (pin + k).take(12)
                                    if (pin.length >= 4 && c.pinStore.verify(pin)) onUnlocked()
                                    else if (pin.length == 12) { error = true; pin = "" }
                                }
                            }
                        },
                        enabled = k != "bio" || biometric,
                        shape = CircleShape, color = if (k == "bio" && !biometric) MaterialTheme.colorScheme.background else pastels.card,
                        modifier = Modifier.size(72.dp).testTag("pin_key_$k"),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            when (k) {
                                "del" -> Icon(Icons.AutoMirrored.Rounded.Backspace, "Delete")
                                "bio" -> if (biometric) Icon(Icons.Rounded.Fingerprint, "Biometrics")
                                else -> Text(k, style = MaterialTheme.typography.headlineSmall)
                            }
                        }
                    }
                }
            }
        }
    }
}
