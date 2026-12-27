/* SPDX-License-Identifier: GPL-3.0-or-later */
package me.kavishdevar.librepods.core.devices

import kotlinx.coroutines.*
import me.kavishdevar.librepods.core.bluetooth.aacp.ListeningNoise
import me.kavishdevar.librepods.core.bluetooth.aacp.MeterFeed
import me.kavishdevar.librepods.core.bluetooth.aacp.RoomLevel
import me.kavishdevar.librepods.core.bluetooth.aacp.SplNoise
import me.kavishdevar.librepods.core.bluetooth.att.ATTHandle
import me.kavishdevar.librepods.core.bluetooth.att.ModeMonitor
import me.kavishdevar.librepods.core.bluetooth.att.SilentModeResult
import me.kavishdevar.librepods.core.bluetooth.att.ToneInfoSender
import me.kavishdevar.librepods.core.bluetooth.att.types.hearingAidSettingsCompatibleWithEdits
import java.util.concurrent.atomic.AtomicBoolean

/** Single private comparison. Only the player that owns this run can enter mode.
 * Keep ATT transactions off the PCM pump and expire its proof on stale telemetry. */
class PlaybackMeterMode internal constructor(
    private val current: () -> Boolean,
    private val spl: () -> SplNoise?,
    private val switch: suspend (() -> Boolean, ModeMonitor) -> SilentModeResult,
    private val readOff: suspend (() -> Boolean) -> Boolean,
    private val now: () -> Long = { System.nanoTime() / 1_000_000L },
    private val noise: (Long) -> List<ListeningNoise> = { emptyList() },
    private val roomValid: (Long, Long) -> Boolean = { _, _ -> false },
) {
    private val available = AtomicBoolean(true)
    private val ordinaryAvailable = AtomicBoolean(true)
    @Volatile private var ordinaryOff = true
    private var result: SilentModeResult? = null
    private var attempted = false
    private var beats = 0
    private var reports = 0L
    @Volatile private var toneSender: ToneInfoSender? = null
    @Volatile private var lastProof: Long? = null
    private fun confirmed() = lastProof?.let { now() - it in 0L..1_750L } == true

    // A heartbeat alone cannot certify quiet. Require a live eight-band room window too.
    fun listeningRoom(): RoomLevel? = if (!confirmed()) null else spl()?.takeIf {
        it.ageMs?.let { age -> age in 0L..500L } == true && it.bandsDb.size == 8
    }?.room

    /** Up to 128 distinct reports received at or after [sinceMs] on the elapsed realtime clock,
     * oldest first. An empty snapshot never establishes quiet. */
    fun listeningNoise(sinceMs: Long): List<ListeningNoise> =
        if (listeningRoom() != null && current()) noise(sinceMs) else emptyList()

    /** Check the inclusive group interval in Android elapsed realtime after pending reports arrive. */
    fun listeningRoomValid(fromMs: Long, throughMs: Long): Boolean =
        listeningRoom() != null && current() && roomValid(fromMs, throughMs)

    /** Send nominal model coordinates before a relative trial. True only confirms local submission. */
    suspend fun sendToneInfo(hz: Double, level: Double, right: Boolean): Boolean = withContext(Dispatchers.IO) {
        val sender = toneSender ?: return@withContext false
        val caller = currentCoroutineContext()
        fun fresh() = caller.isActive && sender === toneSender && listeningRoom() != null
        fresh() && sender(hz, level, right, ::fresh)
    }

    internal val completed get() = ordinaryOff && result == SilentModeResult.RESTORED && beats > 0 && reports > 0
    val canRestoreVolume get() = ordinaryOff && (!attempted || result == SilentModeResult.RESTORED ||
        result == SilentModeResult.ENABLE_FAILED)

    /** Recheck the ordinary half on the same connection, in either trial order.
     * An inconclusive read must never trigger a mode write or a volume increase. */
    suspend fun verifyOff(ownsPlayback: () -> Boolean): Boolean {
        fun permitted() = current() && ownsPlayback()
        if (!ordinaryAvailable.compareAndSet(true, false) || !canRestoreVolume) return false
        ordinaryOff = false
        ordinaryOff = permitted() && readOff(::permitted) && permitted()
        return ordinaryOff
    }

    internal fun close() {
        toneSender = null
        ordinaryAvailable.set(false)
        available.set(false)
    }
    internal fun report(timer: String, stopped: Boolean, sameProfile: Boolean?): PlaybackMeterReport {
        val profile = when (sameProfile) {
            true -> "Profile unchanged."
            false -> "Profile differs."
            null -> "Profile comparison unavailable."
        }
        val cleanup = listOf(
            if (canRestoreVolume) "Mode inactive." else "Mode off unverified. Keep playback paused.",
            profile,
            if (stopped) "Timer stop acknowledged." else "Timer stop unverified.",
        ).joinToString("\n")
        return PlaybackMeterReport("${summary()}\n$profile\n$timer", cleanup, completed && stopped && sameProfile == true)
    }

    internal fun summary() = when {
        !ordinaryOff -> "Mode off unverified. Keep playback paused."
        !attempted -> "Hearing-test mode untouched."
        canRestoreVolume -> "Mode off verified · $beats live confirmations · $reports SPL0 reports."
        else -> "Mode off unverified. Keep playback paused."
    }

    private suspend fun switchAndVerify(
        allowed: () -> Boolean, monitor: ModeMonitor,
    ) {
        try {
            result = switch(allowed, monitor)
        } finally {
            // Stop during entry can interrupt the first verification, before monitor runs.
            // The ATT owner already tried to exit. Only a fresh read on that same route counts.
            if (result == null) withContext(NonCancellable) {
                if (current() && readOff(current) && current()) result = SilentModeResult.ENABLE_FAILED
            }
        }
    }

    suspend fun run(
        ownsPlayback: () -> Boolean, stop: () -> Unit,
        measure: suspend (fresh: () -> Boolean) -> Unit,
    ) {
        fun permitted() = current() && ownsPlayback()
        check(available.compareAndSet(true, false) && ordinaryOff && permitted())
        val baseline = checkNotNull(spl())
        attempted = true
        var failure: Exception? = null
        switchAndVerify(::permitted) { heartbeat, sendTone ->
            // A timed-out heartbeat must silence the player before its last chance to send Off.
            // The guard finishes before the enclosing coroutineScope returns.
            var stopped = false
            fun stopOnce() {
                if (stopped) return
                stopped = true
                lastProof = null
                stop()
            }
            try {
                coroutineScope {
                    val guard = launch(Dispatchers.IO) {
                        while (isActive) {
                            delay(1_000)
                            check(permitted() && heartbeat(::stopOnce))
                            beats++
                            val live = checkNotNull(spl())
                            check(live.sameProvider(baseline))
                            val count = live.received - baseline.received
                            if (count > reports && live.bandsDb.isNotEmpty() &&
                                live.ageMs?.let { it in 0..500 } == true) {
                                reports = count
                                lastProof = now()
                            }
                        }
                    }
                    try {
                        toneSender = sendTone
                        measure(::confirmed)
                    } finally {
                        toneSender = null
                        guard.cancel()
                    }
                }
            } catch (e: Exception) {
                // Let the ATT owner verify Off before the player considers a volume restore.
                failure = e
            } finally {
                stopOnce()
            }
        }
        failure?.let { throw it }
        check(result == SilentModeResult.RESTORED && beats > 0 && reports > 0)
    }
}

