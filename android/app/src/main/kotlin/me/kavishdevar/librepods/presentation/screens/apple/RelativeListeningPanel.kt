/* SPDX-License-Identifier: GPL-3.0-or-later */
package me.kavishdevar.librepods.presentation.screens.apple

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.util.concurrent.CancellationException
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.*
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import me.kavishdevar.librepods.BuildConfig
import me.kavishdevar.librepods.utils.ListeningArchive
import me.kavishdevar.librepods.utils.ListeningTrace
import me.kavishdevar.librepods.core.devices.withRelativeListening
import me.kavishdevar.librepods.core.devices.ListeningResult
import me.kavishdevar.librepods.presentation.components.primitives.MaterialButtonStyle
import me.kavishdevar.librepods.presentation.components.primitives.StyledButton
import me.kavishdevar.librepods.presentation.components.primitives.StyledScaffold
import me.kavishdevar.librepods.presentation.viewmodel.AppleViewModel
import me.kavishdevar.librepods.utils.ListeningPhase
import me.kavishdevar.librepods.utils.RelativeListening
import me.kavishdevar.librepods.utils.RelativePlayer

internal enum class ListeningAction(val label: String) {
    LEFT("Start left ear"), RIGHT("Start right ear"), CHECK_VOLUME("I checked my media volume"), DONE("Done")
}

private const val INTERRUPTED = "The audio check was interrupted. Keep both AirPods in and retry this ear."

internal data class ListeningCleanup(val warning: String = "", val modeExitUnconfirmed: Boolean = false) {
    val volumeWarning get() = if (modeExitUnconfirmed) "" else warning
}

internal data class ListeningPanelState(
    val left: RelativeListening.Ear? = null,
    val right: RelativeListening.Ear? = null,
    val activeRight: Boolean = false,
    val note: String = "",
    val reconnect: Boolean = false,
    val volumeWarning: String = "",
) {
    val action get() = when {
        reconnect || right != null -> ListeningAction.DONE
        volumeWarning.isNotEmpty() -> ListeningAction.CHECK_VOLUME
        left == null -> ListeningAction.LEFT
        else -> ListeningAction.RIGHT
    }

    val canStart get() = action == ListeningAction.LEFT || action == ListeningAction.RIGHT
    fun checkedVolume() = if (action == ListeningAction.CHECK_VOLUME) copy(volumeWarning = "") else this

    // Pin the target through archive cleanup. Stop can also happen before quiet mode is ready.
    fun preparing() = copy(activeRight = left != null, note = "Stopped. Retry this ear to get a result.")

    fun finish(
        ear: RelativeListening.Ear, outcome: ListeningResult?, detail: String = "",
        needsReconnect: Boolean = false, cleanup: ListeningCleanup = ListeningCleanup(),
    ): ListeningPanelState {
        val modeUnavailable = outcome == ListeningResult.MODE || outcome == ListeningResult.TONE_INFO
        val terminal = cleanup.modeExitUnconfirmed || needsReconnect || modeUnavailable
        val message = when {
            cleanup.modeExitUnconfirmed -> cleanup.warning.ifEmpty {
                "Couldn’t confirm hearing-test mode is off. Keep media paused and reconnect your AirPods."
            }
            outcome == ListeningResult.MODE -> "Couldn’t confirm hearing-test mode is off. Keep media paused and reconnect before starting a new test."
            outcome == ListeningResult.TONE_INFO -> "The AirPods didn’t offer the tone control. Reconnect before starting a new test."
            needsReconnect -> detail.ifEmpty { "Reconnect your AirPods before starting a new test." }
            outcome == null -> note
            outcome == ListeningResult.BUSY -> "Pause other audio and microphone use, then retry this ear."
            outcome == ListeningResult.SENSOR -> "The noise sensor isn’t ready. Stop heart rate and head tracking, then retry."
            outcome != ListeningResult.COMPLETE -> detail.ifEmpty { INTERRUPTED }
            !ear.usable -> ear.issue ?: INTERRUPTED
            else -> ""
        }
        val next = copy(note = message, reconnect = terminal, volumeWarning = cleanup.volumeWarning)
        val completed = outcome == ListeningResult.COMPLETE && ear.usable
        if (!completed || terminal || cleanup.warning.isNotEmpty()) return next
        return if (ear.right) next.copy(right = ear) else next.copy(left = ear)
    }
}

