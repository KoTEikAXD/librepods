/*
    LibrePods - AirPods liberated from Appleâ€™s ecosystem
    Copyright (C) 2025 LibrePods contributors

    This program is free software: you can redistribute it and/or modify
    it under the terms of the GNU General Public License as published by
    the Free Software Foundation, either version 3 of the License, or
    any later version.

    This program is distributed in the hope that it will be useful,
    but WITHOUT ANY WARRANTY; without even the implied warranty of
    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
    GNU General Public License for more details.

    You should have received a copy of the GNU General Public License
    along with this program.  If not, see <https://www.gnu.org/licenses/>.
*/

package me.kavishdevar.librepods.presentation.screens.apple

import androidx.compose.runtime.getValue
import android.content.Context
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.edit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import me.kavishdevar.librepods.presentation.components.primitives.StyledSlider
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt
import android.annotation.SuppressLint
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.layout.LazyLayoutCacheWindow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import me.kavishdevar.librepods.R
import me.kavishdevar.librepods.bluetooth.DeviceSettingsRefreshResult
import me.kavishdevar.librepods.audio.ExperimentalAudioController
import me.kavishdevar.librepods.audio.NativeHeadTrackingState
import me.kavishdevar.librepods.audio.nativeSpatialVersion
import me.kavishdevar.librepods.core.devices.AppleDevice
import me.kavishdevar.librepods.core.devices.AirPodsModel
import me.kavishdevar.librepods.core.devices.supportsSavedDiagnostics
import me.kavishdevar.librepods.core.devices.ConnectionState
import me.kavishdevar.librepods.core.devices.effectiveControl
import me.kavishdevar.librepods.core.devices.listeningMode
import me.kavishdevar.librepods.core.devices.legacyEndCallSinglePress
import me.kavishdevar.librepods.core.devices.supportsCallControls
import me.kavishdevar.librepods.core.bluetooth.aacp.types.ControlCommandIdentifier
import me.kavishdevar.librepods.core.bluetooth.att.ATTHandle
import me.kavishdevar.librepods.core.data.apple.BuddyState
import me.kavishdevar.librepods.core.devices.AirPodsSpecs
import me.kavishdevar.librepods.core.devices.AppleSettings
import me.kavishdevar.librepods.core.devices.effectiveAllowOff
import me.kavishdevar.librepods.core.devices.offListeningModeAvailable
import me.kavishdevar.librepods.core.devices.effectiveEarDetection
import me.kavishdevar.librepods.core.devices.BaseCapability
import me.kavishdevar.librepods.core.devices.DeviceComponent
import me.kavishdevar.librepods.presentation.components.apple.AboutCard
import me.kavishdevar.librepods.presentation.components.apple.AdaptiveAudioStrengthSlider
import me.kavishdevar.librepods.presentation.components.apple.audioSettingsSection
import me.kavishdevar.librepods.presentation.components.apple.BatteryView
import me.kavishdevar.librepods.presentation.components.apple.CallControlSettings
import me.kavishdevar.librepods.presentation.components.apple.connectionSettingsSection
import me.kavishdevar.librepods.presentation.components.apple.conversationPlaybackSection
import me.kavishdevar.librepods.presentation.components.apple.hearingHealthSection
import me.kavishdevar.librepods.presentation.components.apple.supportsEarTipFit
import me.kavishdevar.librepods.presentation.components.apple.NoiseControlSettings
import me.kavishdevar.librepods.presentation.components.apple.PressAndHoldSettings
import me.kavishdevar.librepods.presentation.components.primitives.StyledButton
import me.kavishdevar.librepods.presentation.components.primitives.StyledList
import me.kavishdevar.librepods.presentation.components.primitives.StyledListItem
import me.kavishdevar.librepods.presentation.components.primitives.StyledListSection
import me.kavishdevar.librepods.presentation.components.primitives.styledListItem
import me.kavishdevar.librepods.presentation.components.primitives.styledListSection
import me.kavishdevar.librepods.presentation.components.primitives.styledToggle
import me.kavishdevar.librepods.presentation.components.primitives.StyledListItemOrientation
import me.kavishdevar.librepods.presentation.components.primitives.StyledScaffold
import me.kavishdevar.librepods.presentation.components.primitives.StyledToggle
import me.kavishdevar.librepods.presentation.design.DesignSystem
import me.kavishdevar.librepods.presentation.design.LibrePodsTheme
import me.kavishdevar.librepods.presentation.design.LocalDesignSystem
import me.kavishdevar.librepods.presentation.utils.LocalDebugMode
import me.kavishdevar.librepods.presentation.viewmodel.AppleUiState
import me.kavishdevar.librepods.presentation.viewmodel.AppleViewModel
import me.kavishdevar.librepods.presentation.viewmodel.sameGameModeSettingsDisplay
import me.kavishdevar.librepods.utils.NativeGameModeController
import me.kavishdevar.librepods.utils.NativeGameModePolicy
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged

