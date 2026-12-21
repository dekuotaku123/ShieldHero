package com.shieldhero.app.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay

/**
 * True while this screen is actually visible. Endless animations check it so they stop
 * drawing (and stop waking the CPU) as soon as the app goes to the background.
 */
@Composable
fun rememberScreenVisible(): Boolean {
    val owner = LocalLifecycleOwner.current
    val state by owner.lifecycle.currentStateFlow.collectAsStateWithLifecycle(minActiveState = Lifecycle.State.CREATED)
    return state.isAtLeast(Lifecycle.State.STARTED)
}

/**
 * Runs [tick] every [periodMs] while the screen is visible, and not at all in the background.
 * Restarts when [key] changes.
 */
@Composable
fun VisibleTicker(periodMs: Long, key: Any? = Unit, tick: suspend () -> Unit) {
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(owner, key) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                tick()
                delay(periodMs)
            }
        }
    }
}
