/* SPDX-License-Identifier: GPL-3.0-or-later */
package me.kavishdevar.librepods.core.devices

import android.bluetooth.BluetoothSocket
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import me.kavishdevar.librepods.core.bluetooth.aacp.types.ControlCommandIdentifier.HPS_GAIN_SWIPE
import me.kavishdevar.librepods.core.bluetooth.att.ATTHandle
import me.kavishdevar.librepods.core.bluetooth.att.ATTManager
import me.kavishdevar.librepods.core.bluetooth.att.SpeakerCheckOutcome
import me.kavishdevar.librepods.core.bluetooth.att.types.HearingSelfCheckBaseline
import me.kavishdevar.librepods.core.bluetooth.att.types.SavedHearingDiagnostics
import me.kavishdevar.librepods.core.data.apple.BuddyState

/** A primary can change and return to the same side without replacing the control socket. */
internal class HearingRoute(initial: AppleState) {
    private val ownerGeneration = initial.stemOwnerGeneration
    private val primaryGeneration = initial.stemPrimaryGeneration
    private val primary = initial.budRoleRaw.firstOrNull()
    private val metadata = initial.liveFirmwareMetadata

    fun matches(live: AppleState): Boolean = !live.stemPrimarySwitching &&
        ownerGeneration == live.stemOwnerGeneration && primaryGeneration == live.stemPrimaryGeneration &&
        primary == live.budRoleRaw.firstOrNull() && metadata == live.liveFirmwareMetadata
}

/** Only a real device observation can serve as the baseline for a restore. */
class HearingReading internal constructor(
    val profile: HearingBackup,
    internal val session: Long,
    internal val owner: Any,
    internal val route: HearingRoute,
)

suspend fun AppleDevice.readHearingBackup(session: Long, pair: String): HearingReading? =
    withHearingBackup(session, pair, false) { it.reading() }

/** A verified, re-opened backup and the reviewed reading must refer to the same settings.
 * The restore transaction checks the session and a fresh snapshot again before its single
 * fitting write, then verifies all settings against the target. */
suspend fun AppleDevice.applyAudiogram(
    reviewed: HearingReading, left: FloatArray, right: FloatArray, backup: () -> HearingBackup?,
): HearingRestoreResult = restoreHearingBackup(reviewed, HearingRestore(reviewed.profile) {
    backup()?.let { reviewed.audiogramTarget(it, left, right) }
})

internal fun HearingReading.audiogramTarget(
    backup: HearingBackup, left: FloatArray, right: FloatArray,
): HearingBackup? {
    if (backup.changesFrom(profile).isNotEmpty()) return null
    return profile.withAudiogram(left, right)
}

/** A saved-results read is independent of permission to read or replace a fitting. */
@ConsistentCopyVisibility
data class SavedDiagnosticsTarget internal constructor(
    val pair: String, internal val product: Int, internal val session: Long,
    internal val generation: Long, internal val primary: Int,
) {
    // Only the 9B47 Pro 3 path has a verified local history and calibration model.
    val supportsVentEstimate get() = product == 0x2027
    val supportsSpeakerCheck get() = product == 0x2027
}

private fun AppleMetadata.diagnosticProduct(): Int? = when (model) {
    AirPodsModel.AIRPODS_PRO_2_LIGHTNING -> 0x2014
    AirPodsModel.AIRPODS_PRO_2_USBC -> 0x2024
    AirPodsModel.AIRPODS_4_ANC -> 0x201b
    AirPodsModel.AIRPODS_PRO_3 -> if (publicFirmware == "9B47") 0x2027 else null
    else -> null
}

val AppleMetadata.supportsSavedDiagnostics get() = diagnosticProduct() != null

fun AppleState.savedDiagnosticsTarget(address: String): SavedDiagnosticsTarget? {
    val info = liveFirmwareMetadata ?: return null
    if (controlSession <= 0 || stemPrimarySwitching) return null
    if (AirPodsModel.fromModelNumber(info.modelNumber) != info.model) return null
    val product = info.diagnosticProduct() ?: return null
    val primary = budRoleRaw.firstOrNull()?.takeIf { it in 1..2 } ?: return null
    val pair = info.hearingPairKey(address) ?: return null
    return SavedDiagnosticsTarget(pair, product, controlSession, stemActionGeneration, primary)
}

suspend fun AppleDevice.readSavedHearingDiagnostics(target: SavedDiagnosticsTarget): SavedHearingDiagnostics? =
    withHearingBackup(target.session, target.pair, false) { access ->
        fun permitted() = access.current() && state.value.savedDiagnosticsTarget(macAddress.value) == target
        att.readSavedDiagnostics(target.product, ::permitted)?.takeIf { permitted() }
    }

