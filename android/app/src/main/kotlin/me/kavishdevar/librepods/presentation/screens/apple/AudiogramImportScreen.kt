/* SPDX-License-Identifier: GPL-3.0-or-later */
package me.kavishdevar.librepods.presentation.screens.apple

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.kavishdevar.librepods.R
import me.kavishdevar.librepods.BuildConfig
import me.kavishdevar.librepods.core.bluetooth.att.types.hearingAidSettingsWritable
import me.kavishdevar.librepods.core.bluetooth.att.types.parseHearingAidSettingsResponse
import me.kavishdevar.librepods.core.devices.AppleState
import me.kavishdevar.librepods.core.devices.hearingBackupPair
import me.kavishdevar.librepods.presentation.viewmodel.AppleViewModel
import me.kavishdevar.librepods.presentation.components.primitives.StyledListItem
import me.kavishdevar.librepods.presentation.components.primitives.StyledScaffold
import kotlin.math.log2

@Composable
internal fun AudiogramImportRow(viewModel: AppleViewModel, state: AppleState, fitted: ByteArray?, onClose: () -> Unit) {
    val session = state.controlSession
    val device = viewModel.hearingBackupDevice
    val pair = remember(device, session, state.liveFirmwareMetadata) { state.hearingBackupPair(device.macAddress.value) }
    val target = remember(device, pair, session) {
        pair?.takeUnless { BuildConfig.PRIVATE_AUDIOGRAM_TRIAL }?.let { AudiogramApply(viewModel, it, session) }
    }
    var open by remember(device, session, pair) { mutableStateOf(false) }
    var busy by remember(open) { mutableStateOf(false) }
    fun close() {
        if (!busy) {
            open = false
            onClose()
        }
    }
    StyledListItem(contentText = stringResource(R.string.audiogram_import),
        supportingText = stringResource(R.string.audiogram_sources), onClick = { open = true })
    if (open) Dialog(onDismissRequest = ::close, properties = DialogProperties(
        usePlatformDefaultWidth = false, securePolicy = SecureFlagPolicy.SecureOn, decorFitsSystemWindows = false
    )) {
        AudiogramImportScreen(fitted, target, onBusy = { busy = it }, onClose = ::close)
    }
}

@Composable
internal fun AudiogramImportScreen(
    fitted: ByteArray?, target: AudiogramApply? = null, onBusy: (Boolean) -> Unit = {}, onClose: () -> Unit,
) {
    var draft by remember { mutableStateOf<AudiogramDraft?>(null) }
    var example by remember { mutableStateOf(false) }
    var manual by remember { mutableStateOf(false) }
    val left = remember(manual) { mutableStateMapOf<Int, String>() }
    val right = remember(manual) { mutableStateMapOf<Int, String>() }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    var checking by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val resolver = LocalContext.current.contentResolver
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            loading = true
            error = false
            try {
                draft = withContext(Dispatchers.IO) {
                    require(uri.scheme == "content")
                    requireNotNull(resolver.openInputStream(uri)).use(::readAudiogram)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = true
            } finally {
                loading = false
            }
        }
    }
    val result = draft
    fun back() {
        if (checking) return
        when {
            result != null -> { draft = null; example = false }
            manual -> manual = false
            else -> onClose()
        }
    }
    // Never put values or field state in the activity's saved instance bundle.
    CompositionLocalProvider(LocalSaveableStateRegistry provides null) {
        StyledScaffold(title = stringResource(R.string.audiogram_import), navigateBack = ::back) { top, bottom ->
            key(manual, result) {
                Column(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState())
                    .padding(start = 20.dp, end = 20.dp, top = top + 8.dp, bottom = bottom + 24.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(R.string.audiogram_privacy), style = MaterialTheme.typography.bodyMedium)
                    when {
                        result != null -> {
                            AudiogramReview(result, fitted, example)
                            if (!example) {
                                AudiogramActions(result, fitted, target?.let { it::review }) {
                                    checking = it
                                    onBusy(it)
                                }
                            }
                            OutlinedButton(onClick = onClose, enabled = !checking, modifier = Modifier.fillMaxWidth()) {
                                Text(stringResource(R.string.audiogram_close))
                            }
                        }
                        manual -> AudiogramEntry(left, right) { draft = it }
                        loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                        else -> {
                            Button(onClick = {
                                try {
                                    picker.launch(arrayOf("application/pdf", "application/json", "text/plain"))
                                } catch (_: android.content.ActivityNotFoundException) {
                                    error = true
                                }
                            }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.audiogram_file)) }
                            OutlinedButton(onClick = { manual = true; error = false }, modifier = Modifier.fillMaxWidth()) {
                                Text(stringResource(R.string.audiogram_manual))
                            }
                            if (error) Text(stringResource(R.string.audiogram_invalid), color = MaterialTheme.colorScheme.error)
                            Text(stringResource(R.string.audiogram_pdf_format), style = MaterialTheme.typography.bodyMedium)
                            Text(stringResource(R.string.audiogram_format), style = MaterialTheme.typography.bodySmall)
                            TextButton(onClick = {
                                error = false
                                example = true
                                draft = readAudiogram(EXAMPLE_AUDIOGRAM.byteInputStream())
                            }) { Text(stringResource(R.string.audiogram_demo)) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AudiogramEntry(
    left: MutableMap<Int, String>,
    right: MutableMap<Int, String>,
    onReview: (AudiogramDraft) -> Unit
) {
    val ears = listOf(left, right)
    val labels = listOf(stringResource(R.string.left), stringResource(R.string.right))
    Text(stringResource(R.string.audiogram_instructions), style = MaterialTheme.typography.bodySmall)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Hz", Modifier.width(64.dp))
        for (label in labels) Text(label, Modifier.weight(1f), textAlign = TextAlign.Center)
    }
    for (hz in audiogramHz) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(hz.toString() + if (optionalFrequency(hz)) "*" else "", Modifier.width(64.dp))
            ears.forEachIndexed { index, ear ->
                val field = ear[hz].orEmpty()
                OutlinedTextField(value = field, onValueChange = { if (it.length <= 40) ear[hz] = it },
                    singleLine = true, isError = field.isNotBlank() && manualThreshold(field) == null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, autoCorrectEnabled = false),
                    modifier = Modifier.weight(1f).semantics { contentDescription = labels[index] + " " + hz + " Hz" })
            }
        }
    }
    val l = manualEar(left)
    val r = manualEar(right)
    Button(enabled = l != null && r != null, onClick = {
        if (l != null && r != null) onReview(AudiogramDraft(l, r))
    }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.audiogram_review)) }
}

