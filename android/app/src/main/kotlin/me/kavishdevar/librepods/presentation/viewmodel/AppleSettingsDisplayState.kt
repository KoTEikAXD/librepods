package me.kavishdevar.librepods.presentation.viewmodel

import me.kavishdevar.librepods.core.bluetooth.aacp.types.ControlCommandIdentifier
import me.kavishdevar.librepods.core.devices.AppleState
import me.kavishdevar.librepods.core.devices.hasSameDisplayValues
import me.kavishdevar.librepods.utils.NativeGameModeController

/**
 * The settings overview does not display packet history, recording progress or sensor diagnostics.
 * Keep those on the full uiState used by their own screens instead of invalidating this whole list.
 * Compare control bytes by value so an unchanged device echo also leaves the overview alone.
 */
internal fun sameAppleSettingsDisplay(previous: AppleUiState, current: AppleUiState): Boolean {
    if (previous.settings != current.settings || previous.metadata != current.metadata ||
        previous.loudSoundReductionWritable != current.loudSoundReductionWritable) return false
    val before = previous.state
    val after = current.state
    return (before.battery === after.battery || before.battery.hasSameDisplayValues(after.battery)) &&
        before.controlSession == after.controlSession &&
        before.sameControlDisplayValues(after) &&
        before.loudSoundReductionEnabled == after.loudSoundReductionEnabled &&
        before.sameSensorDisplayValues(after) &&
        before.customEqReported == after.customEqReported
}

private fun AppleState.sameSensorDisplayValues(other: AppleState): Boolean =
    budRoleRaw == other.budRoleRaw && headTrackingState == other.headTrackingState &&
        sensorStreamingConfig == other.sensorStreamingConfig && hrmState == other.hrmState &&
        currentHeartRate?.bpm == other.currentHeartRate?.bpm

// Only choices rendered by the connected overview. Submenus observe the full device state.
private val overviewControls = arrayOf(
    ControlCommandIdentifier.LISTENING_MODE,
    ControlCommandIdentifier.AUTO_ANC_STRENGTH,
    ControlCommandIdentifier.ALLOW_OFF_OPTION,
    ControlCommandIdentifier.ADAPTIVE_VOLUME_CONFIG,
    ControlCommandIdentifier.CONVERSATION_DETECT_CONFIG,
    ControlCommandIdentifier.CALL_MANAGEMENT_CONFIG,
    ControlCommandIdentifier.MIC_MODE,
    ControlCommandIdentifier.EAR_DETECTION_CONFIG,
    ControlCommandIdentifier.SMART_ROUTING_MODE,
    ControlCommandIdentifier.SLEEP_DETECTION_CONFIG,
    ControlCommandIdentifier.DYNAMIC_END_OF_CHARGE,
)

private fun AppleState.sameControlDisplayValues(other: AppleState): Boolean {
    if (controlStates === other.controlStates && requestedControls === other.requestedControls &&
        liveControlReports === other.liveControlReports) return true
    return overviewControls.all { id ->
        controlStates[id].contentEquals(other.controlStates[id]) &&
            requestedControls[id].contentEquals(other.requestedControls[id]) &&
            (id in liveControlReports) == (id in other.liveControlReports)
    }
}

/** Receiver report counters/timestamps are diagnostic, not settings-overview content. */
internal fun sameGameModeSettingsDisplay(
    before: NativeGameModeController.State,
    after: NativeGameModeController.State,
): Boolean = before.available == after.available && before.active == after.active &&
    before.restoring == after.restoring && before.remoteRestorePending == after.remoteRestorePending &&
    before.issue == after.issue && before.hostSupported == after.hostSupported &&
    before.adaptiveBufferAvailable == after.adaptiveBufferAvailable &&
    before.requestedReceiverTargetMs == after.requestedReceiverTargetMs &&
    before.receiverTargetFeedbackPending == after.receiverTargetFeedbackPending
