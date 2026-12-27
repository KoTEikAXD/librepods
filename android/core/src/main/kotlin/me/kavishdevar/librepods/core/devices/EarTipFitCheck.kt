/* SPDX-License-Identifier: GPL-3.0-or-later */
package me.kavishdevar.librepods.core.devices

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import me.kavishdevar.librepods.core.bluetooth.aacp.EarTipFit
import me.kavishdevar.librepods.core.bluetooth.aacp.MeterFeed
import me.kavishdevar.librepods.core.bluetooth.aacp.MeterReadiness
import me.kavishdevar.librepods.core.bluetooth.aacp.MeterSource
import me.kavishdevar.librepods.core.bluetooth.aacp.types.AudioSourceType
import me.kavishdevar.librepods.core.bluetooth.aacp.types.ControlCommandIdentifier.LISTENING_MODE
import me.kavishdevar.librepods.core.bluetooth.att.SilentModeResult
import kotlin.coroutines.coroutineContext

// Use the stricter wear policy without requesting any changes to the fitting.
fun AppleState.readyForHearingBench() = backupReady(writing = true) &&
    !microphoneState.isActive && !recordingState.isRecording

suspend fun AppleDevice.withHearingBench(
    session: Long, pair: String, run: suspend (owns: () -> Boolean) -> Boolean,
): Boolean = withHearingBackup(session, pair, false) { access ->
    fun allowed() = access.ownsRoute() && state.value.readyForHearingBench() &&
        state.value.hearingBackupPair(macAddress.value) == pair && !aacp.isMicrophoneRequested()
    allowed() && run(::allowed)
} ?: false

fun AppleState.wearingBothForFit(): Boolean = liveWearReport &&
    componentState.singleOrNull { it.component == DeviceComponent.LEFT }?.status == ComponentStatus.IN_EAR &&
    componentState.singleOrNull { it.component == DeviceComponent.RIGHT }?.status == ComponentStatus.IN_EAR

// Match HearingRoute. A real handoff or bud swap invalidates a measurement even if
// it reverses between observations. Rearming the stem buttons on A2DP start does not.
val AppleState.fitPrimaryGeneration: Long?
    get() = (stemOwnerGeneration + stemPrimaryGeneration).takeIf {
        !stemPrimarySwitching && (budRoleRaw.firstOrNull() ?: 0) in 1..2
    }

private fun AppleState.sameModeAs(start: AppleState) =
    controlStates[LISTENING_MODE].contentEquals(start.controlStates[LISTENING_MODE])

// A remove/reseat can finish before the next UI frame, even during volume cleanup.
internal fun AppleState.sameGuidedWear(session: Long, guidedWear: Long) =
    controlSession == session && guidedWearGeneration == guidedWear

private fun AppleState.sameOtherSettings(start: AppleState) =
    sameGuidedWear(start.controlSession, start.guidedWearGeneration) &&
    !microphoneState.isActive && !recordingState.isRecording &&
        customEq == start.customEq && requestedCustomEq == null &&
        hearingModes.mediaAssistSelected == start.hearingModes.mediaAssistSelected &&
        hearingModes.hearingAidSelected == start.hearingModes.hearingAidSelected &&
        LISTENING_MODE !in requestedControls

private fun AppleState.noSpeechSince(start: AppleState) =
    conversationAwarenessSequence == start.conversationAwarenessSequence &&
        conversationAwarenessState !in 1..3

internal fun AppleState.stableListeningSince(start: AppleState) =
    sameModeAs(start) && sameOtherSettings(start) && noSpeechSince(start)

