/* SPDX-License-Identifier: GPL-3.0-or-later */
package me.kavishdevar.librepods.utils

import android.content.Context
import android.media.*
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.annotation.RequiresApi
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.pow
import kotlin.random.Random
import kotlinx.coroutines.*
import me.kavishdevar.librepods.core.bluetooth.aacp.RoomLevel
import me.kavishdevar.librepods.core.devices.ListeningGuard
import me.kavishdevar.librepods.core.devices.PlaybackMeterMode
import me.kavishdevar.librepods.utils.MeterPlan.CHUNK
import me.kavishdevar.librepods.utils.MeterPlan.RATE

internal enum class ListeningPhase { PREPARING, QUIET, LISTENING, PAUSED_NOISE, FINISHING }

/** Source limits only. Neither Android nor the receiver reports per-ear pressure here. */
internal object RelativeAudio {
    const val LEVEL = 9
    const val FRAMES = RATE * 18 / 10
    const val RESPONSE_MS = 2100
    private const val LEAD_FRAMES = RATE / 10
    const val WINDOW = LEAD_FRAMES + RATE / 1000 * RESPONSE_MS
    private val peak = 10.0.pow(-43.0 / 20).toFloat()

    // Schedule relative to the previous queued start, so Bluetooth checks and
    // the silence already in the buffer don't each add a second delay.
    fun nextStart(previous: Int?, queued: Int, random: Random = Random.Default): Int {
        val pause = random.nextInt(1000, 2001) * (RATE / 1000)
        val target = if (previous == null) queued + pause - LEAD_FRAMES else previous + 2 * RATE + pause
        return maxOf(queued, target)
    }

    fun valid(data: FloatArray): Boolean {
        if (data.size != FRAMES * 2) return false
        var channel = -1
        for (i in data.indices) {
            val v = data[i]
            if (v == 0f) continue
            // Three 11,280-frame pulses on 400 ms centers after 100 ms of silence.
            val position = i / 2 - RATE / 10
            if (!v.isFinite() || abs(v) > peak) return false
            if (position !in 0 until 3 * 19_200 || position % 19_200 >= 11_280) return false
            if (channel < 0) channel = i % 2
            if (i % 2 != channel) return false
        }
        return true // A silent catch trial is valid.
    }

    /** Playback head positions count frames including the lead-in, not samples written. */
    class Trial(private val start: Int) {
        private var opened = false
        private var closed = false
        var usable = true
            private set

        fun observe(room: RoomLevel?) {
            if (checkNotNull(room) == RoomLevel.HIGH) usable = false
        }

        fun advance(head: Int, open: (Long) -> Unit, close: () -> Unit): Boolean {
            val at = head - start
            if (!opened && at >= 0) {
                check(at < LEAD_FRAMES) // No response window may start after the first pulse.
                open(((LEAD_FRAMES - at) * 1000L + RATE - 1) / RATE)
                opened = true
            }
            if (!closed && at >= WINDOW) {
                close()
                closed = true
            }
            return closed
        }
    }

    fun canStart(index: Int, proof: VolumeProof, now: Long) =
        index in LEVEL..MeterVolume.BASE && proof.generation > 0 && proof.serial > 0 &&
            proof.confirmedMs > 0 && now - proof.confirmedMs in 250L..300_000L &&
            !proof.pending && proof.level == MeterVolume.absolute(index)

    fun restored(base: VolumeProof, lowered: VolumeProof, reply: VolumeProof, issued: Long, now: Long) =
        reply.generation == base.generation && reply.serial == lowered.serial + 1 &&
            !reply.pending && reply.label in 0..15 && reply.confirmedMs in issued..now &&
            reply.level == base.level && reply.request == base.level && reply.accepted == base.level

    // Cancellation may arrive between the Android step and the receiver reply.
    // Wait only on the original snapshot or our one next pending transaction.
    suspend fun loweredForRestore(
        volume: MeterVolume, safe: () -> Boolean, snapshot: suspend () -> VolumeProof,
        now: () -> Long, wait: suspend () -> Unit = { delay(100) },
    ): VolumeProof? {
        var pendingSeen = false
        repeat(10) { attempt ->
            if (attempt > 0) wait()
            if (!safe()) return null
            val p = snapshot()
            if (!safe()) return null
            if (volume.matches(p) || volume.confirm(p, now())) return p
            if (p == volume.original && !pendingSeen) return@repeat
            if (!p.pending || !volume.canRestore(p, LEVEL)) return null
            pendingSeen = true
        }
        return null
    }