/** Only this explicit action may queue work. A lost reply can still leave both buds scheduled. */
suspend fun AppleDevice.requestSpeakerCheck(
    target: SavedDiagnosticsTarget,
    resolve: (SpeakerCheckOutcome) -> Unit,
    saveBaseline: (HearingSelfCheckBaseline) -> Boolean,
): SpeakerCheckOutcome {
    if (!target.supportsSpeakerCheck) return SpeakerCheckOutcome.NOT_SENT
    return withHearingBackup(target.session, target.pair, writing = false, caseCheck = true) { access ->
        fun current() = state.value.savedDiagnosticsTarget(macAddress.value) == target && access.current()
        val before = att.readSavedDiagnostics(target.product, ::current) ?: return@withHearingBackup SpeakerCheckOutcome.NOT_SENT
        val owner = att.sessionToken() ?: return@withHearingBackup SpeakerCheckOutcome.NOT_SENT
        if (!att.canRequestSpeakerCheck(owner) || !current()) return@withHearingBackup SpeakerCheckOutcome.NOT_SENT
        if (!saveBaseline(HearingSelfCheckBaseline(before.left.timestamp, before.right.timestamp))) {
            return@withHearingBackup SpeakerCheckOutcome.NOT_SENT
        }
        att.submitSavedSpeakerCheck(owner, ::current, resolve)
    } ?: SpeakerCheckOutcome.NOT_SENT
}

internal suspend fun ATTManager.submitSavedSpeakerCheck(
    owner: Any, current: () -> Boolean, resolve: (SpeakerCheckOutcome) -> Unit,
): SpeakerCheckOutcome {
    val caller = currentCoroutineContext()
    // Keep cancellation in the final socket admission check. Once the baseline is durable,
    // finish recording the bounded request's outcome even if the screen has gone away.
    return withContext(NonCancellable) {
        requestSpeakerCheck(owner) { current() && caller.isActive }.also(resolve)
    }
}

/** Reconnects get a new target. Reading the result never queues another check. */
suspend fun AppleDevice.readSpeakerCheck(target: SavedDiagnosticsTarget): SavedHearingDiagnostics? {
    if (!target.supportsSpeakerCheck) return null
    return withHearingBackup(target.session, target.pair, writing = false, caseCheck = true) { access ->
        fun current() = state.value.savedDiagnosticsTarget(macAddress.value) == target && access.current()
        att.readSavedDiagnostics(target.product, ::current)?.takeIf { current() }
    }
}

suspend fun AppleDevice.restoreHearingBackup(saved: HearingBackup, reviewed: HearingReading): HearingRestoreResult =
    restoreHearingBackup(reviewed, HearingRestore(saved, reviewed.profile))

private suspend fun AppleDevice.restoreHearingBackup(reviewed: HearingReading, restore: HearingRestore): HearingRestoreResult =
    withHearingBackup(reviewed.session, reviewed.profile.pair, true) { access ->
        if (access.socket !== reviewed.owner || !reviewed.route.matches(state.value)) HearingRestoreResult.RECHECK
        else {
            var attempted = false
            var verified = false
            try {
                restore.run(access::read, { attempted = true }, access::apply)
                    .also { verified = it == HearingRestoreResult.RESTORED }
            } finally {
                if (attempted && !verified) updateState { live ->
                    if (live.controlSession == reviewed.session) live.copy(hearingRestoreUnconfirmed = true) else live
                }
            }
        }
    } ?: HearingRestoreResult.RECHECK

val AppleState.awaitingHearingReports: Boolean
    get() = gainSwipeUnconfirmed || boostUnconfirmed || hearingModes.hearingAidRequested != null

private fun AppleState.hearingSettingsSettled(): Boolean {
    if (awaitingHearingReports || hearingModes.pending != null || hearingModes.uncertain != null) return false
    return !accommodationsRequest.pending && accommodationsRequest.requested == null &&
        accommodationsRequest.result != AccommodationsResult.UNCONFIRMED
}

internal fun AppleState.backupReady(writing: Boolean, caseCheck: Boolean = false): Boolean {
    if (!liveWearReport || hearingRestoreUnconfirmed) return false
    if (!localControlPermitted || stemPrimarySwitching || !hearingSettingsSettled()) return false
    if (hrmState != BuddyState.INACTIVE || headTrackingState != BuddyState.INACTIVE) return false
    return listOf(DeviceComponent.LEFT, DeviceComponent.RIGHT).all { side ->
        val status = componentState.singleOrNull { it.component == side }?.status
        status.permitsHearingAccess(writing, caseCheck)
    }
}

private fun ComponentStatus?.permitsHearingAccess(writing: Boolean, caseCheck: Boolean): Boolean = when {
    caseCheck -> !writing && (this == ComponentStatus.OUT_OF_EAR || this == ComponentStatus.IN_CASE)
    writing -> this == ComponentStatus.OUT_OF_EAR
    else -> this == ComponentStatus.OUT_OF_EAR || this == ComponentStatus.IN_EAR
}