@Composable
internal fun AudiogramReview(draft: AudiogramDraft, fitted: ByteArray?, example: Boolean) {
    Text(stringResource(if (example) R.string.audiogram_sample_title else R.string.audiogram_review),
        style = MaterialTheme.typography.titleLarge)
    val current = remember(fitted?.toList()) {
        fitted?.takeIf { it.getOrNull(1) == 2.toByte() }?.let(::parseHearingAidSettingsResponse)
    }
    var compare by remember(current) { mutableStateOf(false) }
    val existing = current?.takeIf { compare }
    val dark = MaterialTheme.colorScheme.surface.luminance() < .4f
    val blue = if (dark) Color(0xff84c3ff) else Color(0xff0055ad)
    val red = if (dark) Color(0xffff9a99) else Color(0xffad282b)
    Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("dB HL")
                Text("× " + stringResource(R.string.left), color = blue)
                Text("○ " + stringResource(R.string.right), color = red)
            }
            val grid = MaterialTheme.colorScheme.outlineVariant
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.height(160.dp).width(36.dp), verticalArrangement = Arrangement.SpaceBetween) {
                    for (db in -10..90 step 20) Text(db.toString(), style = MaterialTheme.typography.labelSmall)
                }
                Canvas(Modifier.weight(1f).height(140.dp).padding(horizontal = 6.dp)) {
                    val radius = 4.dp.toPx()
                    fun x(hz: Int) = size.width * log2(hz / 250f) / 5f
                    for (i in 0..5) {
                        val y = size.height * i / 5f
                        drawLine(grid, Offset(0f, y), Offset(size.width, y))
                        val x = size.width * i / 5f
                        drawLine(grid, Offset(x, 0f), Offset(x, size.height))
                    }
                    fun curve(ear: AudiogramEar, color: Color, circle: Boolean, fittedValues: FloatArray?) {
                        fun point(hz: Int, db: Float) = Offset(x(hz), (db + 10) / 100f * size.height)
                        if (fittedValues != null) {
                            val dash = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 3.dp.toPx()))
                            val previous = audiogramHz.mapIndexed { i, hz -> point(hz, fittedValues[i]) }
                            previous.zipWithNext { a, b ->
                                drawLine(color.copy(alpha = .65f), a, b, 1.5.dp.toPx(), pathEffect = dash)
                            }
                        }
                        val points = audiogramHz.map { point(it, ear[it]) }
                        val line = 2.dp.toPx()
                        points.zipWithNext { a, b -> drawLine(color, a, b, line) }
                        for (point in points) {
                            if (circle) drawCircle(color, radius, point, style = Stroke(line))
                            else for (dir in listOf(-1, 1)) {
                                val delta = Offset(radius, dir * radius)
                                drawLine(color, point - delta, point + delta, line)
                            }
                        }
                    }
                    curve(draft.right, red, true, existing?.rightEQ)
                    curve(draft.left, blue, false, existing?.leftEQ)
                }
            }
            // Canvas x coordinates increase from physical left to right, including in RTL.
            Row(Modifier.fillMaxWidth().padding(start = 30.dp), horizontalArrangement = Arrangement.Absolute.SpaceBetween) {
                for (tick in listOf("250", "500", "1k", "2k", "4k", "8k Hz"))
                    Text(tick, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
    if (draft.left.fromPdf) {
        Text(stringResource(R.string.audiogram_pdf_precision), style = MaterialTheme.typography.bodySmall)
        if (draft.noiseLimited)
            Text(stringResource(R.string.audiogram_pdf_noise), style = MaterialTheme.typography.bodySmall)
    }
    if (current != null) TextButton(onClick = { compare = !compare }) {
        Text(stringResource(if (compare) R.string.audiogram_hide else R.string.audiogram_compare))
    }
    if (existing != null) {
        Text(stringResource(R.string.audiogram_difference_count, draft.left.differences(existing.leftEQ),
            draft.right.differences(existing.rightEQ)), style = MaterialTheme.typography.titleSmall)
        Text(stringResource(R.string.audiogram_original), style = MaterialTheme.typography.bodySmall)
    }
    Row(Modifier.fillMaxWidth()) {
        Text("Hz", Modifier.weight(1f))
        Text(stringResource(R.string.left), Modifier.weight(1f), color = blue)
        Text(stringResource(R.string.right), Modifier.weight(1f), color = red)
    }
    audiogramHz.forEachIndexed { index, hz ->
        HorizontalDivider()
        Row(Modifier.fillMaxWidth()) {
            Text(hz.toString(), Modifier.weight(1f))
            for ((ear, baseline) in listOf(draft.left to existing?.leftEQ, draft.right to existing?.rightEQ)) {
                val previous = baseline?.get(index)
                val value = ear.display(ear[hz]) + when {
                    hz in ear.noiseLimited -> "†"
                    ear.estimated(hz) -> "*"
                    else -> ""
                }
                Column(Modifier.weight(1f)) {
                    Text(if (previous == null) value else value + " (" + ear.display(previous) + ")")
                    if (previous != null) ear.difference(hz, previous)?.let {
                        Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
    }
    if (draft.interpolated)
        Text(stringResource(R.string.audiogram_interpolation), style = MaterialTheme.typography.bodySmall)
}

@Composable
internal fun AudiogramActions(
    draft: AudiogramDraft, fitted: ByteArray?,
    review: (suspend (AudiogramDraft, ByteArray) -> AudiogramReviewResult)?,
    onBusy: (Boolean) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var working by remember { mutableStateOf(false) }
    val profile = fitted?.toList()
    var reviewMessage by remember(draft, profile) { mutableIntStateOf(0) }
    var confirmation by remember(draft, profile) { mutableStateOf<AudiogramConfirmation?>(null) }
    // Applying a profile changes its bytes. Keep the write outcome across that readback.
    var outcome by remember(draft) { mutableIntStateOf(0) }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { confirmation = null }
    fun runAction(block: suspend () -> Unit) {
        if (working) return
        working = true
        onBusy(true)
        scope.launch {
            try {
                block()
            } finally {
                working = false
                onBusy(false)
            }
        }
    }
    when {
        working -> LinearProgressIndicator(Modifier.fillMaxWidth())
        outcome != 0 -> Text(stringResource(outcome), style = MaterialTheme.typography.titleMedium)
        review == null || fitted == null || !hearingAidSettingsWritable(fitted) ->
            Text(stringResource(R.string.audiogram_unsupported))
        else -> {
            if (reviewMessage != 0) Text(stringResource(reviewMessage))
            val matched = reviewMessage == R.string.audiogram_already_matches || reviewMessage == R.string.audiogram_matches_saved
            if (!matched) {
                Text(stringResource(R.string.audiogram_scope), style = MaterialTheme.typography.bodySmall)
                Button(modifier = Modifier.fillMaxWidth(), onClick = {
                    val baseline = fitted.copyOf()
                    runAction {
                        val result = review(draft, baseline)
                        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                            confirmation = result.confirmation
                        }
                        reviewMessage = result.message
                    }
                }) { Text(stringResource(R.string.audiogram_check)) }
            }
        }
    }
    confirmation?.let { pending ->
        AlertDialog(
            properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
            onDismissRequest = { confirmation = null },
            title = { Text(stringResource(R.string.audiogram_question)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(R.string.audiogram_difference_count, pending.leftChanges, pending.rightChanges))
                    Text(stringResource(if (pending.replacesSnapshot) R.string.audiogram_replace else R.string.audiogram_saved))
                    if (draft.noiseLimited) Text(stringResource(R.string.audiogram_pdf_noise))
                    if (draft.interpolated) Text(stringResource(R.string.audiogram_interpolation))
                    Text(stringResource(R.string.audiogram_warning))
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (confirmation === pending && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                        confirmation = null
                        runAction {
                            val result = pending.apply()
                            if (result == R.string.audiogram_applied || result == R.string.audiogram_partial) outcome = result
                            else reviewMessage = result
                        }
                    }
                }) { Text(stringResource(R.string.audiogram_apply)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmation = null }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}
