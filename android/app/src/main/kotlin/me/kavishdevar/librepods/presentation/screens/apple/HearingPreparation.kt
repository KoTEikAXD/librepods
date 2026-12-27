/* SPDX-License-Identifier: GPL-3.0-or-later */
package me.kavishdevar.librepods.presentation.screens.apple

import androidx.activity.compose.BackHandler
import android.media.AudioManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import me.kavishdevar.librepods.R
import me.kavishdevar.librepods.core.bluetooth.aacp.NoiseCheck
import me.kavishdevar.librepods.core.bluetooth.aacp.NoisePhase
import me.kavishdevar.librepods.core.bluetooth.aacp.RoomLevel
import me.kavishdevar.librepods.core.bluetooth.aacp.SplNoise
import me.kavishdevar.librepods.core.bluetooth.att.SilentModeResult
import me.kavishdevar.librepods.core.devices.AppleDevice
import me.kavishdevar.librepods.presentation.components.primitives.MaterialButtonStyle
import me.kavishdevar.librepods.presentation.components.primitives.StyledButton
import me.kavishdevar.librepods.presentation.components.primitives.StyledScaffold
import me.kavishdevar.librepods.utils.withRoomFocus
import java.util.concurrent.atomic.AtomicBoolean

private enum class PreparationStep { READY, ROOM, FIT }

private val NoiseCheck.verified get() = phase == NoisePhase.DONE && varied && profileMatches == true &&
    mode == SilentModeResult.RESTORED && finalRoom != null

internal fun NoiseCheck.readyForFit(): Boolean =
    verified && (finalRoom == RoomLevel.LOW || finalRoom == RoomLevel.MODERATE)

internal fun NoiseCheck.readyForFit(measuredBy: SplNoise?, live: SplNoise) =
    readyForFit() && measuredBy?.sameProvider(live) == true