// Speech invalidates the entire trial. After speech ends the original route can
// still restore its own volume, subject to the player's independent AVRCP checks.
class ListeningGuard internal constructor(
    private val start: AppleState,
    private val matchesTestMode: (AppleState) -> Boolean = { false },
    private val current: () -> AppleState?,
) {
    private enum class Phase { ENTRY, ORIGINAL, TEMPORARY, RESTORING, RESTORED }
    @Volatile private var phase = Phase.ENTRY

    private fun allowedMode(): Phase? {
        val live = current() ?: return null
        if (live.stableListeningSince(start)) return Phase.ORIGINAL
        if (!live.sameOtherSettings(start) || !live.noSpeechSince(start) || !matchesTestMode(live)) return null
        return Phase.TEMPORARY
    }

    fun canPlay(): Boolean {
        val observed = allowedMode() ?: return false
        return when (val expected = phase) {
            Phase.ENTRY -> true
            Phase.ORIGINAL, Phase.TEMPORARY -> observed == expected
            Phase.RESTORED -> observed == Phase.ORIGINAL
            Phase.RESTORING -> false
        }
    }

    // The automatic transition may arrive during silent warmup. Once tones start,
    // even a return to the original mode invalidates a trial in the learned mode.
    fun beginTones(): Boolean {
        if (phase != Phase.ENTRY) return false
        phase = allowedMode() ?: return false
        return true
    }

    internal fun tonesStarted() = phase == Phase.ORIGINAL || phase == Phase.TEMPORARY

    // ATT has already attempted Off. The separate AACP report can arrive later.
    // Fail closed on timeout, a handoff, or any unrelated settings change.
    internal suspend fun finishMode() {
        val previous = phase
        phase = Phase.RESTORING
        repeat(16) { attempt ->
            val live = current() ?: return
            if (!live.sameOtherSettings(start)) return
            if (live.sameModeAs(start)) {
                phase = Phase.RESTORED
                return
            }
            if (previous == Phase.ORIGINAL || !matchesTestMode(live)) return
            if (attempt < 15) delay(100)
        }
    }

    private fun AppleState.originalSettings() = (phase == Phase.ENTRY || phase == Phase.RESTORED) &&
        sameModeAs(start) && sameOtherSettings(start)

    fun canRestore(): Boolean {
        val live = current() ?: return false
        if (!live.originalSettings()) return false
        return when (live.conversationAwarenessState) {
            4, 6, 7, 8, 9, 10 -> true
            0 -> live.conversationAwarenessSequence == start.conversationAwarenessSequence
            else -> false
        }
    }

    suspend fun awaitSpeechEnd(): Boolean {
        repeat(15) {
            val live = current() ?: return false
            if (!live.originalSettings()) return false
            if (live.conversationAwarenessState !in 1..3) return canRestore()
            delay(100)
        }
        return canRestore()
    }
}

enum class ListeningResult { COMPLETE, BUSY, MODE, SENSOR, TONE_INFO, INTERRUPTED }

// After a notification, the AirPods can still report MEDIA for a moment after
// Android releases its player. Wait only before entry. Never retry a mode write.
internal suspend fun awaitListeningIdle(source: () -> AudioSourceType, idle: () -> Boolean): Boolean {
    repeat(11) { attempt ->
        when (source()) {
            AudioSourceType.NONE -> if (idle()) return true
            AudioSourceType.MEDIA -> Unit
            else -> return false
        }
        if (attempt < 10) delay(100)
    }
    return false
}

/** One ear per verified mode session. The AirPods supply SPL0 without a host timer. */
suspend fun AppleDevice.withRelativeListening(
    session: Long, pair: String, primary: Long, guidedWear: Long,
    run: suspend (ListeningGuard, PlaybackMeterMode) -> Boolean,
): ListeningResult {
    if (!state.value.sameGuidedWear(session, guidedWear)) return ListeningResult.INTERRUPTED
    val idle = withContext(Dispatchers.IO) {
        awaitListeningIdle({ state.value.audioSource.type }, ::idleForStemTest)
    }
    if (!idle) return ListeningResult.BUSY
    return listenWhenIdle(session, pair, primary, guidedWear, run)
}

private fun AppleDevice.matchesListeningFit(live: AppleState, primary: Long) =
    live.fitPrimaryGeneration == primary && live.wearingBothForFit() && !aacp.isMicrophoneRequested()

private suspend fun AppleDevice.listenWhenIdle(
    session: Long, pair: String, primary: Long, guidedWear: Long,
    run: suspend (ListeningGuard, PlaybackMeterMode) -> Boolean,
): ListeningResult = withHearingBackup(session, pair, false) { access ->
    val start = state.value
    if (!start.sameGuidedWear(session, guidedWear) || start.hearingBackupPair(macAddress.value) != pair)
        return@withHearingBackup ListeningResult.INTERRUPTED
    val sensors = aacp.noiseSession(session) ?: return@withHearingBackup ListeningResult.SENSOR
    if (!att.modeIsOff { access.current() && state.value.wearingBothForFit() }) return@withHearingBackup ListeningResult.MODE
    // Require the tone declaration before the player primes the route or lowers media volume.
    val owner = att.listeningSessionToken() ?: return@withHearingBackup ListeningResult.TONE_INFO
    val guard = ListeningGuard(start, aacp::matchesTestMode) {
        state.value.takeIf { live ->
            access.ownsRoute() && att.ownsSession(owner) && aacp.noiseSession(session) === sensors &&
                matchesListeningFit(live, primary)
        }
    }
    var started = false
    val complete = sensors.withListeningNoise { expected ->
        started = true
        val mode = PlaybackMeterMode(
            { guard.canPlay() && sensors.noiseReady(expected, ownPlayback = true) },
            { synchronized(sensors) { sensors.currentSplNoise()?.takeIf { it.sameProvider(expected) } } },
            { allowed, monitor ->
                aacp.duringAcousticCheck(access.socket) {
                    try {
                        att.withSilentMode(allowed, guard::tonesStarted, monitor)
                    } finally {
                        withContext(NonCancellable) { guard.finishMode() }
                    }
                } ?: SilentModeResult.UNAVAILABLE
            }, att::modeIsOff,
            noise = { sensors.listeningNoise(expected, it) },
            roomValid = { from, through -> sensors.listeningRoomValid(expected, from, through) },
        )
        guard.measure(mode, run)
    }
    when {
        complete -> ListeningResult.COMPLETE
        !started -> ListeningResult.SENSOR
        else -> ListeningResult.INTERRUPTED
    }
} ?: ListeningResult.BUSY