// Scoring needs the current trial in memory. Only bench builds retain the transcript.
internal suspend fun ListeningTrace.saveBenchAttempt(
    enabled: Boolean, ear: RelativeListening.Ear, outcome: ListeningResult?, restored: Boolean,
    archive: () -> ListeningArchive,
): Boolean {
    if (!enabled || !hasTrials) return true
    val status = when {
        outcome == ListeningResult.COMPLETE && !ear.usable -> "inconclusive"
        else -> outcome?.name?.lowercase() ?: "interrupted"
    }
    return withContext(NonCancellable + Dispatchers.IO) {
        runCatching {
            archive().save(UUID.randomUUID().toString(), ear.right, csv(ear, status, restored))
        }.isSuccess
    }
}

@RequiresApi(36)
@Composable
internal fun RelativeListeningPanel(
    viewModel: AppleViewModel, session: Long, pair: String, primary: Long, guidedWear: Long, checks: SealChecks,
    onVolumeWarning: (String) -> Unit, back: () -> Unit,
) {
    val device = viewModel.hearingBackupDevice
    val responses = remember { RelativeListening.Responses(SystemClock::uptimeMillis) }
    var panel by remember { mutableStateOf(ListeningPanelState()) }
    var phase by remember { mutableStateOf(ListeningPhase.PREPARING) }
    val app = device.context.applicationContext
    val scope = rememberCoroutineScope()
    var historyNote by remember { mutableStateOf("") }
    var previousHistory by remember(app) { mutableStateOf(false) }
    // A public build can replace a bench build without deleting its app data.
    if (!BuildConfig.HEARING_BENCH) LaunchedEffect(app) {
        previousHistory = withContext(Dispatchers.IO) {
            runCatching { ListeningArchive(app.noBackupFilesDir).hasAttempts() }.getOrDefault(false)
        }
    }
    var clearing by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    val active = checks.running == SealCheck.LISTENING
    val host = LocalView.current
    var attached by remember { mutableStateOf(true) }
    DisposableEffect(Unit) {
        onDispose {
            attached = false
            if (panel.volumeWarning.isNotEmpty()) onVolumeWarning(panel.volumeWarning)
        }
    }
    if (active) DisposableEffect(host) {
        val before = host.keepScreenOn
        host.keepScreenOn = true
        onDispose { host.keepScreenOn = before }
    }

    fun start() {
        if (checks.busy || clearing || !panel.canStart) return
        if (!viewModel.hearingEditorsIdle()) {
            panel = panel.copy(note = "Finish editing your settings first.")
            return
        }
        panel = panel.preparing()
        historyNote = ""
        phase = ListeningPhase.PREPARING
        checks.start(SealCheck.LISTENING) {
            val ear = RelativeListening.Ear(right = panel.activeRight)
            val player = RelativePlayer(device.context, device.macAddress.value) { phase = it }
            val trace = ListeningTrace.start(SystemClock::uptimeMillis, SystemClock::elapsedRealtime)
            if (BuildConfig.HEARING_BENCH) responses.observe(trace::tap)
            var outcome: ListeningResult? = null
            try {
                val result = device.withRelativeListening(session, pair, primary, guidedWear) { guard, mode ->
                    player.run(guard, mode, ear, responses, trace)
                }
                ensureActive()
                outcome = result
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (expected: SecurityException) {
                panel = panel.copy(note = "Allow Bluetooth access and try again.")
            } catch (expected: IOException) {
                panel = panel.copy(note = INTERRUPTED)
            } catch (expected: IllegalStateException) {
                panel = panel.copy(note = INTERRUPTED)
            } catch (expected: IllegalArgumentException) {
                panel = panel.copy(note = INTERRUPTED)
            } finally {
                responses.reset()
                val cleanup = ListeningCleanup(player.restoration, player.modeExitUnconfirmed)
                panel = panel.finish(ear, outcome, player.result, player.needsReconnect, cleanup)
                if (cleanup.modeExitUnconfirmed) onVolumeWarning(panel.note)
                else if (!attached && cleanup.warning.isNotEmpty()) onVolumeWarning(cleanup.warning)
                if (panel.left === ear) checks.continueQuietly()
                val saved = trace.saveBenchAttempt(BuildConfig.HEARING_BENCH, ear, outcome, player.restoration.isEmpty()) {
                    ListeningArchive(app.noBackupFilesDir)
                }
                if (!saved) historyNote = "Couldn’t save this attempt on the phone."
            }
        }
    }

    val leave = { if (active) checks.stop() else back() }
    if (confirmClear) AlertDialog(
        onDismissRequest = { confirmClear = false },
        title = { Text("Clear listening history?") },
        text = { Text("This deletes all saved trial details. Your current results and hearing profile stay unchanged.") },
        confirmButton = {
            TextButton(onClick = {
                confirmClear = false
                clearing = true
                scope.launch {
                    try {
                        val ok = withContext(Dispatchers.IO) {
                            runCatching { ListeningArchive(app.noBackupFilesDir).clear() }.isSuccess
                        }
                        if (ok) previousHistory = false
                        historyNote = if (ok) "Listening history cleared." else "Couldn’t clear listening history."
                    } finally {
                        clearing = false
                    }
                }
            }) { Text("Clear history") }
        },
        dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } },
    )
    BackHandler(onBack = leave)
    StyledScaffold(title = "Hearing Test", navigateBack = leave) { top, bottom ->
        val area = Modifier.fillMaxSize().padding(top = top, bottom = bottom).padding(20.dp)
        if (active) {
            ListeningTarget(area, panel.activeRight, responses::tap, checks::stop, phase)
        } else {
            val first = panel.left
            val second = panel.right
            Column(area, horizontalAlignment = Alignment.CenterHorizontally) {
                Column(
                    Modifier.weight(1f).widthIn(max = 440.dp).fillMaxWidth().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
                ) {
                    if (panel.volumeWarning.isNotEmpty()) {
                        Text(panel.volumeWarning, color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    }
                    if (panel.note.isNotEmpty()) {
                        Text(panel.note, color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    }
                    if (first != null && second != null) ListeningResults(first, second)
                    else if (!panel.reconnect) ListeningInstructions(right = first != null)
                    val privacy = if (BuildConfig.HEARING_BENCH) {
                        "This phone keeps timing, taps, tone levels and noise readings for the last 12 ear attempts, " +
                            "including retries. No audio is recorded."
                    } else {
                        "LibrePods doesn’t record audio or save your tone responses. Your results disappear when you leave this test."
                    }
                    Text(privacy,
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (historyNote.isNotEmpty()) Text(historyNote, style = MaterialTheme.typography.bodyMedium)
                    if (BuildConfig.HEARING_BENCH || previousHistory) {
                        TextButton(onClick = { confirmClear = true }, enabled = !checks.busy && !clearing) {
                            Text(if (previousHistory) "Clear previous listening history" else "Clear listening history")
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
                val action = panel.action
                StyledButton(
                    modifier = Modifier.widthIn(max = 360.dp).fillMaxWidth().heightIn(min = 54.dp),
                    enabled = !checks.busy && !clearing,
                    onClick = {
                        when (action) {
                            ListeningAction.DONE -> back()
                            ListeningAction.CHECK_VOLUME -> panel = panel.checkedVolume()
                            else -> start()
                        }
                    },
                    materialButtonStyle = MaterialButtonStyle.Filled,
                ) {
                    Text(action.label, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}