@Composable
internal fun HearingPreparation(
    device: AppleDevice, session: Long, checks: SealChecks, seal: SealView,
    startFit: () -> Unit, stop: () -> Unit, next: () -> Unit, back: () -> Unit,
    readerAvailable: suspend () -> Boolean,
) {
    var step by remember { mutableStateOf(PreparationStep.READY) }
    val stopRoom = remember { AtomicBoolean(false) }
    fun leave() {
        when {
            checks.running == SealCheck.ROOM -> stopRoom.set(true)
            checks.busy -> stop()
            step == PreparationStep.FIT -> step = PreparationStep.ROOM
            step == PreparationStep.ROOM -> {
                checks.stop()
                step = PreparationStep.READY
            }
            else -> back()
        }
    }
    BackHandler { leave() }
    if (checks.busy) {
        val view = LocalView.current
        DisposableEffect(view) {
            val previous = view.keepScreenOn
            view.keepScreenOn = true
            onDispose { view.keepScreenOn = previous }
        }
    }
    StyledScaffold(title = "Hearing Test", navigateBack = ::leave) { top, bottom ->
        Column(Modifier.fillMaxSize().padding(top = top, bottom = bottom).padding(horizontal = 24.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            when (step) {
                PreparationStep.READY -> Readiness(readerAvailable) { step = PreparationStep.ROOM }
                PreparationStep.ROOM -> RoomCheck(device, session, checks, stopRoom) { step = PreparationStep.FIT }
                PreparationStep.FIT -> FitCheck(seal, checks.busy, startFit, stop, next)
            }
        }
    }
}

@Composable
private fun ColumnScope.PreparationPage(
    action: String, onClick: () -> Unit, enabled: Boolean = true, active: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val width = Modifier.widthIn(max = 440.dp).fillMaxWidth()
    Column(width.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically), content = content)
    StyledButton(modifier = width.heightIn(min = 54.dp), onClick = onClick, enabled = enabled,
        materialButtonStyle = if (active) MaterialButtonStyle.Tonal else MaterialButtonStyle.Filled) {
        Text(action, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun Heading(text: String) {
    Text(text, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium,
        fontWeight = FontWeight.Bold)
}

@Composable
private fun Explanation(text: String) {
    Text(text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun ColumnScope.Readiness(readerAvailable: suspend () -> Boolean, next: () -> Unit) {
    var attempt by remember { mutableIntStateOf(0) }
    val reader by produceState<Boolean?>(null, attempt) {
        value = null
        value = readerAvailable()
    }
    if (reader != true) {
        PreparationPage("Try again", { attempt++ }, enabled = reader == false) {
            if (reader == null) {
                Explanation("Checking Bluetooth volume…")
            } else {
                Heading("Bluetooth volume unavailable")
                Explanation("The test needs a supported Pixel 10 Pro XL with the LibrePods Bluetooth module and AAC-ELD enabled. Reconnect both AirPods before retrying.")
                HearingVolumeSetup()
            }
        }
        return
    }
    val statements = listOf(
        "I’m 18 or older.",
        "I have no cold, allergy symptoms, ear infection or sinus infection.",
        "I haven’t been around loud sounds in the past 24 hours.",
    )
    val answers = remember { mutableStateListOf(false, false, false) }
    PreparationPage("Continue", next, enabled = answers.all { it }) {
        Heading("Before you begin")
        Explanation("This experimental comparison is uncalibrated. It can’t measure hearing loss or change your hearing profile. Stop if anything feels uncomfortable.")
        Explanation("Keep stereo balance centered and mono audio off. Continue only if all three statements apply.")
        Column {
            statements.forEachIndexed { index, text ->
                Row(Modifier.fillMaxWidth().toggleable(answers[index], role = Role.Checkbox,
                    onValueChange = { answers[index] = it }).heightIn(min = 60.dp).padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Checkbox(answers[index], onCheckedChange = null)
                    Text(text, style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
        Explanation("Your answers aren’t saved.")
        QuietModeSetup()
        HearingVolumeSetup()
    }
}

@Composable
private fun ColumnScope.RoomCheck(
    device: AppleDevice, session: Long, checks: SealChecks, stop: AtomicBoolean, next: () -> Unit,
) {
    val live by remember(device, session) { device.aacp.observeSplNoise(session) }
        .collectAsStateWithLifecycle(initialValue = SplNoise())
    var result by remember { mutableStateOf(NoiseCheck()) }
    var measuredBy by remember { mutableStateOf<SplNoise?>(null) }
    val active = checks.running == SealCheck.ROOM
    val available = live.service != null && live.primaryRole != null
    val passed = result.readyForFit(measuredBy, live)
    val sensorChanged = result.verified && measuredBy?.sameProvider(live) != true
    val noisy = result.verified && !sensorChanged && result.finalRoom == RoomLevel.HIGH
    // Release quiet mode when Back or a changed sensor discards the room pass.
    if (!active && !passed) LaunchedEffect(checks) {
        if (!checks.busy) checks.stop()
    }
    val retry = available && result.mode != SilentModeResult.UNCONFIRMED && result.profileMatches != false
    val action = when {
        active -> stringResource(R.string.noise_stop)
        passed -> "Continue"
        else -> stringResource(R.string.noise_start)
    }
    fun runCheck() {
        val expected = live
        stop.set(false)
        checks.start(SealCheck.ROOM) {
            measuredBy = expected
            result = NoiseCheck(NoisePhase.CHECKING)
            val unknown = NoiseCheck(NoisePhase.UNCONFIRMED, mode = SilentModeResult.UNCONFIRMED)
            try {
                val checked = device.context.getSystemService(AudioManager::class.java)?.withRoomFocus(stop) {
                    device.checkNoise(session, expected, stop::get) { result = it }
                } ?: NoiseCheck(NoisePhase.BUSY)
                result = if (stop.get()) checked.copy(finalRoom = null) else checked
                if (result.readyForFit(expected, live)) checks.continueQuietly()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (expected: java.io.IOException) {
                result = unknown
            } catch (expected: SecurityException) {
                result = unknown
            } catch (expected: IllegalStateException) {
                result = unknown
            } finally {
                if (result.phase in listOf(NoisePhase.CHECKING, NoisePhase.STARTING, NoisePhase.MEASURING, NoisePhase.STOPPING))
                    result = unknown
            }
        }
    }
    PreparationPage(action, onClick = {
        when {
            active -> stop.set(true)
            passed -> if (result.readyForFit(measuredBy, live)) next()
            else -> runCheck()
        }
    }, enabled = active || (!checks.busy && (passed || retry)), active = active) {
        val measuring = active && result.phase == NoisePhase.MEASURING
        SpectrumDots(if (measuring) live.spectrumDb else emptyList())
        Heading(when {
            active -> stringResource(R.string.noise_warming)
            passed -> "The room is quiet enough"
            noisy -> "It’s too noisy here"
            else -> "Find a quiet place"
        })
        if (measuring) {
            val level = live.instantaneousDbA?.let { "≈ " + stringResource(R.string.noise_dba, it) }
            Text(listOfNotNull(level, stringResource(R.string.noise_active, 20 - result.seconds)).joinToString(" · "),
                style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
        }
        Explanation(when {
            active && result.phase == NoisePhase.STOPPING -> stringResource(R.string.noise_stopping)
            active -> "Keep both AirPods in and stay quiet until the check finishes."
            result.mode == SilentModeResult.UNCONFIRMED -> stringResource(R.string.noise_mode_unknown)
            result.profileMatches == false -> stringResource(R.string.noise_profile_diff)
            passed -> "Stay here for the fit check and listening test."
            !available -> "Waiting for the AirPods noise sensor. If this continues, reconnect your AirPods and try again."
            sensorChanged -> "The AirPods noise sensor changed. Check the room again."
            result.mode == SilentModeResult.UNAVAILABLE -> stringResource(R.string.noise_mode_unavailable)
            result.mode == SilentModeResult.ENABLE_FAILED -> stringResource(R.string.noise_mode_failed)
            result.phase == NoisePhase.BUSY -> stringResource(R.string.noise_busy)
            noisy -> "Move away from background noise and try again."
            result.phase != NoisePhase.IDLE -> "The room check didn’t finish. Stay still and try again."
            else -> "Pause playback and microphone use. Your AirPods will measure background noise for 20 seconds."
        })
        if (!active && !passed && retry) Explanation(stringResource(R.string.noise_silent_info))
    }
}

@Composable
private fun SpectrumDots(values: List<Double>) {
    val accent = MaterialTheme.colorScheme.primary
    Canvas(Modifier.fillMaxWidth().height(104.dp)) {
        val spacing = size.width / 16
        val width = minOf(spacing * 0.45f, 7.dp.toPx())
        repeat(16) { i ->
            val x = spacing * (i + 0.5f)
            val height = values.getOrNull(i)?.let { ((it + 20) / 80).toFloat().coerceIn(0f, 1f) } ?: 0f
            val radius = height * size.height * 0.45f
            if (radius == 0f) drawCircle(accent, width / 2, Offset(x, center.y))
            else drawLine(accent, Offset(x, center.y - radius), Offset(x, center.y + radius),
                strokeWidth = width, cap = StrokeCap.Round)
        }
    }
}

@Composable
private fun ColumnScope.FitCheck(
    seal: SealView, active: Boolean,
    startFit: () -> Unit, stop: () -> Unit, next: () -> Unit,
) {
    // Re-entering this step requires a new measurement, even when the previous fit passed.
    val previous = remember { seal }
    val view = if (seal === previous) SealView.Ready else seal
    val fit = (view as? SealView.Measured)?.verdict
    val passed = fit != null && fit.leftGoodSeal && fit.rightGoodSeal
    val action = when {
        active -> stringResource(R.string.seal_stop)
        passed -> "Continue"
        view == SealView.Ready -> stringResource(R.string.seal_start)
        else -> stringResource(R.string.seal_retry)
    }
    PreparationPage(action, when {
        active -> stop
        passed -> next
        else -> startFit
    }, enabled = active || view != SealView.Notice(R.string.seal_missing), active = active) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            EarIndicator(true, fit?.leftGoodSeal, view == SealView.Playing, Modifier.weight(1f))
            EarIndicator(false, fit?.rightGoodSeal, view == SealView.Playing, Modifier.weight(1f))
        }
        Heading(when {
            active -> stringResource(R.string.seal_testing)
            passed -> "Both ear tips fit well"
            fit != null -> "Adjust the fit"
            else -> stringResource(R.string.seal_check_title)
        })
        Explanation(when {
            active -> stringResource(R.string.seal_hold)
            view is SealView.Notice -> stringResource(view.message)
            passed -> "Keep both AirPods in place. You’ll get instructions before the tones begin."
            fit == null -> "Check that left and right match your ears. Adjust each tip until it feels snug and comfortable."
            fit.leftGoodSeal -> stringResource(R.string.seal_adjust_right)
            fit.rightGoodSeal -> stringResource(R.string.seal_adjust_left)
            else -> stringResource(R.string.seal_adjust_tips)
        })
        if (!active && !passed) {
            Explanation("A short music clip plays for up to six seconds at about half volume. LibrePods then tries to restore your previous volume.")
        }
    }
}
