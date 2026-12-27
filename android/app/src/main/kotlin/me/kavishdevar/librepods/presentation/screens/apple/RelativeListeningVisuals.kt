/* SPDX-License-Identifier: GPL-3.0-or-later */
package me.kavishdevar.librepods.presentation.screens.apple

import android.os.SystemClock
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.delay
import me.kavishdevar.librepods.core.R as CoreR
import me.kavishdevar.librepods.presentation.components.primitives.MaterialButtonStyle
import me.kavishdevar.librepods.presentation.components.primitives.StyledButton
import me.kavishdevar.librepods.utils.ListeningPhase
import me.kavishdevar.librepods.utils.RelativeListening

@Composable
internal fun ListeningInstructions(right: Boolean) {
    val bud = if (right) CoreR.drawable.img_airpods_pro_3_right else CoreR.drawable.img_airpods_pro_3_left
    Image(painterResource(bud), null, Modifier.fillMaxWidth().height(116.dp))
    Text(if (right) "Left ear complete" else "Listen with your left ear first",
        style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
    Text(if (right) "Keep both AirPods in. You’ll hear the next tones in your right ear."
        else "Tap once per group of three, even if you hear just one beep. “Tap received” confirms your touch.",
        style = MaterialTheme.typography.bodyLarge)
    Text(if (right) "Tap once per group, even for one beep. Stay still and wait through the silent gaps."
        else "Allow about 4–5 minutes per ear. Tones change in pitch and volume. Wait through silence without tapping. " +
            "Near the end, we’ll check five pitches again.",
        color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (!right) {
        Text("Start with media volume between 9 and 16 out of 25. LibrePods uses hearing-test mode at 9/25, " +
            "then tries to restore your volume. Stop if uncomfortable.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text("This uncalibrated comparison can’t measure hearing loss or change your hearing profile.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun ListeningTarget(
    modifier: Modifier, right: Boolean, heard: (Long) -> Unit, stop: () -> Unit,
    phase: ListeningPhase = ListeningPhase.LISTENING,
) {
    val listening = phase == ListeningPhase.LISTENING
    // Acknowledge contact, never the scoring decision. Gaps and silent controls look identical.
    var taps by remember(right, listening) { mutableIntStateOf(0) }
    val press by rememberUpdatedState<(Long) -> Unit> { time ->
        taps++
        heard(time)
    }
    val prompt = when (phase) {
        ListeningPhase.PREPARING -> "Preparing your AirPods…"
        ListeningPhase.QUIET -> "Stay still while we check the room"
        ListeningPhase.LISTENING -> "Tap once per group of tones"
        ListeningPhase.PAUSED_NOISE -> "Paused for noise. We’ll resume when it’s quiet."
        ListeningPhase.FINISHING -> "Finishing the check…"
    }
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        val target = Modifier.fillMaxWidth().weight(1f)
        BoxWithConstraints(if (listening) target.responseInput { press(it) } else target) {
            // On short displays the labels can consume the entire height before the ring is measured.
            val sideBySide = maxHeight < 240.dp && maxWidth >= 440.dp
            val earLabel: @Composable () -> Unit = {
                Text(if (right) "Right ear" else "Left ear", style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold)
            }
            Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                if (!sideBySide) earLabel()
                Row(Modifier.weight(1f).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                        ListeningRing(Modifier.matchParentSize(), listening)
                        if (taps > 0) TapReceipt(taps)
                    }
                    if (sideBySide) Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                        earLabel()
                        Text(prompt, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge)
                    }
                }
                if (!sideBySide) {
                    Text(prompt, modifier = Modifier.widthIn(max = 320.dp).padding(bottom = 16.dp),
                        textAlign = TextAlign.Center, style = MaterialTheme.typography.headlineSmall)
                    Spacer(Modifier.weight(.28f))
                }
            }
        }
        StyledButton(onClick = stop, modifier = Modifier.widthIn(max = 360.dp).fillMaxWidth().heightIn(min = 54.dp),
            materialButtonStyle = MaterialButtonStyle.Tonal) { Text("Stop", fontWeight = FontWeight.SemiBold) }
    }
}

// Score the original press time even if a finger stays down past the end of the group.
private fun Modifier.responseInput(press: (Long) -> Unit): Modifier = this
    .pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown()
            down.consume()
            press(down.uptimeMillis)
        }
    }
    .semantics(mergeDescendants = true) {
        role = Role.Button
        onClick("Heard a tone") {
            press(SystemClock.uptimeMillis())
            true
        }
    }
    .onKeyEvent { event ->
        when (event.key) {
            Key.Enter, Key.NumPadEnter, Key.DirectionCenter, Key.Spacebar -> {
                if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) {
                    press(event.nativeKeyEvent.eventTime)
                }
                true
            }
            else -> false
        }
    }
    .focusable()

@Composable
private fun TapReceipt(tap: Int) {
    val scale = remember(tap) { Animatable(.9f) }
    var visible by remember(tap) { mutableStateOf(true) }
    LaunchedEffect(scale) {
        scale.animateTo(1f, tween(110))
        delay(530)
        visible = false
    }
    if (visible) {
        Text(
            "Tap received",
            modifier = Modifier.graphicsLayer { scaleX = scale.value; scaleY = scale.value }
                .background(Color(0xFF0061BE), CircleShape)
                .padding(horizontal = 18.dp, vertical = 10.dp),
            color = Color.White, textAlign = TextAlign.Center,
            style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
        )
    }
}