@Composable
fun AppleSettingsRoute(
    viewModel: AppleViewModel,
    refreshDeviceSettings: suspend (AppleDevice) -> DeviceSettingsRefreshResult,
    navigateBack: (() -> Unit)?,
    navigateToRename: () -> Unit,
    navigateToHearingProtection: () -> Unit,
    navigateToHearingAid: () -> Unit,
    navigateToLeftLongPress: () -> Unit,
    navigateToRightLongPress: () -> Unit,
    navigateToEqualizer: () -> Unit,
    navigateToHeadTracking: () -> Unit,
    navigateToAccessibility: () -> Unit,
    navigateToVersion: () -> Unit,
    navigateToBatteryHealth: () -> Unit,
    navigateToCallControlScreen: (action: String) -> Unit,
    navigateToMicrophoneSettings: () -> Unit,
    navigateToRecordingScreen: () -> Unit,
    navigateToDebugScreen: () -> Unit,
    navigateToHeartRateScreen: () -> Unit,
    navigateToSpatialCalibration: () -> Unit = {},
    navigateToStemControls: () -> Unit = {},
    navigateToSeal: ((guided: Boolean) -> Unit)? = null,
    navigateToDiagnostics: (() -> Unit)? = null,
) {
    val uiState by viewModel.settingsUiState.collectAsState()
    val gameModeController = viewModel.gameModeController
    val gameModeDisplay = remember(gameModeController) {
        (gameModeController?.state ?: MutableStateFlow(NativeGameModeController.State()))
            .distinctUntilChanged(::sameGameModeSettingsDisplay)
    }
    val gameMode by gameModeDisplay.collectAsState(initial = gameModeController?.state?.value
        ?: NativeGameModeController.State())
    val spatialSupported = nativeSpatialVersion && uiState.metadata.model != AirPodsModel.UNKNOWN && supportsNativeSpatialAudio()
    val calibrationSupported = uiState.metadata.model == AirPodsModel.AIRPODS_PRO_3
    val headTrackingController = viewModel.headTrackingController
    val headTracking by (headTrackingController?.state ?:
        remember { MutableStateFlow(NativeHeadTrackingState()) }).collectAsState()
    val connection by viewModel.connectionState.collectAsState()

    AppleSettingsScreen(
        uiState = uiState,
        setControlCommandInt = { id, value ->
            if (id == ControlCommandIdentifier.LISTENING_MODE) viewModel.setListeningModeFromUi(value)
            else viewModel.setControlCommand(id, value)
        },
        setControlCommandBoolean = { id, value -> viewModel.setControlCommand(id, value) },

        writeATTCharacteristic = viewModel::writeATTCharacteristic,

        updateSettings = viewModel::updateSettings,

        disconnect = viewModel::disconnect,

        navigateBack = navigateBack,
        navigateToRename = navigateToRename,
        navigateToHearingProtection = navigateToHearingProtection,
        navigateToHearingAid = navigateToHearingAid,
        navigateToSeal = navigateToSeal.takeIf { supportsEarTipFit(uiState.metadata.model) },
        navigateToDiagnostics = navigateToDiagnostics,
        navigateToLeftLongPress = navigateToLeftLongPress,
        navigateToRightLongPress = navigateToRightLongPress,
        navigateToEqualizer = navigateToEqualizer,
        navigateToHeadTracking = navigateToHeadTracking,
        navigateToAccessibility = navigateToAccessibility,
        navigateToVersion = navigateToVersion,
        navigateToBatteryHealth = navigateToBatteryHealth,
        navigateToStemControls = navigateToStemControls,
        navigateToCallControlScreen = navigateToCallControlScreen,
        navigateToMicrophoneSettings = navigateToMicrophoneSettings,
        navigateToRecordingScreen = navigateToRecordingScreen,
        navigateToHeartRateScreen = navigateToHeartRateScreen,
        navigateToDebugScreen = navigateToDebugScreen,
        gameMode = gameMode,
        spatialAudioSection = if (spatialSupported) nativeSpatialSection(
            viewModel, headTracking, connection == ConnectionState.CONNECTED, calibrationSupported,
            uiState.state.budRoleRaw.firstOrNull(), { headTrackingController?.setEnabled(it) },
            navigateToSpatialCalibration, { motionReadings(viewModel, uiState.state) },
        ) else null,
    )
}

