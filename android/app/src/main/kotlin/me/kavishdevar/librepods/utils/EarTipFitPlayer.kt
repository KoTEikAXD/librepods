/* SPDX-License-Identifier: GPL-3.0-or-later */
package me.kavishdevar.librepods.utils

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRouting
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.annotation.RequiresApi
import java.io.DataInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext

internal fun HearingPlaybackRoute.fitVolume(
    original: Int, maximum: Int, read: () -> Int?, idle: () -> Boolean, write: (Int) -> Unit,
) = SealTestVolume(original, maximum, read, canRestore = { !interrupted.get() && accepts(idle()) }) { value ->
    if (!interrupted.get()) write(value)
}

/** Foreground seal check. Only the matching media route may receive a temporary volume setting. */
internal object EarTipFitPlayer {
    enum class Outcome { COMPLETE, UNAVAILABLE, MUTED, VOLUME, CHANGED, RESTORE_FAILED, BLOCKED, INTERRUPTED }

    private const val TAG = "EarTipFitPlayer"
    private const val FILE = "E+D-US_ML.wav"
    private const val SIZE = 3_950_534
    private const val SHA = "962d8504c822fd73ea905d1e7a984ab65f17f1fd124b6bb7afe8d08efc545643"
    private const val RATE = 44_100
    private const val BLOCK = RATE / 100 // 10 ms in stereo frames
    private const val LIMIT_MS = 6_000L
    private val busy = AtomicBoolean()
    private val addressPattern = Regex("(?i)[0-9a-f]{2}(:[0-9a-f]{2}){5}")

    private fun fail(outcome: Outcome, reason: String): Outcome {
        Log.i(TAG, reason) // Fixed reasons only. No addresses, volume values or file paths.
        return outcome
    }

    /** The caller owns the AACP transaction and cancels this coroutine on leaving the screen. */
    suspend fun play(
        context: Context,
        address: String,
        onRestoreFailed: () -> Unit,
        run: suspend (start: suspend () -> Unit) -> Unit,
    ): Outcome {
        if (Build.VERSION.SDK_INT < 36 || !busy.compareAndSet(false, true)) return Outcome.BLOCKED
        return try {
            withTimeoutOrNull(12_000) {
                coordinate(run, onRestoreFailed) {
                    try {
                        MediaController.withFitVolume {
                            prepare(context.applicationContext, address, it)
                        } ?: Outcome.BLOCKED
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: RuntimeException) {
                        fail(Outcome.INTERRUPTED, "Audio service unavailable")
                    }
                }
            } ?: fail(Outcome.INTERRUPTED, "Session timed out")
        } finally {
            busy.set(false)
        }
    }

    internal class Signals {
        val ready = CompletableDeferred<Unit>()
        val start = CompletableDeferred<Unit>()
        val rendered = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        var restoreFailed = false
    }

    internal suspend fun coordinate(
        run: suspend (start: suspend () -> Unit) -> Unit,
        onRestoreFailed: () -> Unit = {},
        pump: suspend (Signals) -> Outcome,
    ): Outcome = coroutineScope {
        val signals = Signals()
        val audio = async(Dispatchers.IO) {
            try {
                pump(signals)
            } finally {
                // Stop cancels the caller, so its return value cannot carry a cleanup warning.
                if (signals.restoreFailed) onRestoreFailed()
            }
        }
        val protocol = async {
            signals.ready.await()
            run {
                currentCoroutineContext().ensureActive()
                check(signals.start.complete(Unit))
                // Arm the transport only once the track has played past the silent lead-in.
                signals.rendered.await()
            }
            signals.finish.complete(Unit)
        }
        val outcome = try {
            select {
                audio.onAwait { it }
                protocol.onAwait { audio.await() }
            }
        } finally {
            audio.cancel()
            protocol.cancel()
        }
        if (signals.restoreFailed) Outcome.RESTORE_FAILED else outcome
    }

    internal fun expectedRoute(type: Int, actual: String, expected: String): Boolean =
        type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP && addressPattern.matches(expected) &&
            !expected.equals("02:00:00:00:00:00", true) && !expected.equals("00:00:00:00:00:00", true) &&
            actual.equals(expected, ignoreCase = true)

    internal fun playbackInterrupted(
        ownTrack: Boolean, players: Int, clipStartUnderruns: Int?, underruns: Int,
    ) = players > (if (ownTrack) 1 else 0) || (clipStartUnderruns != null && underruns != clipStartUnderruns)

    private fun AudioManager.interference(track: AudioTrack? = null, clipStartUnderruns: Int? = null): Boolean {
        if (mode != AudioManager.MODE_NORMAL || activeRecordingConfigurations.isNotEmpty()) return true
        val players = activePlaybackConfigurations
        if (playbackInterrupted(track != null, players.size, clipStartUnderruns, track?.underrunCount ?: 0)) return true
        return players.any {
            val attributes = it.audioAttributes
            attributes.contentType == AudioAttributes.CONTENT_TYPE_SPEECH ||
                attributes.usage == AudioAttributes.USAGE_ASSISTANT ||
                attributes.usage == AudioAttributes.USAGE_VOICE_COMMUNICATION ||
                attributes.usage == AudioAttributes.USAGE_VOICE_COMMUNICATION_SIGNALLING
        }
    }