class PlaybackMeterReport internal constructor(
    val summary: String, val cleanup: String = summary, val verified: Boolean = false,
)

suspend fun AppleDevice.checkPlaybackMeter(
    session: Long, pair: String, expected: SplNoise,
    compare: suspend (MeterFeed, PlaybackMeterMode) -> Unit,
): PlaybackMeterReport {
    val blocked = PlaybackMeterReport("Wear both buds, pause playback and check that both sensors are available.")
    return withHearingBackup(session, pair, false) { access ->
        val sensors = aacp.noiseSession(session) ?: return@withHearingBackup blocked
        fun route() = access.ownsRoute() && state.value.wearingBothForFit() &&
            !state.value.microphoneState.isActive && !state.value.recordingState.isRecording &&
            !aacp.isMicrophoneRequested() && aacp.noiseSession(session) === sensors
        fun idle() = route() && idleForStemTest()
        if (!idle() || state.value.hearingBackupPair(macAddress.value) != pair || !sensors.noiseReady(expected))
            return@withHearingBackup blocked
        val before = att.readCharacteristic(ATTHandle.HEARING_AID, ::idle)
            ?.takeIf(::hearingAidSettingsCompatibleWithEdits) ?: return@withHearingBackup blocked
        val owner = att.sessionToken() ?: return@withHearingBackup blocked
        fun canCompare() = att.ownsSession(owner) && idle()
        if (!att.modeIsOff(::canCompare)) return@withHearingBackup PlaybackMeterReport("Couldn’t verify that test mode is off.")
        fun current() = att.ownsSession(owner) && route() && sensors.noiseReady(expected, ownPlayback = true)
        val mode = PlaybackMeterMode(::current, { synchronized(sensors) { sensors.currentSplNoise() } },
            { permitted, watch ->
                aacp.duringAcousticCheck(access.socket) { att.withSilentMode(permitted, null, watch) }
                    ?: SilentModeResult.UNAVAILABLE
            }, att::modeIsOff)
        var stopped = false
        val timer = sensors.checkHostMeter(modePlayback = true, allowed = ::current,
            onConfirmedStop = { stopped = true }, compare = { feed ->
                try { compare(feed, mode) } finally { mode.close() }
            })
        val after = if (canCompare() && mode.canRestoreVolume)
            att.readCharacteristic(ATTHandle.HEARING_AID, ::canCompare) else null
        mode.report(timer, stopped, if (after != null && canCompare()) before.contentEquals(after) else null)
    } ?: blocked
}