// Compose a fresh set of descriptors on a role or link change. A restartable content
// lambda can otherwise run on an old scope while Compose skips its unchanged children.
@Composable
internal fun nativeSpatialSection(
    viewModel: AppleViewModel,
    headTracking: NativeHeadTrackingState,
    connected: Boolean,
    calibrationSupported: Boolean,
    primary: Int?,
    change: (Boolean) -> Unit,
    setup: () -> Unit,
    readings: @Composable () -> String?,
) = styledListSection("spatial") {
    KeyedRow("spatial-audio", "spatial-audio") { NativeSpatialAudioSetting(viewModel) }
    if (calibrationSupported) {
        KeyedRow("head-tracking", "head-tracking") {
            NativeHeadTrackingSetting(headTracking, connected, change, setup, primary, readings)
        }
        if (headTracking.showTrackingControl) {
            KeyedRow("spatial-calibration", "navigation") {
                styledListItem(contentText = stringResource(if (headTracking.calibrated)
                    R.string.spatial_head_tracking_recalibrate else R.string.spatial_calibration_entry_description),
                    onClick = setup, enabled = connected && !headTracking.audioBusy)
            }
            KeyedRow("head-prediction", "slider") {
                item { _, _ -> HeadPredictionSlider() }
            }
        }
    }
}

private const val PREDICTION_PROPERTY = "audio.spatializer.prediction_duration_ms"
private const val PREDICTION_MODULE_FILE = "/data/adb/modules/airpods_spatial_tweaks/system.prop"
private const val DEFAULT_PREDICTION_MILLIS = 120

@Composable
private fun HeadPredictionSlider() {
    val preferences = LocalContext.current.getSharedPreferences("head_prediction", Context.MODE_PRIVATE)
    var millis by remember {
        mutableFloatStateOf(preferences.getInt("millis", DEFAULT_PREDICTION_MILLIS).toFloat())
    }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    StyledSlider(
        label = "Прогноз поворота головы: ${millis.roundToInt()} мс",
        value = millis,
        onValueChange = { millis = it },
        valueRange = 50f..200f,
        steps = 14,
        independent = true,
        description = status ?: "Больше: меньше отставание, но звук может «перелетать». " +
            "После смены звук прервётся на пару секунд.",
        enabled = !busy,
        onValueChangeFinished = {
            val chosen = millis.roundToInt()
            busy = true
            scope.launch {
                status = if (applyHeadPrediction(chosen) == chosen) {
                    preferences.edit { putInt("millis", chosen) }
                    "Применено: $chosen мс. Выключи и снова включи Head Tracking."
                } else "Не получилось применить. Проверь рут для LibrePods."
                busy = false
            }
        },
    )
}

/**
 * Android reads this property when it creates the head pose controller, so audioserver is restarted.
 * Returns the value Android reports afterwards. [millis] is a number, never user text.
 */
private suspend fun applyHeadPrediction(millis: Int): Int? = runInterruptible(Dispatchers.IO) {
    val command = "R=\$(command -v resetprop || echo /data/adb/ap/bin/resetprop); " +
        "\$R $PREDICTION_PROPERTY $millis; " +
        "[ -f $PREDICTION_MODULE_FILE ] && " +
        "sed -i 's/^$PREDICTION_PROPERTY=.*/$PREDICTION_PROPERTY=$millis/' $PREDICTION_MODULE_FILE; " +
        "killall audioserver; getprop $PREDICTION_PROPERTY"
    try {
        val process = ProcessBuilder("su", "-c", command).start()
        if (process.waitFor(10, TimeUnit.SECONDS)) {
            process.inputStream.bufferedReader().use { it.readText() }.trim().toIntOrNull()
        } else {
            process.destroy()
            null
        }
    } catch (ignored: IOException) {
        null
    }
}

// Prefetch the card with its gap. A standalone spacer otherwise uses a lazy slot
// and can be prefetched in place of the control that is about to come on screen.
private fun LazyListScope.settingsCard(
    key: String, contentType: String = key, gap: Dp = 16.dp, content: @Composable () -> Unit,
) {
    item(key = key, contentType = contentType) {
        Spacer(Modifier.height(gap))
        content()
    }
}

private fun LazyListScope.settingsSection(section: StyledListSection?, gap: Dp = 16.dp) {
    if (section == null || section.rows.isEmpty()) return
    item(key = "spacer_${section.key}", contentType = "styled-list-spacing") { Spacer(Modifier.height(gap)) }
    styledListSection(section)
}

