/* SPDX-License-Identifier: GPL-3.0-or-later */
package me.kavishdevar.librepods.presentation.screens.apple

import androidx.compose.runtime.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import me.kavishdevar.librepods.utils.TestQuietMode

internal enum class SealCheck { FIT, ENCODER, VOLUME, TIMER, COMPARISON, ROOM, LISTENING }

/** One owner for all checks in this screen's scope, including their cleanup. */
internal class SealChecks(
    private val scope: CoroutineScope,
    private val quiet: TestQuietMode? = null,
    private val canStart: () -> Boolean,
) {
    private class Active(val kind: SealCheck, val job: Job, var keepQuiet: Boolean = false)
    private var active by mutableStateOf<Active?>(null)
    val running get() = active?.kind
    val busy get() = active != null
    var quietUnavailable by mutableStateOf(false)
        private set

    fun dismissQuietWarning() { quietUnavailable = false }

    // Called only for a successful room, guided fit or first ear. Failures,
    // cancellation and the final result release the rule without waiting for Done.
    fun continueQuietly() { active?.keepQuiet = true }

    fun start(kind: SealCheck, block: suspend CoroutineScope.() -> Unit) {
        if (busy || !canStart()) return
        val protected = quiet != null && (kind == SealCheck.ROOM || kind == SealCheck.FIT || kind == SealCheck.LISTENING)
        val job = scope.launch(start = CoroutineStart.LAZY) {
            if (protected && !quiet.begin()) {
                quietUnavailable = true
                return@launch
            }
            ensureActive()
            if (!canStart()) return@launch
            block()
        }
        active = Active(kind, job)
        // Also runs when the screen loses focus before the coroutine gets a turn.
        job.invokeOnCompletion { error ->
            if (active?.job === job) {
                if (protected && (error != null || active?.keepQuiet != true)) quiet.end()
                active = null
            }
        }
        job.start()
    }

    fun stop() {
        val check = active
        if (check == null) quiet?.end() else {
            check.keepQuiet = false
            check.job.cancel()
        }
    }
}