    // AudioTrack can remain primed and the AVRCP receipt can remain identical
    // across a native reset. Pin the actual stream after the silent lead-in.
    class Stream(private val peer: ByteArray) {
        private var first: NativeGameSnapshot? = null

        // The volume reader can be installed without the optional stream observer.
        // Only a pristine Unsupported reply at entry can opt out of continuity checks.
        fun unavailableAtEntry(read: NativeGameSnapshot) =
            first == null && !read.supported && read.phase == 0 && read.observedNs == 0L &&
                read.mediaGeneration == 0L && read.encoderGeneration == 0L && read.hostFlags == 0

        fun accepts(read: NativeGameSnapshot): Boolean {
            if (!read.supported || !read.peer.contentEquals(peer) || !read.routeValid) return false
            if (!read.streaming || !read.encoderReady || read.nativeSco) return false
            if (read.mediaGeneration <= 0 || read.encoderGeneration <= 0 || read.startedNs <= 0) return false
            val base = first ?: read.also { first = it }
            return read.sameStreamAs(base)
        }

        private fun NativeGameSnapshot.sameStreamAs(base: NativeGameSnapshot) =
            mediaGeneration == base.mediaGeneration && encoderGeneration == base.encoderGeneration &&
                startedNs == base.startedNs && aclHandle == base.aclHandle && mediaCid == base.mediaCid &&
                scoResumes == base.scoResumes && expiredSourceUnits == base.expiredSourceUnits
    }
}

/** One confirmed hearing-test session per ear. Only silence may play outside that session. */
@RequiresApi(36)
internal class RelativePlayer(context: Context, private val address: String, private val phase: (ListeningPhase) -> Unit) {
    private val app = context.applicationContext
    private val audio = checkNotNull(app.getSystemService(AudioManager::class.java))
    private val media = AudioManager.STREAM_MUSIC
    private val attr = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
        .setSpatializationBehavior(AudioAttributes.SPATIALIZATION_BEHAVIOR_NEVER).build()
    @Volatile var result = ""
        private set
    var restoration = ""
        private set
    var modeExitUnconfirmed = false
        private set
    var needsReconnect = false
        private set

    // Detect unsupported phones before the room and seal checks. This read never
    // sets volume or authorizes playback. Each ear still needs fresh confirmation.
    suspend fun readerAvailable(): Boolean = guarded("Volume check") {
        val client = NativeGameTransportClient.get(app)
        val server = client.query().takeIf { it.successful }?.server ?: return@guarded false
        val peer = address.split(':').map { it.toInt(16).toByte() }.toByteArray()
        client.volumeSnapshot(peer, server) != null
    }

    suspend fun run(
        guard: ListeningGuard, mode: PlaybackMeterMode,
        ear: RelativeListening.Ear, responses: RelativeListening.Responses, trace: ListeningTrace,
    ): Boolean {
        result = "Volume controls are busy."
        return guarded("Playback") {
            withContext(Dispatchers.IO) {
                MediaController.withFitVolume {
                    val done = withTimeoutOrNull(420_000L) {
                        result = "Connect both AirPods and pause other audio and recording."
                        Session(guard, mode, ear, responses, trace).play()
                        true
                    } == true
                    result = if (done) "" else "Listening check stopped after seven minutes."
                    done
                } ?: false
            }
        }
    }

    // Only the operation and exception type belong in logs. The caller displays the current step.
    private fun failure(operation: String, error: Throwable): Boolean {
        Log.w("RelativePlayer", "$operation stopped (${error.javaClass.simpleName})")
        return false
    }

