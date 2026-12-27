package com.shieldhero.app.ui.common

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudSync
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.shieldhero.app.domain.SharedLists
import com.shieldhero.app.services.lists.SharedListsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The small "Shared lists (GitHub)" row: last check, how many sites the GitHub lists block and
 * whitelist (and how many still wait out their 24 hours), and a "Check now" button (once a minute).
 */
@Composable
fun SharedListsRow(repo: SharedListsRepository, modifier: Modifier = Modifier) {
    val state by repo.state.collectAsStateWithLifecycle()
    val summary by produceState<SharedListsRepository.Summary?>(null, state) {
        value = withContext(Dispatchers.Default) { runCatching { repo.summary(state) }.getOrNull() }
    }
    val scope = rememberCoroutineScope()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var wait by remember { mutableIntStateOf(repo.manualWaitSeconds()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            wait = repo.manualWaitSeconds()
            delay(if (wait > 0) 1_000 else 30_000)
        }
    }

    Row(modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 10.dp).testTag("shared_lists_row"), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Rounded.CloudSync, null, tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text("Shared lists (GitHub)", style = MaterialTheme.typography.bodyLarge)
            val muted = MaterialTheme.colorScheme.onSurfaceVariant
            val small = MaterialTheme.typography.bodySmall
            Text(
                when {
                    state.checking -> "Checking GitHub..."
                    state.lastCheckAt <= 0L -> "Not checked yet"
                    else -> "Last checked ${ago(now - state.lastCheckAt)}" + (state.lastError?.let { " · failed ($it), using the last good lists" } ?: "")
                },
                style = small, color = muted,
            )
            summary?.let { s ->
                Text("${s.blockedCount} blocked from GitHub", style = small, color = muted)
                Text(
                    buildString {
                        append("${s.whitelisted} whitelisted")
                        if (s.waiting > 0) {
                            append(" (${s.waiting} waiting")
                            // Estimate only (display): GitHub time left at the last check, minus time since then.
                            val ms = s.nextActiveInMs?.let { it - (now - state.lastCheckAt).coerceAtLeast(0L) }
                            append(
                                when {
                                    ms == null -> " for GitHub's clock"
                                    ms <= 0L -> " · active at the next check"
                                    else -> " · active in ${(ms + 3_599_999) / 3_600_000}h"
                                },
                            )
                            append(")")
                        }
                        if (s.refused > 0) append(" · ${s.refused} refused (adult site)")
                    },
                    style = small, color = muted,
                )
            }
            summary?.let { s ->
                val waiting = if (s.trustedWaiting > 0) " (${s.trustedWaiting} waiting)" else ""
                Text("${s.trusted} trusted ${if (s.trusted == 1) "site" else "sites"}$waiting", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text("From ${SharedLists.SOURCE_LABEL}", style = MaterialTheme.typography.labelSmall, color = muted)
        }
        TextButton(
            onClick = {
                scope.launch { repo.check() }
                wait = 60
            },
            enabled = !state.checking && wait == 0,
            modifier = Modifier.testTag("shared_lists_check"),
        ) { Text(if (wait > 0 && !state.checking) "Check now (${wait}s)" else "Check now") }
    }
}

private fun ago(ms: Long): String {
    val min = ms.coerceAtLeast(0L) / 60_000
    return when {
        min < 1 -> "just now"
        min < 60 -> "$min min ago"
        min < 48 * 60 -> "${min / 60} h ago"
        else -> "${min / (24 * 60)} days ago"
    }
}