internal class HearingAccess(
    private val device: AppleDevice,
    val socket: BluetoothSocket,
    private val session: Long,
    private val pair: String,
    private val writing: Boolean,
    private val publish: (ATTHandle, ByteArray?) -> Unit,
    private val caseCheck: Boolean = false,
) {
    private val att get() = device.att
    private val link get() = device.aacp
    private val state get() = device.state.value
    private val route = HearingRoute(state)
    private var attOwner: Any? = null

    fun current(): Boolean = ownsRoute() && device.idleForStemTest()

    // The seal check has its own guarded player. Its audio must not invalidate its lease.
    fun ownsRoute(): Boolean {
        val live = state
        return live.controlSession == session && session > 0 && route.matches(live) &&
            device.connectionState.value == ConnectionState.CONNECTED &&
            link.captureSettingsSocket() === socket && (attOwner == null || att.ownsSession(attOwner)) &&
            !link.firmwareOperation.value.busy && live.backupReady(writing, caseCheck)
    }

    suspend fun reading(): HearingReading? = read()?.let { HearingReading(it, session, socket, route) }

    suspend fun read(): HearingBackup? {
        val start = state
        if (caseCheck || !current() || start.hearingBackupPair(device.macAddress.value) != pair) return null
        val fitting = att.readCharacteristic(ATTHandle.HEARING_AID, ::current) ?: return null
        if (attOwner == null) attOwner = att.sessionToken() ?: return null
        val transparency = att.readCharacteristic(ATTHandle.TRANSPARENCY, ::current) ?: return null
        val baseline = HearingBackup.capture(pair, start, fitting, transparency) ?: return null
        // Discard a torn snapshot if an independent editor or another host changed either record.
        if (!fitting.contentEquals(att.readCharacteristic(ATTHandle.HEARING_AID, ::current)) ||
            !transparency.contentEquals(att.readCharacteristic(ATTHandle.TRANSPARENCY, ::current)) ||
            !current() || !sameControls(baseline)) return null
        synchronized(link) {
            if (!ownsRoute() || !sameControls(baseline)) return null
            if (!state.hearingAidData.contentEquals(fitting)) publish(ATTHandle.HEARING_AID, fitting)
            if (!state.transparencyData.contentEquals(transparency)) publish(ATTHandle.TRANSPARENCY, transparency)
        }
        return baseline
    }

    private fun sameControls(before: HearingBackup): Boolean {
        val now = HearingBackup.capture(pair, state, before.fitting, before.transparency) ?: return false
        return before.changesFrom(now).isEmpty()
    }

    suspend fun apply(before: HearingBackup, step: HearingRestore.Step, markAttempt: () -> Unit): Boolean {
        fun unchanged() = writing && current() && sameControls(before) &&
            state.hearingAidData.contentEquals(before.fitting) && state.transparencyData.contentEquals(before.transparency)
        if (!unchanged()) return false
        val handle = step.handle
        if (handle != null) {
            val expected = if (handle == ATTHandle.HEARING_AID) before.fitting else before.transparency
            try {
                return att.writeCharacteristic(handle, step.bytes, expected, ::unchanged)
            } finally {
                // Invalidate the editor baseline even on cancellation. read() repopulates it.
                synchronized(link) {
                    if (state.controlSession == session && link.ownsAudioSocket(socket)) publish(handle, null)
                }
            }
        }

        // Send only a validated, single-record change. A successful socket write isn't confirmation.
        lateinit var prior: AppleState
        val caller = currentCoroutineContext()
        val sent = link.sendAudioPacket(socket, step.bytes) {
            check(unchanged())
            caller.ensureActive()
            // A repeated PME report while waiting for the socket predates the source change.
            prior = state
            markAttempt()
        }
        caller.ensureActive()
        if (!sent) return false
        fun confirmed(): Boolean {
            val live = state
            val modes = live.hearingModes
            return when (step.field) {
                HearingChange.ACTIVATION -> modes.hearingRevision > prior.hearingModes.hearingRevision &&
                    modes.hearingReport.contentEquals(step.bytes)
                HearingChange.SOURCE -> modes.confirmsBackupSource(prior.hearingModes, step.bytes)
                HearingChange.DESTINATIONS -> modes.confirmsBackupDestinations(prior.hearingModes, step.bytes)
                HearingChange.GAIN_SWIPE -> live.controlStates[HPS_GAIN_SWIPE] !== prior.controlStates[HPS_GAIN_SWIPE] &&
                    live.controlStates[HPS_GAIN_SWIPE]?.singleOrNull() == step.bytes[7]
                else -> false
            }
        }
        suspend fun awaitReport(ms: Long): Boolean = withTimeoutOrNull(ms) {
            while (current() && !confirmed()) delay(75)
            current() && confirmed()
        } == true
        if (awaitReport(900)) return true
        return current() && link.sendNotificationRequest(socket) && awaitReport(1_800)
    }
}

// Switching the shared source changes the meaning and visibility of the PME curves.
internal fun HearingModes.confirmsBackupSource(before: HearingModes, command: ByteArray) =
    assistRevision > before.assistRevision && assistReport.contentEquals(command) &&
        pmeRevision > before.pmeRevision && pmeReport != null

// A legacy write can change only the curves. Byte 9 is enrollment in the report, selector 2 in the command.
internal fun HearingModes.confirmsBackupDestinations(before: HearingModes, command: ByteArray): Boolean {
    val enrollment = before.pmeReport?.get(9) ?: return false
    return pmeRevision > before.pmeRevision && pmeReport.contentEquals(command.copyOf().apply { this[9] = enrollment })
}