    @RequiresApi(36)
    private suspend fun prepare(
        context: Context, address: String, signals: Signals,
    ): Outcome {
        val clip = try {
            DataInputStream(context.assets.open(FILE)).use { stream ->
                val bytes = ByteArray(SIZE)
                stream.readFully(bytes)
                if (stream.read() == -1) validatedClip(bytes) else null
            }
        } catch (_: java.io.IOException) { null } ?: return fail(Outcome.UNAVAILABLE, "Fit file missing or invalid")

        currentCoroutineContext().ensureActive()
        val manager = context.getSystemService(AudioManager::class.java) ?: return Outcome.BLOCKED
        val target = manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).singleOrNull {
            expectedRoute(it.type, it.address, address)
        } ?: return fail(Outcome.BLOCKED, "No unique matching A2DP output")
        val music = AudioManager.STREAM_MUSIC
        val original = manager.getStreamVolume(music)
        val maximum = manager.getStreamMaxVolume(music)
        if (original == 0 || manager.isStreamMute(music)) return fail(Outcome.MUTED, "Muted")
        if (maximum < 2 || original !in 1..maximum || manager.isVolumeFixed)
            return fail(Outcome.VOLUME, "Media volume is unavailable")
        fun idle() = !manager.isMusicActive && !manager.interference()
        if (!idle()) return fail(Outcome.BLOCKED, "Other audio in use")