// This motion follows the display clock only. A silent interval must look exactly like a tone.
@Composable
private fun ListeningRing(modifier: Modifier, animate: Boolean) {
    val turn = if (animate) rememberInfiniteTransition(label = "Listening").animateFloat(
        initialValue = 0f, targetValue = (2 * PI).toFloat(),
        animationSpec = infiniteRepeatable(tween(7400, easing = LinearEasing)), label = "Ring",
    ) else null
    val directions = remember {
        Array(168) { i ->
            val angle = 2 * PI * i / 168
            Offset(cos(angle).toFloat(), sin(angle).toFloat())
        }
    }
    val ink = remember { Brush.sweepGradient(listOf(Color(0xFF167CF7), Color(0xFF32C7CF),
        Color(0xFF339CFB), Color(0xFF35CFD5), Color(0xFF167CF7))) }
    Canvas(modifier) {
        val radius = minOf(size.minDimension * .39f, 130.dp.toPx())
        if (radius < 24.dp.toPx()) return@Canvas
        val t = turn?.value ?: 0f
        directions.forEachIndexed { index, direction ->
            val angle = index * (2 * PI).toFloat() / directions.size
            val wave = .058f + .029f * sin(3 * angle + t) + .015f * cos(5 * angle - t * 2)
            val extent = if (animate) wave else .023f
            val arm = direction * radius
            drawLine(ink, center + arm * (1f - extent), center + arm * (1f + extent),
                strokeWidth = radius * .021f, cap = StrokeCap.Round)
        }
    }
}

@Composable
internal fun ListeningResults(left: RelativeListening.Ear, right: RelativeListening.Ear) {
    val data = remember(left, right) { left.readings().zip(right.readings()) }
    val checks = remember(left, right) { left.confirmations.zip(right.confirmations) }
    Text("Both ears complete", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
    Text("These estimates show digital tone levels. Hearing thresholds in dB HL require calibration. " +
        "This test doesn’t write to your hearing profile.",
        color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (!left.streamObserverAvailable || !right.streamObserverAvailable) {
        Text("This phone couldn’t check for Bluetooth encoder interruptions during the whole test.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (left.maskedGroups + right.maskedGroups > 0) {
        Text("Background noise may have masked some tones. The test counted ${left.maskedGroups} " +
            "groups with noise on the left and ${right.maskedGroups} on the right.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Text("Estimated levels (dBFS)", style = MaterialTheme.typography.titleMedium)
    Column {
        LevelRow("Hz", "Left", "Right")
        HorizontalDivider()
        data.forEach { (l, r) ->
            LevelRow(l.hz.toString(), l.displayLevel(), r.displayLevel())
        }
    }
    if ((data + checks).any { (l, r) -> l.peak == null || r.peak == null }) {
        Text("A dash means the responses varied or there wasn’t enough evidence within the tested range.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Text("Repeat checks (dBFS)", style = MaterialTheme.typography.titleMedium)
    Text("We tested five pitches again in each ear. A repeat level matches if it’s within 6 dB " +
        "of that ear’s estimate before rounding.",
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Column {
        LevelRow("Hz", "Left", "Right")
        HorizontalDivider()
        checks.forEach { (l, r) ->
            Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.padding(vertical = 6.dp)) {
                Text(l.hz.toString(), Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                CheckLevel(left, l)
                CheckLevel(right, r)
            }
        }
    }
    Text("Estimates (CSV)", style = MaterialTheme.typography.titleMedium)
    if (left.maskedFit || right.maskedFit) {
        Text("An ok_noise row means noise may have affected the estimate for that ear. The model uses several pitches together.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Text("Select and copy the estimates before leaving. The CSV omits the repeat checks.",
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    SelectionContainer {
        Text(remember(left, right) { RelativeListening.csv(left, right) },
            style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
    }
}

private fun RelativeListening.Point.displayLevel() = peak?.let { String.format(Locale.ROOT, "%.1f", it) } ?: "—"

@Composable
private fun RowScope.CheckLevel(ear: RelativeListening.Ear, check: RelativeListening.Point) {
    val agrees = ear.agrees(check.hz)
    val label = when {
        check.status == RelativeListening.Status.ABOVE -> "Above range"
        check.status == RelativeListening.Status.BELOW -> "Below range"
        check.hz in ear.limitedBands -> "At test limit"
        agrees && ear.maskedFit -> "Match with noise"
        agrees -> "Match"
        check.peak == null -> "No reading"
        ear.readings().none { it.hz == check.hz && it.peak != null } -> "No estimate"
        else -> "Over 6 dB off"
    }
    Column(Modifier.weight(1f), horizontalAlignment = Alignment.End) {
        Text(check.displayLevel())
        Text(label, textAlign = TextAlign.End, style = MaterialTheme.typography.labelMedium,
            color = if (agrees) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error)
        if (ear.maskedCheck(check.hz)) {
            Text("Noisy repeat", textAlign = TextAlign.End, style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
private fun LevelRow(hz: String, left: String, right: String) {
    Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.padding(vertical = 6.dp)) {
        Text(hz, Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
        Text(left, Modifier.weight(1f), textAlign = TextAlign.End)
        Text(right, Modifier.weight(1f), textAlign = TextAlign.End)
    }
}
