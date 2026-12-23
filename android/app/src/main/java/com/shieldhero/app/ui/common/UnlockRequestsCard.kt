package com.shieldhero.app.ui.common

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.HourglassTop
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.shieldhero.app.domain.UnlockRequest
import com.shieldhero.app.domain.UnlockRequests
import com.shieldhero.app.ui.navigation.LocalContainer
import com.shieldhero.app.ui.theme.JetBrainsMono
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

/**
 * Where unlock requests can be followed: every change that was asked for (typed text), how long its
 * one-day wait still runs, or until when it can be made. Cancelling a request needs nothing.
 *
 * [showEmpty]: with no requests, show a short explanation instead of nothing (Settings).
 */
@Composable
fun UnlockRequestsCard(requests: List<UnlockRequest>, modifier: Modifier = Modifier, showEmpty: Boolean = false) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    VisibleTicker(1_000) { now = System.currentTimeMillis() }
    val shown = UnlockRequests.visible(requests, now)
    if (shown.isEmpty() && !showEmpty) return
    val guard = LocalContainer.current.guard
    val scope = rememberCoroutineScope()
    BentoCard(modifier.testTag("unlock_requests_card")) {
        Text("Unlock requests", style = MaterialTheme.typography.titleMedium)
        if (shown.isEmpty()) {
            Text(
                "No requests. Changes that weaken protection need their own request: type the text, then wait one day.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
            return@BentoCard
        }
        Text(
            "Each request unlocks only its own change, once.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp, bottom = 4.dp),
        )
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            shown.forEach { r -> RequestRow(r, now) { scope.launch { guard.removeRequest(r.key) } } }
        }
    }
}

@Composable
private fun RequestRow(r: UnlockRequest, now: Long, onCancel: () -> Unit) {
    val ready = r.isReady(now)
    Row(
        Modifier.fillMaxWidth().padding(vertical = 6.dp).testTag("unlock_request_row"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            if (ready) Icons.Rounded.LockOpen else Icons.Rounded.HourglassTop, null,
            tint = if (ready) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.tertiary,
        )
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(r.label, style = MaterialTheme.typography.bodyLarge)
            if (ready) {
                Text(
                    "Ready — make this change before " +
                        DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(r.expiresAt())),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary,
                )
            } else {
                Text(
                    "Unlocks in " + Format.clock(r.readyAt() - now),
                    style = MaterialTheme.typography.bodyMedium.copy(fontFamily = JetBrainsMono),
                    color = MaterialTheme.colorScheme.tertiary,
                )
            }
        }
        TextButton(onClick = onCancel, modifier = Modifier.testTag("unlock_request_cancel")) { Text("Cancel") }
    }
}