@OptIn(ExperimentalFoundationApi::class)
@SuppressLint("MissingPermission", "UnspecifiedRegisterReceiverFlag")
@Composable
fun AppleSettingsScreen(
    uiState: AppleUiState,

    setControlCommandInt: (ControlCommandIdentifier, Int) -> Unit,
    setControlCommandBoolean: (ControlCommandIdentifier, Boolean) -> Unit,

    writeATTCharacteristic: (ATTHandle, ByteArray) -> Unit,

    updateSettings: (transform: (AppleSettings) -> AppleSettings) -> Unit,

    disconnect: () -> Unit,

    navigateBack: (() -> Unit)?,
    navigateToRename: () -> Unit,
    navigateToHearingProtection: () -> Unit,
    navigateToHearingAid: () -> Unit,
    navigateToLeftLongPress: () -> Unit,
    navigateToRightLongPress: () -> Unit,
    navigateToEqualizer: () -> Unit,
    navigateToHeadTracking: () -> Unit,
    navigateToAccessibility: () -> Unit,
    navigateToVersion: () -> Unit,
    navigateToCallControlScreen: (action: String) -> Unit,
    navigateToMicrophoneSettings: () -> Unit,
    navigateToRecordingScreen: () -> Unit,
    navigateToHeartRateScreen: () -> Unit,
    navigateToDebugScreen: () -> Unit,
    gameMode: NativeGameModeController.State = NativeGameModeController.State(),
    spatialAudioSection: StyledListSection? = null,
    navigateToBatteryHealth: (() -> Unit)? = null,
    navigateToStemControls: (() -> Unit)? = null,
    navigateToSeal: ((guided: Boolean) -> Unit)? = null,
    navigateToDiagnostics: (() -> Unit)? = null,
) {
    val state = uiState.state
    val settings = uiState.settings
    val metadata = uiState.metadata

    val spec = AirPodsSpecs.getSpec(metadata.model)

    val baseCapabilities = spec.baseCapabilities
    val knownModel = metadata.model != AirPodsModel.UNKNOWN
    val openBatteryHealth = navigateToBatteryHealth.takeIf { metadata.model == AirPodsModel.AIRPODS_PRO_3 }

    val debugMode = LocalDebugMode.current

    val adaptiveVolumeCapability = baseCapabilities.contains(BaseCapability.ADAPTIVE_VOLUME)
    val conversationAwarenessCapability = baseCapabilities.contains(BaseCapability.CONVERSATION_AWARENESS)
    val loudSoundReductionCapability = baseCapabilities.contains(BaseCapability.LOUD_SOUND_REDUCTION)
    val gameModeSupported = NativeGameModePolicy.supportsReceiver(metadata)

    val adaptiveVolumeChecked = state.effectiveControl(ControlCommandIdentifier.ADAPTIVE_VOLUME_CONFIG, settings)?.getOrNull(0) == 0x01.toByte()
    val conversationAwarenessChecked = state.effectiveControl(ControlCommandIdentifier.CONVERSATION_DETECT_CONFIG, settings)?.getOrNull(0) == 0x01.toByte()

    val audioSection = audioSettingsSection(
        adaptiveVolumeCapability = adaptiveVolumeCapability,
        conversationAwarenessCapability = conversationAwarenessCapability,
        loudSoundReductionCapability = loudSoundReductionCapability,
        customEqCapability = metadata.model == AirPodsModel.AIRPODS_PRO_3 &&
            ((metadata.firmwareMajor ?: 0) >= 9 || state.customEqReported),
        adaptiveVolumeChecked = adaptiveVolumeChecked,
        onAdaptiveVolumeCheckedChange = { checked ->
            setControlCommandBoolean(
                ControlCommandIdentifier.ADAPTIVE_VOLUME_CONFIG,
                checked
            )
        },
        conversationAwarenessChecked = conversationAwarenessChecked,
        onConversationAwarenessCheckedChange = { checked ->
            setControlCommandBoolean(
                ControlCommandIdentifier.CONVERSATION_DETECT_CONFIG,
                checked
            )
        },
        loudSoundReductionChecked = state.loudSoundReductionEnabled,
        loudSoundReductionEnabled = uiState.loudSoundReductionWritable,
        onLoudSoundReductionCheckedChange = { checked ->
            writeATTCharacteristic(
                ATTHandle.LOUD_SOUND_REDUCTION,
                byteArrayOf(if (checked) 0x01.toByte() else 0x00.toByte())
            )
        },
        navigateToEqualizer = navigateToEqualizer,
        gameModeVisible = (gameModeSupported && (gameMode.hostSupported || gameMode.available)) || settings.nativeGameModeEnabled,
        gameModeEnabled = gameModeSupported && gameMode.available,
        gameModeChecked = settings.nativeGameModeEnabled,
        gameModeDescription = stringResource(nativeGameModeDescription(gameMode, settings.nativeGameModeEnabled)),
        onGameModeChanged = { enabled -> updateSettings { it.copy(nativeGameModeEnabled = enabled) } },
        spatialAudioSection = spatialAudioSection,
        gameModeTargetMs = NativeGameModePolicy.configuredTargetMs(settings.nativeGameReceiverTargetMs),
        onGameModeTargetChanged = { targetMs -> updateSettings { it.copy(nativeGameReceiverTargetMs = targetMs) } },
        gameModeAdaptiveBuffer = settings.nativeGameAdaptiveBuffer.takeIf { gameMode.adaptiveBufferAvailable },
        gameModeActiveTargetMs = gameMode.requestedReceiverTargetMs.takeIf { gameMode.active && it > 0 },
        gameModeTargetFeedback = stringResource(when {
            gameMode.receiverTargetFeedbackPending -> R.string.native_game_mode_target_waiting_feedback
            gameMode.issue == NativeGameModeController.Issue.RETARGET_UNCONFIRMED -> R.string.native_game_mode_retarget_unconfirmed
            else -> R.string.native_game_mode_target_received_feedback
        }),
        onGameModeAdaptiveBufferChanged = { enabled -> updateSettings { it.copy(nativeGameAdaptiveBuffer = enabled) } },
    )
    val playbackSection = if (conversationAwarenessCapability && conversationAwarenessChecked) {
        conversationPlaybackSection(settings, updateSettings)
    } else null

    val hearingSection = hearingHealthSection(
        hasPPECapability = BaseCapability.PPE in baseCapabilities,
        hasHearingAidCapability = BaseCapability.HEARING_AID in baseCapabilities,
        navigateToHearingProtection = navigateToHearingProtection,
        navigateToHearingAid = navigateToHearingAid,
        navigateToSeal = navigateToSeal,
        navigateToDiagnostics = navigateToDiagnostics.takeIf { metadata.supportsSavedDiagnostics },
        hasSpeakerCheck = metadata.model == AirPodsModel.AIRPODS_PRO_3,
    )

    val connectionSection = connectionSettingsSection(
        knownModel = knownModel,
        automaticEarDetectionEnabled = state.effectiveEarDetection(settings),
        onAutomaticEarDetectionChanged = { setControlCommandBoolean(ControlCommandIdentifier.EAR_DETECTION_CONFIG, it) },
        automaticConnectionEnabled = state.effectiveControl(ControlCommandIdentifier.SMART_ROUTING_MODE, settings)?.getOrNull(0) == 0x01.toByte(),
        onAutomaticConnectionChanged = { setControlCommandBoolean(ControlCommandIdentifier.SMART_ROUTING_MODE, it) },
        pauseWhenRemoved = settings.hostAutoPause,
        onPauseWhenRemovedChanged = { enabled -> updateSettings { it.copy(hostAutoPause = enabled) } },
        additionalControls = styledListSection("connection-extras") {
            KeyedRow("island-popup", "toggle") {
                styledToggle(
                    label = stringResource(R.string.show_island_popup),
                    description = stringResource(R.string.show_island_popup_description),
                    checked = settings.showIslandPopup,
                    onCheckedChange = { enabled -> updateSettings { it.copy(showIslandPopup = enabled) } },
                )
            }
            if (BaseCapability.SLEEP_DETECTION in baseCapabilities) {
                val id = ControlCommandIdentifier.SLEEP_DETECTION_CONFIG
                KeyedRow("sleep-detection", "toggle") {
                    styledToggle(
                        label = stringResource(R.string.sleep_detection),
                        checked = state.effectiveControl(id, settings)?.firstOrNull() == 1.toByte(),
                        onCheckedChange = { setControlCommandBoolean(id, it) },
                    )
                }
            }
        },
    )

    val material = LocalDesignSystem.current == DesignSystem.Material
    // Warm a few rows ahead and keep the last couple ready for a change of direction.
    val listState = rememberLazyListState(cacheWindow = remember {
        LazyLayoutCacheWindow(ahead = 240.dp, behind = 160.dp)
    })
    StyledScaffold(
        title = uiState.metadata.name,
        navigateBack = navigateBack
    ) { topPadding, bottomPadding ->
        LazyColumn(
            modifier = Modifier.padding(horizontal = 16.dp),
            state = listState,
            contentPadding = PaddingValues(top = topPadding + 16.dp, bottom = bottomPadding + 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            item(key = "battery", contentType = "battery") {
                BatteryView(
                    batteryList = state.battery,
                    primaryImageRes = spec.primaryImageRes,
                    caseImageRes = spec.caseImageRes,
                    isHeadset = spec.components.any { it.type == DeviceComponent.HEADSET },
                )
            }

            if (openBatteryHealth != null) {
                settingsCard("battery_health", "settings-link", gap = 8.dp) {
                    StyledListItem(
                        contentText = stringResource(R.string.battery_health_title),
                        onClick = openBatteryHealth,
                    )
                }
            }

            if (baseCapabilities.contains(BaseCapability.LISTENING_MODE)) {
                settingsCard("noise_control") {
                    NoiseControlSettings(
                        modifier = Modifier.heightIn(min = 108.dp),
                        showOffListeningMode = state.offListeningModeAvailable(settings, metadata),
                        showAdaptiveMode = BaseCapability.ADAPTIVE_AUDIO in baseCapabilities,
                        noiseControlModeValue = state.listeningMode,
                        onNoiseControlModeChanged = {
                            setControlCommandInt(
                                ControlCommandIdentifier.LISTENING_MODE, it
                            )
                        },
                        adaptiveStrength = state.controlStates[ControlCommandIdentifier.AUTO_ANC_STRENGTH]?.getOrNull(0)?.toInt() ?: 50,
                        requestedAdaptiveStrength = state.requestedControls[ControlCommandIdentifier.AUTO_ANC_STRENGTH]?.firstOrNull()?.toInt(),
                        onAdaptiveStrengthChanged = {
                            setControlCommandInt(
                                ControlCommandIdentifier.AUTO_ANC_STRENGTH, it
                            )
                        }
                    )
                }

                if (material && BaseCapability.ADAPTIVE_AUDIO in baseCapabilities) {
                    item(key = "adaptive_strength", contentType = "adaptive-strength") {
                        AnimatedVisibility(
                            visible = state.listeningMode == 4,
                            enter = remember {
                                fadeIn() + slideInVertically()
                            },
                            exit = remember {
                                fadeOut() + slideOutVertically()
                            }
                        ) {
                            AdaptiveAudioStrengthSlider(
                                adaptiveStrength = state.controlStates[ControlCommandIdentifier.AUTO_ANC_STRENGTH]?.firstOrNull()?.toInt() ?: 50,
                                requestedAdaptiveStrength = state.requestedControls[ControlCommandIdentifier.AUTO_ANC_STRENGTH]?.firstOrNull()?.toInt(),
                                onAdaptiveStrengthChanged = {
                                    setControlCommandInt(ControlCommandIdentifier.AUTO_ANC_STRENGTH, it)
                                },
                                enabled = true
                            )

                            Spacer(modifier = Modifier.height(16.dp))
                        }
                    }
                }
            }

            val allowOffReported = ControlCommandIdentifier.ALLOW_OFF_OPTION in state.liveControlReports
            if (baseCapabilities.contains(BaseCapability.LOUD_SOUND_REDUCTION) &&
                ((metadata.firmwareMajor ?: 0) >= 8 || allowOffReported)) {
                settingsCard("off_listening") {
                    val id = ControlCommandIdentifier.ALLOW_OFF_OPTION
                    StyledToggle(
                        label = stringResource(R.string.off_listening_mode),
                        description = stringResource(R.string.off_listening_mode_description),
                        checked = state.effectiveAllowOff(settings, metadata.modelNumber) == true,
                        onCheckedChange = { setControlCommandBoolean(id, it) }
                    )
                }
            }

            settingsSection(audioSection)
            settingsSection(playbackSection, gap = 12.dp)
            settingsSection(hearingSection)

            if (baseCapabilities.contains(BaseCapability.HRM)) {
                val showAlertDisabledMessage = state.hrmState == BuddyState.INACTIVE && settings.hrmAlertEnabled
                settingsCard("heart_rate", "settings-link") {
                    StyledListItem(
                        contentText = stringResource(R.string.heart_rate),
                        onClick = navigateToHeartRateScreen,
                        supportingText = when {
                            showAlertDisabledMessage -> stringResource(R.string.heart_rate_alerts_disabled_warning)
                            state.hrmState == BuddyState.WAITING -> stringResource(R.string.waiting_ellipsis)
                            else -> state.currentHeartRate?.let { "${it.bpm} bpm" }
                        },
                        orientation = if (showAlertDisabledMessage) StyledListItemOrientation.Vertical else StyledListItemOrientation.Horizontal
                    )
                }
            }

            val useStemControlsMenu = BaseCapability.STEM_CONFIG in baseCapabilities && navigateToStemControls != null
            if (useStemControlsMenu) {
                settingsCard("stem_controls", "settings-link") {
                    StyledListItem(modifier = Modifier.testTag("stem-controls-entry"),
                        contentText = stringResource(R.string.stem_controls_title),
                        supportingText = stringResource(R.string.stem_controls_entry_summary),
                        orientation = StyledListItemOrientation.Vertical,
                        onClick = navigateToStemControls)
                }
            } else if (baseCapabilities.contains(BaseCapability.STEM_CONFIG)) {
                settingsCard("press_hold") {
                    PressAndHoldSettings(
                        leftAction = settings.leftLongPressAction,
                        rightAction = settings.rightLongPressAction,
                        navigateToLeftLongPress = navigateToLeftLongPress,
                        navigateToRightLongPress = navigateToRightLongPress
                    )
                }
            }

            if (!useStemControlsMenu && uiState.metadata.supportsCallControls()) {
                settingsCard("call_control") {
                    CallControlSettings(
                        endCallSinglePress = state.legacyEndCallSinglePress(),
                        navigateToCallControlScreen = navigateToCallControlScreen
                    )
                }
            }

            if (knownModel) settingsCard("microphoneState") {
                val recorderVisible = metadata.modelNumber in ExperimentalAudioController.MICROPHONE_MODELS &&
                    (metadata.firmwareMajor?.let { it >= 8 } ?: true)
                val id = ControlCommandIdentifier.MIC_MODE
                val selectedModeText = when (state.effectiveControl(id, settings)?.firstOrNull()) {
                    0x01.toByte() -> stringResource(R.string.microphone_always_right)
                    0x02.toByte() -> stringResource(R.string.microphone_always_left)
                    else -> stringResource(R.string.microphone_automatic)
                }
                StyledList(title = stringResource(R.string.microphone)) {
                    styledListItem(
                        contentText = stringResource(R.string.microphone_mode),
                        supportingText = selectedModeText,
                        onClick = navigateToMicrophoneSettings,
                    )
                    if (recorderVisible) {
                        styledListItem(
                            contentText = stringResource(R.string.recorder),
                            supportingText = stringResource(R.string.recorder_description),
                            onClick = navigateToRecordingScreen,
                            orientation = StyledListItemOrientation.Vertical,
                        )
                    }
                }
            }

            settingsSection(connectionSection)

            if (knownModel) settingsCard("accessibility") {
                StyledList {
                    if (BaseCapability.HEAD_GESTURES in baseCapabilities) {
                        styledListItem(
                            contentText = stringResource(R.string.head_gestures),
                            supportingText = stringResource(if (settings.headGesturesEnabled) R.string.on else R.string.off),
                            onClick = navigateToHeadTracking,
                        )
                    }
                    styledListItem(contentText = stringResource(R.string.accessibility), onClick = navigateToAccessibility)
                }
            }

            val chargeLimit = ControlCommandIdentifier.DYNAMIC_END_OF_CHARGE
            if (openBatteryHealth == null) {
                settingsCard("dynamic_end_of_charge") {
                    ChargingSettings(
                        optimizedCharge = if (knownModel) state.effectiveControl(chargeLimit, settings)?.firstOrNull() == 1.toByte() else null,
                        optimizedChargeEnabled = knownModel,
                        onOptimizedChargeChanged = { setControlCommandBoolean(chargeLimit, it) },
                        cacheDisconnectedBattery = settings.cacheDisconnectedComponentBattery,
                        onCacheDisconnectedBatteryChanged = { enabled ->
                            updateSettings { it.copy(cacheDisconnectedComponentBattery = enabled) }
                        },
                    )
                }
            }

            settingsCard("about", gap = 32.dp) {
                AboutCard(
                    modelName = metadata.modelName,
                    actualModel = metadata.modelNumber,
                    serialNumbers = listOf(metadata.serialNumber, metadata.leftSerialNumber, metadata.rightSerialNumber),
                    version = metadata.publicFirmware,
                    navigateToVersion = navigateToVersion,
                    firmwareUpdates = knownModel,
                    deviceName = metadata.name,
                    navigateToRename = navigateToRename,
                )
            }

            settingsCard("disconnect_button") {
                StyledButton(
                    onClick = disconnect,
                    backdrop = rememberLayerBackdrop(),
                    isInteractive = false,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                ) {
                    Text(
                        text = stringResource(R.string.disconnect),
                        style = MaterialTheme.typography.bodyMedium,
                        textAlign = TextAlign.Start,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            if (debugMode) {
                settingsCard("debug_button", "settings-link") {
                    StyledListItem(
                        contentText = "debug",
                        onClick = navigateToDebugScreen
                    )
                }
            }
        }
    }
}

internal fun nativeGameModeDescription(state: NativeGameModeController.State, enabled: Boolean): Int = when {
    enabled && !state.active && state.issue in setOf(
        NativeGameModeController.Issue.REQUEST_FAILED,
        NativeGameModeController.Issue.REPORT_UNCONFIRMED,
        NativeGameModeController.Issue.CLOCK_UNCONFIRMED,
        NativeGameModeController.Issue.RESTORE_UNCONFIRMED,
        NativeGameModeController.Issue.OWNER_LOST) -> R.string.native_game_mode_start_failed
    state.restoring -> if (enabled) R.string.native_game_mode_starting else R.string.native_game_mode_stopping
    state.issue == NativeGameModeController.Issue.RESTORE_UNCONFIRMED ||
        (state.remoteRestorePending && !state.active && state.issue in setOf(
            NativeGameModeController.Issue.REQUEST_FAILED,
            NativeGameModeController.Issue.REPORT_UNCONFIRMED,
            NativeGameModeController.Issue.CLOCK_UNCONFIRMED,
            NativeGameModeController.Issue.OWNER_LOST)) -> R.string.native_game_mode_restore_failed
    !state.available -> R.string.native_game_mode_unavailable
    else -> when (state.issue) {
        NativeGameModeController.Issue.WAITING_FOR_AUDIO -> R.string.native_game_mode_waiting
        NativeGameModeController.Issue.WAITING_FOR_TIMING -> R.string.native_game_mode_waiting_timing
        NativeGameModeController.Issue.RETARGET_UNCONFIRMED -> R.string.native_game_mode_retarget_unconfirmed
        NativeGameModeController.Issue.REQUEST_FAILED,
        NativeGameModeController.Issue.REPORT_UNCONFIRMED,
        NativeGameModeController.Issue.CLOCK_UNCONFIRMED -> R.string.native_game_mode_description
        NativeGameModeController.Issue.NONE -> if (enabled && !state.active) R.string.native_game_mode_starting
            else R.string.native_game_mode_description
        else -> R.string.native_game_mode_unavailable
    }
}

@Preview(name = "Apple")
@Composable
fun AppleSettingsScreenPreviewApple() {
    LibrePodsTheme(
        designSystem = DesignSystem.Apple
    ) {
        Box(
            modifier = Modifier
                .background(MaterialTheme.colorScheme.surfaceContainer)
        ) {
            AppleSettingsScreen(
                uiState = AppleUiState(),

                setControlCommandInt = { _, _ -> },
                setControlCommandBoolean = { _, _ -> },
                writeATTCharacteristic = { _, _ -> },

                updateSettings = { _ -> },

                disconnect = {},

                navigateBack = null,
                navigateToRename = {},
                navigateToHearingProtection = {},
                navigateToHearingAid = {},
                navigateToLeftLongPress = {},
                navigateToRightLongPress = {},
                navigateToEqualizer = {},
                navigateToHeadTracking = {},
                navigateToAccessibility = {},
                navigateToVersion = {},
                navigateToCallControlScreen = {},
                navigateToMicrophoneSettings = {},
                navigateToRecordingScreen = {},
                navigateToHeartRateScreen = {},
                navigateToDebugScreen = {}
            )
        }
    }
}


@Preview(name = "Material")
@Composable
fun AppleSettingsScreenPreviewMaterial() {
    LibrePodsTheme(
        designSystem = DesignSystem.Material
    ) {
        Box(
            modifier = Modifier
                .background(MaterialTheme.colorScheme.surfaceContainer)
        ) {
            AppleSettingsScreen(
                uiState = AppleUiState(),

                setControlCommandInt = { _, _ -> },
                setControlCommandBoolean = { _, _ -> },
                writeATTCharacteristic = { _, _ -> },

                updateSettings = { _ -> },

                disconnect = {},

                navigateBack = null,
                navigateToRename = {},
                navigateToHearingProtection = {},
                navigateToHearingAid = {},
                navigateToLeftLongPress = {},
                navigateToRightLongPress = {},
                navigateToEqualizer = {},
                navigateToHeadTracking = {},
                navigateToAccessibility = {},
                navigateToVersion = {},
                navigateToCallControlScreen = {},
                navigateToMicrophoneSettings = {},
                navigateToRecordingScreen = {},
                navigateToHeartRateScreen = {},
                navigateToDebugScreen = {}
            )
        }
    }
}