        val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .setSpatializationBehavior(AudioAttributes.SPATIALIZATION_BEHAVIOR_NEVER)
            .build()
        val minBytes = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBytes <= 0) return fail(Outcome.BLOCKED, "Stereo PCM unavailable")
        lateinit var track: AudioTrack
        val stopped = AtomicBoolean()
        val route = HearingPlaybackRoute()
        val interrupted = route.interrupted
        fun matchesTarget(output: AudioDeviceInfo) =
            output.id == target.id && expectedRoute(output.type, output.address, address)
        fun exactRoute() = route.accepts(track.routedDevices.singleOrNull()?.let(::matchesTarget) == true)
        // A preferred AudioTrack device does not by itself identify the system volume control.
        fun selectedLevel(): Int? {
            if (interrupted.get() || manager.mode != AudioManager.MODE_NORMAL) return null
            if (manager.isVolumeFixed || manager.getStreamMaxVolume(music) != maximum) return null
            val level = if (manager.isStreamMute(music)) 0 else manager.getStreamVolume(music)
            val selected = manager.getAudioDevicesForAttributes(attributes).singleOrNull()
            if (!route.accepts(selected?.let(::matchesTarget) == true)) return null
            return level
        }
        val level = route.fitVolume(original, maximum, ::selectedLevel, ::idle) {
            manager.setStreamVolume(music, it, 0)
        }
        fun stopNow() = synchronized(track) {
            if (!stopped.getAndSet(true)) {
                runCatching { track.setVolume(0f) }
                runCatching { track.pause() }
                runCatching { track.flush() }
            }
        }
        val handler = Handler(Looper.getMainLooper())
        val focus = hearingFocus(attributes, interrupted, ::stopNow)
        val routing = AudioRouting.OnRoutingChangedListener {
            synchronized(track) {
                if (route.confirmed && !stopped.get() && !runCatching { exactRoute() }.getOrDefault(false)) {
                    interrupted.set(true)
                    stopNow()
                }
            }
        }
        track = AudioTrack.Builder().setAudioAttributes(attributes)
            .setAudioFormat(AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
            .setTransferMode(AudioTrack.MODE_STREAM).setBufferSizeInBytes(maxOf(minBytes, BLOCK * 4 * 4)).build()
        try {
            if (!track.setPreferredDevice(target)) return fail(Outcome.BLOCKED, "A2DP preference refused")
            track.addOnRoutingChangedListener(routing, handler)
            if (manager.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                return fail(Outcome.BLOCKED, "Audio focus unavailable")
            }
            currentCoroutineContext().ensureActive()
            if (interrupted.get() || manager.interference()) return Outcome.INTERRUPTED
            track.play()
            val silence = ShortArray(BLOCK * 2)
            val deadline = SystemClock.elapsedRealtime() + 2_000
            var startedAt = 0L
            var offset = 0
            var queued = 0
            var clipStartUnderruns: Int? = null
            while (true) {
                currentCoroutineContext().ensureActive()
                val now = SystemClock.elapsedRealtime()
                if (interrupted.get() || track.playState != AudioTrack.PLAYSTATE_PLAYING) {
                    return fail(Outcome.INTERRUPTED, "Route or focus lost")
                }
                val routed = exactRoute()
                val ready = signals.ready.isCompleted
                if (interrupted.get()) return fail(Outcome.INTERRUPTED, "A2DP route changed")
                if (!ready && now >= deadline) return fail(Outcome.BLOCKED, "A2DP route unconfirmed")
                if (manager.interference(track, clipStartUnderruns))
                    return fail(Outcome.INTERRUPTED, "Other audio, recording or playback gap")
                if (!route.confirmed && routed && track.playbackHeadPosition > 0) route.confirmed = true
                if (route.confirmed && !interrupted.get()) {
                    when (level.prepare(now)) {
                        SealTestVolume.State.READY -> if (!ready && !interrupted.get()) signals.ready.complete(Unit)
                        SealTestVolume.State.CHANGED -> return fail(Outcome.CHANGED, "Media volume changed")
                        SealTestVolume.State.UNAVAILABLE -> return fail(
                            if (ready) Outcome.INTERRUPTED else Outcome.VOLUME, "Test level unavailable")
                        SealTestVolume.State.WAIT -> Unit
                    }
                }
                if (offset > 0 && !signals.rendered.isCompleted && renderedClip(queued, offset, track.playbackHeadPosition)) {
                    signals.rendered.complete(Unit)
                }
                if (signals.finish.isCompleted) {
                    if (offset > 0) {
                        // Only a successful stop may fade. Cancellation or route loss mutes immediately.
                        for (step in 3 downTo 1) {
                            synchronized(track) {
                                if (interrupted.get() || !exactRoute()) return Outcome.INTERRUPTED
                                track.setVolume(step / 4f)
                            }
                            delay(5)
                        }
                    }
                    return if (interrupted.get()) Outcome.INTERRUPTED else Outcome.COMPLETE
                }
                val audible = signals.ready.isCompleted && signals.start.isCompleted
                if (audible && startedAt == 0L) startedAt = now
                if (audible && (now - startedAt >= LIMIT_MS || offset == clip.size && track.playbackHeadPosition >= queued)) {
                    return fail(Outcome.INTERRUPTED, "Fit stimulus ended")
                }
                val source = if (audible) clip else silence
                val at = if (audible) offset else 0
                val count = minOf(BLOCK * 2, source.size - at)
                currentCoroutineContext().ensureActive()
                if (audible && (interrupted.get() || !exactRoute())) return Outcome.INTERRUPTED
                val written = if (count > 0) track.write(source, at, count, AudioTrack.WRITE_NON_BLOCKING) else 0
                if (written < 0) return fail(Outcome.INTERRUPTED, "PCM write failed")
                // Priming can underrun. Anchor the counter only when the first clip samples enter the queue.
                if (audible && offset == 0 && written > 0) clipStartUnderruns = track.underrunCount
                if (audible) offset += written
                queued += written / 2
                delay(if (written == 0) 5 else 3)
            }
        } finally {
            stopNow()
            runCatching { track.removeOnRoutingChangedListener(routing) }
            runCatching { track.release() }
            withContext(NonCancellable) {
                try {
                    signals.restoreFailed = !runCatching { level.restore(SystemClock.elapsedRealtime()) }.getOrDefault(false)
                    if (signals.restoreFailed) Log.w(TAG, "Previous volume could not be confirmed")
                } finally {
                    runCatching { manager.abandonAudioFocusRequest(focus) }
                }
            }
        }
    }

    // AudioTrack counts stereo frames, while the clip offset counts individual samples.
    // A reply during the initial silent buffer cannot describe the current fit stimulus.
    internal fun renderedClip(queuedFrames: Int, clipSamples: Int, head: Int) =
        clipSamples >= 2 && head > queuedFrames - clipSamples / 2

    internal fun validatedClip(bytes: ByteArray): ShortArray? {
        if (bytes.size != SIZE || MessageDigest.getInstance("SHA-256").digest(bytes)
                .joinToString("") { "%02x".format(java.util.Locale.ROOT, it) } != SHA) return null
        val at = pcmOffset(bytes) ?: return null
        val pcm = ShortArray(RATE * 2 * LIMIT_MS.toInt() / 1000)
        ByteBuffer.wrap(bytes, at, pcm.size * 2).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(pcm)
        attenuate(pcm)
        return pcm
    }

    // Bound the samples themselves to 1/8 scale regardless of mixer gain. This is not an SPL estimate.
    internal fun attenuate(pcm: ShortArray) {
        for (i in pcm.indices) {
            val ramp = minOf(i / 2 + 1, (pcm.size - i + 1) / 2, BLOCK)
            pcm[i] = (pcm[i].toInt() * ramp / (BLOCK * 8)).toShort()
        }
    }

    internal fun pcmOffset(bytes: ByteArray): Int? {
        // This one pinned file has a canonical 44-byte header and trailing metadata.
        if (bytes.size != SIZE) return null
        val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        if (data.int != 0x46464952 || data.int != SIZE - 8 || data.int != 0x45564157) return null
        if (data.int != 0x20746d66 || data.int != 16 || data.short.toInt() != 1 ||
            data.short.toInt() != 2 || data.int != RATE || data.int != RATE * 4 ||
            data.short.toInt() != 4 || data.short.toInt() != 16) return null
        if (data.int != 0x61746164 || data.int != 3_941_492) return null
        return data.position()
    }
}