private suspend fun ListeningGuard.measure(
    mode: PlaybackMeterMode, run: suspend (ListeningGuard, PlaybackMeterMode) -> Boolean,
): Boolean = try {
    canPlay() && run(this, mode) && mode.completed && canPlay()
} finally {
    mode.close()
}

/** Check only the band timer. No playback, volume adjustment, fitting access or test-mode command. */
suspend fun AppleDevice.checkMeterReadiness(session: Long, pair: String): MeterReadiness =
    withHearingBackup(session, pair, false) { access ->
        val sensors = aacp.noiseSession(session) ?: return@withHearingBackup null
        if (state.value.hearingBackupPair(macAddress.value) != pair) return@withHearingBackup null
        sensors.checkMeterReadiness {
            val live = state.value
            access.ownsRoute() && live.wearingBothForFit() && !live.microphoneState.isActive &&
                !live.recordingState.isRecording && !aacp.isMicrophoneRequested() &&
                aacp.noiseSession(session) === sensors
        }
    } ?: MeterReadiness(MeterReadiness.Status.BLOCKED)

// An ordinary check has no player. Only the private comparison supplies one.
// Neither path reads or writes a fitting or switches hearing-test mode.
suspend fun AppleDevice.checkHostMeter(
    session: Long, pair: String, compare: (suspend (MeterFeed) -> Unit)? = null,
    source: MeterSource = MeterSource.BANDS, room: Boolean = false, eightKhz: Boolean = false,
): String =
    withHearingBackup(session, pair, false) { access ->
        val sensors = aacp.noiseSession(session) ?: return@withHearingBackup null
        if (state.value.hearingBackupPair(macAddress.value) != pair) return@withHearingBackup null
        if (eightKhz && !att.modeIsOff { access.ownsRoute() && idleForStemTest() })
            return@withHearingBackup "Couldn’t verify that hearing-test mode is off."
        sensors.checkHostMeter(compare, source, room, eightKhz = eightKhz) {
            access.ownsRoute() && state.value.wearingBothForFit() &&
                !state.value.microphoneState.isActive && !state.value.recordingState.isRecording &&
                !aacp.isMicrophoneRequested()
        }
    } ?: "Wear both AirPods, check the connection and pause audio."

// Speech can finish during setup or between two samples of the playback guard.
internal fun AppleState.fitAudioClearSince(initial: AppleState) =
    !microphoneState.isActive && !recordingState.isRecording &&
        initial.conversationAwarenessState !in 1..3 && noSpeechSince(initial)

/**
 * Reserve the same idle, direct control session as the hearing settings reader.
 * No fitting reads/writes or hearing-test mode. The player holds a verified silent
 * route until the buds accept Start, and stops when the exchange returns.
 */
suspend fun AppleDevice.checkEarTipFit(
    session: Long,
    pair: String,
    primaryGeneration: Long? = state.value.fitPrimaryGeneration,
    player: suspend (exchange: suspend (start: suspend () -> Unit) -> Unit) -> Unit,
): EarTipFit.Result? = withHearingBackup(session, pair, false) { access ->
    val initial = state.value
    if (primaryGeneration == null || initial.hearingBackupPair(macAddress.value) != pair) return@withHearingBackup null
    fun current(): Boolean {
        val live = state.value
        return access.ownsRoute() && live.fitPrimaryGeneration == primaryGeneration && live.wearingBothForFit() &&
            live.fitAudioClearSince(initial) && !aacp.isMicrophoneRequested()
    }
    if (!att.sealModeReady(::current)) return@withHearingBackup null
    guardedSealCheck(::current) {
        var result: EarTipFit.Result? = null
        var attempted = false
        player { start ->
            check(!attempted)
            attempted = true
            if (current()) {
                result = aacp.runEarTipFit(access.socket) {
                    if (!current()) throw FitInterrupted()
                    start()
                }
            }
        }
        result
    }
}

private class FitInterrupted : CancellationException("Seal check interrupted")

internal suspend fun <T> guardedSealCheck(current: () -> Boolean, test: suspend () -> T): T? {
    if (!current()) return null
    return try {
        withTimeoutOrNull(12_000) {
            coroutineScope {
                val owner = coroutineContext
                val monitor = launch {
                    while (true) {
                        delay(75)
                        if (!current()) {
                            owner.cancel(FitInterrupted())
                            break
                        }
                    }
                }
                try {
                    test().takeIf { current() }
                } finally {
                    monitor.cancel()
                }
            }
        }
    } catch (_: FitInterrupted) {
        coroutineContext.ensureActive()
        null
    }
}
