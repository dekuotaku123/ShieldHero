package com.shieldhero.app.ui.common

import android.content.Context
import android.text.format.Formatter
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.shieldhero.app.BuildConfig
import com.shieldhero.app.services.update.AppUpdater
import com.shieldhero.app.services.update.AppUpdater.State
import com.shieldhero.app.services.update.AvailableUpdate
import kotlinx.coroutines.launch

/** The "update available" pop-up. Shown over any screen whenever [AppUpdater.state] asks for it. */
@Composable
fun UpdateDialog() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by AppUpdater.state.collectAsStateWithLifecycle()

    fun startDownload(u: AvailableUpdate) = scope.launch { AppUpdater.download(context.applicationContext, u) }

    when (val s = state) {
        is State.Available -> AlertDialog(
            modifier = Modifier.testTag("update_dialog"),
            onDismissRequest = { AppUpdater.snooze(context) },
            title = { Text("Update available") },
            text = { UpdateText(context, s.update) },
            confirmButton = { Button(onClick = { startDownload(s.update) }) { Text("Update now") } },
            dismissButton = { TextButton(onClick = { AppUpdater.snooze(context) }) { Text("Later") } },
        )

        is State.Downloading -> AlertDialog(
            onDismissRequest = {},
            title = { Text("Downloading ShieldHero ${s.update.version}") },
            text = {
                Column {
                    LinearProgressIndicator(progress = { s.progress }, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp))
                    Text("${(s.progress * 100).toInt()}%", style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {},
        )

        is State.ReadyToInstall -> {
            val allowed = AppUpdater.canInstall(context)
            AlertDialog(
                onDismissRequest = { AppUpdater.snooze(context) },
                title = { Text(if (allowed) "Ready to install" else "One more step") },
                text = {
                    Text(
                        if (allowed) "ShieldHero ${s.update.version} has been downloaded and checked. Android will ask you to confirm the update."
                        else "Android needs your permission for ShieldHero to install its own updates. Turn on \"Allow from this source\", then come back here and tap Install.",
                    )
                },
                confirmButton = {
                    Button(onClick = {
                        if (AppUpdater.canInstall(context)) runCatching { AppUpdater.install(context, s.apk) }
                        else AppUpdater.openInstallPermission(context)
                    }) { Text(if (allowed) "Install" else "Allow") }
                },
                dismissButton = { TextButton(onClick = { AppUpdater.snooze(context) }) { Text("Later") } },
            )
        }

        is State.Failed -> AlertDialog(
            onDismissRequest = { AppUpdater.dismiss() },
            title = { Text("Update failed") },
            text = { Text(s.message) },
            confirmButton = {
                if (s.update != null) Button(onClick = { startDownload(s.update) }) { Text("Try again") }
                else TextButton(onClick = { AppUpdater.dismiss() }) { Text("OK") }
            },
            dismissButton = { if (s.update != null) TextButton(onClick = { AppUpdater.dismiss() }) { Text("Close") } },
        )

        State.UpToDate -> AlertDialog(
            onDismissRequest = { AppUpdater.dismiss() },
            title = { Text("You're up to date") },
            text = { Text("ShieldHero ${BuildConfig.VERSION_NAME} is the newest version.") },
            confirmButton = { TextButton(onClick = { AppUpdater.dismiss() }) { Text("OK") } },
        )

        State.Idle, State.Checking -> Unit
    }
}

@Composable
private fun UpdateText(context: Context, u: AvailableUpdate) {
    Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
        Text("ShieldHero ${u.version} is available. You have ${BuildConfig.VERSION_NAME}.")
        if (u.apkSize > 0) {
            Text(
                "Download size: ${Formatter.formatShortFileSize(context, u.apkSize)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        if (u.notes.isNotBlank()) {
            Text("What's new", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
            Text(u.notes.replace("**", "").replace("\r", ""), style = MaterialTheme.typography.bodySmall)
        }
    }
}