    private suspend fun guarded(operation: String, block: suspend () -> Boolean): Boolean = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: IllegalStateException) {
        failure(operation, e)
    } catch (e: IllegalArgumentException) {
        failure(operation, e)
    } catch (e: SecurityException) {
        failure(operation, e)
    } catch (e: UnsupportedOperationException) {
        failure(operation, e)
    }

    private inner class Session(
        private val guard: ListeningGuard,
        private val mode: PlaybackMeterMode,
        private val ear: RelativeListening.Ear,
        private val responses: RelativeListening.Responses,
        private val trace: ListeningTrace,
    ) {
        private val retries = ListeningRetries()
        private val target = checkNotNull(audio.getAudioDevicesForAttributes(attr).singleOrNull())
        private val route = HearingPlaybackRoute()
        private val lost = route.interrupted
        private val stopped = AtomicBoolean()
        private val original = checkNotNull(selected())
        private val peer = address.split(':').map { it.toInt(16).toByte() }.toByteArray()
        private val stream = RelativeAudio.Stream(peer)
        private val client by lazy { NativeGameTransportClient.get(app) }
        private lateinit var server: String
        private lateinit var track: AudioTrack
        private val silence = FloatArray(CHUNK * 2)
        private var queued = 0
        private var underruns = 0
        private var lastCheck = 0L
        private var level: Int? = original

        private val handler = Handler(Looper.getMainLooper())
        private val focus = hearingFocus(attr, lost, ::stop)
        private val routing = AudioRouting.OnRoutingChangedListener {
            synchronized(track) {
                if (route.confirmed && !stopped.get() && !runCatching { onTarget() }.getOrDefault(false)) {
                    lost.set(true)
                    stop()
                }
            }
        }

        suspend fun play() {
            check(idle() && matches(target))
            result = "Start with media volume between 9 and 16 of 25."
            check(original in RelativeAudio.LEVEL..MeterVolume.BASE)
            result = "The Bluetooth volume reader is unavailable on this connection."
            val transport = client.query()
            server = checkNotNull(transport.takeIf { it.successful }?.server)
            ear.streamObserverAvailable = !stream.unavailableAtEntry(checkNotNull(NativeGameSnapshot.parse(transport.values)))
            val initial = snapshot()
            result = "Couldn’t confirm Bluetooth volume. With playback paused, lower media one step, return to the original level and retry."
            val base = if (original == RelativeAudio.LEVEL && initial.canReconfirmListening(SystemClock.elapsedRealtime()))
                reconfirm(initial) else initial
            check(RelativeAudio.canStart(original, base, SystemClock.elapsedRealtime()))
            val volume = if (original > RelativeAudio.LEVEL) MeterVolume(base, original, blind = true) else null
            result = "Couldn’t start a stable stereo connection."
            track = buildTrack()
            try {
                prime()
                val expected = if (volume == null) base else lower(volume)
                verify(expected)
                listen(expected)
            } finally {
                release(volume)
            }
            check(!lost.get() && restoration.isEmpty())
        }

        private fun ownsPlayback() = !stopped.get() && onTarget() && selected() == RelativeAudio.LEVEL &&
            audio.isMusicActive && client.ownsServer(server) && audio.activePlaybackConfigurations.size <= 1 &&
            audio.activeRecordingConfigurations.isEmpty()

        private suspend fun listen(expected: VolumeProof) = coroutineScope {
            result = "Couldn’t confirm hearing-test mode and room noise. Keep both AirPods in and try again."
            phase(ListeningPhase.QUIET)
            // Keep the track primed through mode entry. There must only ever be one writer.
            val waiting = launch { while (isActive) pump() }
            try {
                mode.run(::ownsPlayback, ::stop) {
                    try {
                        waiting.cancelAndJoin()
                        result = "Hearing-test mode started, but the live room check was interrupted."
                        val until = SystemClock.elapsedRealtime() + 12_000
                        while (mode.listeningRoom() == null) {
                            check(SystemClock.elapsedRealtime() < until)
                            pump()
                        }
                        result = "The listening mode changed while preparing. Check the room again."
                        check(guard.beginTones())
                        Log.i("RelativePlayer", "Test mode confirmed with live room readings")
                        result = "Playback, volume or the AirPods connection changed. Try this ear again."
                        runTrials(expected)
                    } finally {
                        // Silence immediately, before waiting for an in-flight mode heartbeat.
                        stop()
                        phase(ListeningPhase.FINISHING)
                    }
                }
            } finally {
                waiting.cancelAndJoin()
            }
        }

        private suspend fun runTrials(expected: VolumeProof) {
            var previous: Int? = null
            while (!ear.finished) {
                val data = quiet { checkNotNull(ear.next()).also { check(RelativeAudio.valid(it)) } }
                awaitQuiet()
                waitUntil(RelativeAudio.nextStart(previous, queued))
                verify(expected)
                val probe = ear.probe
                val row = trace.begin(probe, SystemClock.elapsedRealtime(), expected.level)
                if (!probe.silent) {
                    if (!quiet { mode.sendToneInfo(probe.hz, probe.level, ear.right) }) {
                        needsReconnect = mode.listeningRoom() != null && guard.canPlay()
                        result = if (needsReconnect)
                            "Couldn’t send tone information to the AirPods. Reconnect before starting a new test."
                        else "Room monitoring was interrupted. Keep both AirPods in and retry this ear."
                        error("Tone information")
                    }
                    row.sentMs = SystemClock.elapsedRealtime()
                    result = "Playback, volume or the AirPods connection changed. Try this ear again."
                }
                checkPlayback()
                previous = queued
                row.queuedMs = SystemClock.elapsedRealtime()
                val roomOK = present(data, row)
                // Let already timestamped touch events reach Compose. The scoring
                // cutoff is still exactly 2100 ms from the first pulse.
                quiet { delay(maxOf(RelativeListening.DISPATCH_GRACE_MS, responses.remainingMs())) }
                row.heard = responses.close()
                verify(expected)
                row.verified = true
                val pulse = checkNotNull(row.pulseMs)
                row.frames = mode.listeningNoise(pulse - 1000)
                    .filter { it.elapsedMs <= pulse + RelativeAudio.RESPONSE_MS }
                    .map { it.copy(elapsedMs = it.elapsedMs - pulse) }
                val quietThroughout = roomOK && mode.listeningRoomValid(checkNotNull(row.queuedMs), pulse + RelativeAudio.RESPONSE_MS)
                if (retries.score(row, quietThroughout)) {
                    quiet { ear.record(checkNotNull(row.heard), row.masked == true) }
                }
            }
        }

        private suspend fun waitUntil(start: Int) {
            while (queued < start) {
                pump()
                if (checkNotNull(mode.listeningRoom()) == RoomLevel.HIGH) awaitQuiet()
            }
        }

        private suspend fun awaitQuiet() {
            if (checkNotNull(mode.listeningRoom()) == RoomLevel.HIGH) {
                phase(ListeningPhase.PAUSED_NOISE)
                val until = SystemClock.elapsedRealtime() + 60_000
                while (checkNotNull(mode.listeningRoom()) == RoomLevel.HIGH) {
                    if (SystemClock.elapsedRealtime() >= until) {
                        result = "The room is still too loud. Move somewhere quieter and try this ear again."
                        error("Room noise")
                    }
                    pump()
                }
            }
            phase(ListeningPhase.LISTENING)
        }

        private fun matches(device: AudioDeviceInfo) = device.id == target.id &&
            EarTipFitPlayer.expectedRoute(device.type, device.address, address)

        private fun onTarget(): Boolean {
            val exact = track.routedDevices.singleOrNull()?.let(::matches) == true
            return !stopped.get() && route.accepts(exact)
        }

        private fun selected(restoring: Boolean = false): Int? {
            if (lost.get() || audio.mode != AudioManager.MODE_NORMAL) return null
            val permitted = if (restoring) guard.canRestore() else guard.canPlay()
            if (!permitted) return null
            if (audio.isVolumeFixed || audio.isStreamMute(media) || audio.getStreamMaxVolume(media) != 25) return null
            val selected = audio.getAudioDevicesForAttributes(attr).singleOrNull()
            if (!route.accepts(selected?.let(::matches) == true)) return null
            return audio.getStreamVolume(media)
        }

        private fun idle() = !audio.isMusicActive && audio.activePlaybackConfigurations.isEmpty() &&
            audio.activeRecordingConfigurations.isEmpty()

        private fun buildTrack(): AudioTrack {
            val minBytes = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_FLOAT)
            check(minBytes > 0 && selected() == original && idle())
            return AudioTrack.Builder().setAudioAttributes(attr)
                .setAudioFormat(AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
                .setBufferSizeInBytes(maxOf(minBytes, CHUNK * 8 * 6)).setTransferMode(AudioTrack.MODE_STREAM).build()
        }

        private suspend fun prime() {
            check(track.setPreferredDevice(target))
            track.addOnRoutingChangedListener(routing, handler)
            check(audio.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
            check(selected() == original && idle())
            track.play()
            val until = SystemClock.elapsedRealtime() + 2000
            while (!onTarget() || track.playbackHeadPosition < RATE / 2) {
                check(SystemClock.elapsedRealtime() < until)
                pump()
            }
            underruns = track.underrunCount
            route.confirmed = true
        }

        private suspend fun snapshot() = checkNotNull(client.volumeSnapshot(peer, server))

        private suspend fun reconfirm(prior: VolumeProof): VolumeProof {
            check(selected() == original && idle() && snapshot() == prior)
            val issued = SystemClock.elapsedRealtime()
            check(client.reconfirmListeningLevel(peer, server))
            return withTimeoutOrNull(2000L) {
                while (isActive) {
                    delay(100)
                    check(selected() == original && idle())
                    val reply = snapshot()
                    if (reply == prior) continue
                    check(reply.generation == prior.generation && reply.serial == prior.serial + 1)
                    if (!reply.pending || reply.request != prior.level) {
                        val now = SystemClock.elapsedRealtime()
                        check(RelativeAudio.restored(prior, prior, reply, issued, now))
                        if (RelativeAudio.canStart(original, reply, now)) return@withTimeoutOrNull reply
                    }
                }
                null
            } ?: error("No fresh volume acknowledgement")
        }

        private suspend fun verify(expected: VolumeProof) {
            val continuous = !ear.streamObserverAvailable || quiet {
                // QUERY posts refresh on the Bluetooth thread, then returns its
                // cached snapshot. Require a reading taken after this check began.
                val since = SystemClock.elapsedRealtimeNanos()
                repeat(4) {
                    val reply = client.query()
                    if (!reply.successful || reply.server != server) return@quiet false
                    val read = NativeGameSnapshot.parse(reply.values) ?: return@quiet false
                    if (read.observedNs >= since && SystemClock.elapsedRealtime() - read.observedMs in 0L..100L)
                        return@quiet stream.accepts(read)
                    delay(20)
                }
                false
            }
            if (!continuous) {
                result = "Couldn’t verify continuous AAC-ELD audio. Check the Bluetooth connection and retry this ear."
                error("Audio continuity")
            }
            check(quiet { snapshot() } == expected)
            checkPlayback()
            check(audio.isMusicActive && level == RelativeAudio.LEVEL)
        }

        private suspend fun lower(volume: MeterVolume): VolumeProof {
            result = "The AirPods didn’t confirm the listening volume of 46/127."
            val before = quiet { snapshot() }
            currentCoroutineContext().ensureActive()
            checkPlayback()
            check(!lost.get())
            volume.issue(RelativeAudio.LEVEL, before, SystemClock.elapsedRealtime())
            restoration = "Check your media volume before listening again. Restoration couldn’t be confirmed."
            level = null
            audio.setStreamVolume(media, RelativeAudio.LEVEL, 0)
            val expected = quiet { awaitLowering(volume) }
            level = RelativeAudio.LEVEL
            return expected
        }

        private suspend fun awaitLowering(volume: MeterVolume): VolumeProof = withTimeoutOrNull(2200) {
            repeat(12) {
                delay(100)
                val p = snapshot()
                if (selected() == RelativeAudio.LEVEL && volume.confirm(p, SystemClock.elapsedRealtime()))
                    return@withTimeoutOrNull p
            }
            null
        } ?: error("No acknowledgement")

        private suspend fun restore(volume: MeterVolume) {
            delay(350)
            if (!guard.awaitSpeechEnd()) return
            val prior = RelativeAudio.loweredForRestore(volume, {
                idle() && selected(restoring = true) == RelativeAudio.LEVEL && client.ownsServer(server)
            }, ::snapshot, SystemClock::elapsedRealtime) ?: return
            val issued = SystemClock.elapsedRealtime()
            if (lost.get()) return
            audio.setStreamVolume(media, original, 0)
            repeat(10) {
                delay(100)
                val reply = snapshot()
                if (selected(restoring = true) == original &&
                    RelativeAudio.restored(volume.original, prior, reply, issued, SystemClock.elapsedRealtime())) {
                    restoration = ""
                    return
                }
            }
        }

        private fun checkPlayback() {
            val actual = selected() ?: run {
                result = "The audio route or AirPods settings changed. Check both AirPods and try again."
                error("Audio route")
            }
            check(if (level == null) actual == original || actual == RelativeAudio.LEVEL else actual == level)
            if (!client.ownsServer(server) || audio.activePlaybackConfigurations.size > 1 ||
                audio.activeRecordingConfigurations.isNotEmpty()) {
                lost.set(true)
                error("Playback interrupted")
            }
            if (route.confirmed) {
                check(onTarget())
                if (track.underrunCount != underruns) {
                    result = "The audio briefly cut out. Try this ear again."
                    error("Audio underrun")
                }
            }
        }

        private suspend fun pump(signal: FloatArray = silence, offset: Int = 0) {
            currentCoroutineContext().ensureActive()
            check(!lost.get() && !stopped.get() && track.playState == AudioTrack.PLAYSTATE_PLAYING)
            val now = SystemClock.elapsedRealtime()
            if (now - lastCheck >= 20) {
                lastCheck = now
                checkPlayback()
            }
            if (signal !== silence) check(guard.canPlay() && onTarget() && audio.getStreamVolume(media) == RelativeAudio.LEVEL)
            val n = track.write(signal, offset, minOf(CHUNK * 2, signal.size - offset), AudioTrack.WRITE_NON_BLOCKING)
            check(n >= 0 && n % 2 == 0)
            queued += n / 2
            delay(if (n == 0) 4 else 2)
        }

        // Keep the track primed through Bluetooth replies and generation of the next trial.
        private suspend fun <T> quiet(action: suspend () -> T) = coroutineScope {
            val work = async { action() }
            do { pump() } while (!work.isCompleted)
            work.await()
        }

        private suspend fun present(data: FloatArray, row: ListeningTrace.Trial): Boolean {
            val start = queued
            val deadline = SystemClock.elapsedRealtime() + 4000
            val trial = RelativeAudio.Trial(start)
            while (true) {
                currentCoroutineContext().ensureActive()
                check(SystemClock.elapsedRealtime() < deadline)
                check(!lost.get() && guard.canPlay() && onTarget() && track.underrunCount == underruns)
                val usable = trial.usable
                trial.observe(mode.listeningRoom())
                if (usable && !trial.usable) phase(ListeningPhase.PAUSED_NOISE)
                val head = track.playbackHeadPosition
                val observed = SystemClock.uptimeMillis()
                val done = trial.advance(head, { lead ->
                    val pulse = observed + lead
                    row.pulseMs = trace.elapsed(pulse)
                    responses.openAt(pulse)
                }) { row.endMs = trace.elapsed(observed) }
                if (done) return trial.usable
                val offset = (queued - start) * 2
                if (trial.usable && offset < data.size) pump(data, offset) else pump()
            }
        }

        private fun stop() = synchronized(track) {
            if (!stopped.getAndSet(true)) {
                if (lost.get()) result = "Another sound or a change of audio output interrupted this ear. Pause other audio and try again."
                runCatching { track.setVolume(0f) }
                runCatching { track.pause() }
                runCatching { track.flush() }
            }
        }

        private suspend fun release(volume: MeterVolume?) {
            stop()
            runCatching { track.removeOnRoutingChangedListener(routing) }
            runCatching { track.release() }
            try {
                if (!mode.canRestoreVolume) {
                    modeExitUnconfirmed = true
                    restoration = "Couldn’t confirm hearing-test mode is off. Keep media paused and reconnect your AirPods."
                } else if (volume != null && restoration.isNotEmpty()) withContext(NonCancellable) {
                    guarded("Volume restoration") {
                        withTimeoutOrNull(3500) { restore(volume) }
                        restoration.isEmpty()
                    }
                }
            } finally {
                runCatching { audio.abandonAudioFocusRequest(focus) }
            }
        }
    }
}
