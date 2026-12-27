/*
    LibrePods - AirPods liberated from Apple’s ecosystem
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

package me.kavishdevar.librepods.utils

import android.media.AudioAttributes
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import me.kavishdevar.librepods.core.devices.AppleSettings
import me.kavishdevar.librepods.core.devices.hasActiveMedia

object MediaController {
    private val conversationVolume = ConversationVolume()
    private var volumeTransition: Runnable? = null
    private var volumeReserved = false
    private var conversationAddress: String? = null
    private enum class ConversationPause { NONE, REQUESTED, PAUSED }
    private var conversationPause = ConversationPause.NONE
    private var pauseDeadline = 0L
    private const val PAUSE_ACK_MS = 750L
    private const val CONVERSATION_RELEASE_MS = 300L
    // Local freshness bound, measured from packet arrival even if the observer is busy.
    private const val SPEECH_START_WINDOW_MS = 2_000L
    private data class PendingSpeech(val owner: Any, val address: String, val atMs: Long) {
        fun fresh(now: Long) = now - atMs in 0 until SPEECH_START_WINDOW_MS
    }
    private var pendingSpeech: PendingSpeech? = null
    private var microphoneCaptureActive = false
    private val mediaAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()
    private lateinit var audioManager: AudioManager
    private val handler = Handler(Looper.getMainLooper())

    fun initialize(audioManager: AudioManager) {
        if (this::audioManager.isInitialized) return
        this.audioManager = audioManager
        audioManager.registerAudioPlaybackCallback(cb, null)
    }

    internal val cb = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>?) {
            observeConversationPlayback(audioManager.isMusicActive)
        }
    }

    private fun sendMediaKey(key: Int) {
        audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key))
        audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key))
    }

    @Synchronized
    fun setMicrophoneCaptureActive(active: Boolean) {
        microphoneCaptureActive = active
        if (active) retireConversationForCall()
    }

    @Synchronized
    private fun observeConversationPlayback(active: Boolean) {
        if (!active && conversationPause == ConversationPause.NONE) pendingSpeech = null
        if (conversationPause == ConversationPause.REQUESTED) {
            // An ignored media key must not turn a later manual stop into our pause.
            if (SystemClock.elapsedRealtime() >= pauseDeadline) conversationPause = ConversationPause.NONE
            else if (!active) conversationPause = ConversationPause.PAUSED
        } else if (conversationPause == ConversationPause.PAUSED && active) {
            // Playback was restarted independently. A later manual pause must stay paused.
            conversationPause = ConversationPause.NONE
        }
    }

    // Require positive media evidence before ducking or pausing. Missing
    // player metadata must never acknowledge a pause or authorize a resume.
    private fun mediaPlaying(): Boolean = audioManager.isMusicActive &&
        runCatching { hasActiveMedia(audioManager.activePlaybackConfigurations) }.getOrDefault(false)

    @Synchronized
    fun startSpeaking(stage: Int, owner: Any, address: String, settings: AppleSettings,
        receivedAtMs: Long = SystemClock.elapsedRealtime(),
        stillCurrent: () -> Boolean = { true }) {
        val now = SystemClock.elapsedRealtime()
        val pending = pendingSpeech?.takeIf { it.owner === owner && it.address == address && it.fresh(now) }
        if (pendingSpeech?.owner === owner && stage != 12) pendingSpeech = null
        if (volumeReserved || microphoneCaptureActive) return
        if ((stage == 1 || stage == 12) && now - receivedAtMs !in 0 until SPEECH_START_WINDOW_MS) return
        if (!settings.validConversationLevels() || audioManager.mode != AudioManager.MODE_NORMAL) return
        val confirm = stage == 2 && pending != null && receivedAtMs >= pending.atMs
        val ongoing = conversationVolume.owns(owner) && conversationVolume.speaking
        if (stage == 12) {
            if (ongoing || pending != null) return
            if (isMediaRoute(address) && mediaPlaying() && stillCurrent()) {
                pendingSpeech = PendingSpeech(owner, address, receivedAtMs)
            }
            return
        }
        if (stage != 1 && !ongoing && !confirm) return
        if (stage !in 1..3 || !stillCurrent()) return
        // An event from another connected pair must not retire the selected pair's fade.
        if (!isMediaRoute(address)) {
            cancelConversation(owner, restoreVolume = false)
            return
        }
        if (!conversationVolume.owns(owner)) {
            conversationVolume.owner?.let { cancelConversation(it, restoreVolume = false) }
        }
        pendingSpeech = null
        val first = !conversationVolume.speaking
        // Speech is also reported during silent sensor checks and with the player idle.
        if (first && conversationPause == ConversationPause.NONE && !mediaPlaying()) return
        if (!conversationVolume.begin(audioManager.getStreamVolume(AudioManager.STREAM_MUSIC),
            audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC), settings.conversationAwarenessVolume,
            settings.relativeConversationAwarenessVolumeEnabled, stage, owner,
            reducedPercent = settings.conversationAwarenessReducedVolume,
            pauseMusic = settings.conversationAwarenessPauseMusicEnabled, confirmedSecondStage = confirm)) return
        conversationAddress = address
        if (!conversationVolume.pauseOnly) conversationPause = ConversationPause.NONE
        if (first && conversationVolume.pauseOnly && conversationPause == ConversationPause.NONE) {
            if (!mediaPlaying() || !isMediaRoute(address) || !stillCurrent()) {
                cancelConversation(owner, restoreVolume = false)
                return
            }
            pauseDeadline = SystemClock.elapsedRealtime() + PAUSE_ACK_MS
            conversationPause = ConversationPause.REQUESTED
            sendMediaKey(KeyEvent.KEYCODE_MEDIA_PAUSE)
        }
        runVolumeTransition(owner, stillCurrent)
    }

    @Synchronized
    fun stopSpeaking(owner: Any, stillCurrent: () -> Boolean = { true }, canResume: () -> Boolean) {
        if (pendingSpeech?.owner === owner) pendingSpeech = null
        if (!conversationVolume.owns(owner) || !conversationVolume.speaking) return
        if (!isMediaRoute(conversationAddress)) {
            cancelConversation(owner, restoreVolume = false)
            return
        }
        conversationVolume.end(audioManager.getStreamVolume(AudioManager.STREAM_MUSIC), owner)
        // Let adjacent phrases share one pause and one baseline. Duplicate terminal
        // reports cannot push the release later, and a fresh start cancels it.
        runVolumeTransition(owner, stillCurrent, CONVERSATION_RELEASE_MS, canResume)
    }

    @Synchronized
    fun retireConversationForCall() {
        pendingSpeech = null
        conversationVolume.owner?.let { cancelConversation(it) }
    }

    // An output can switch away and back between the last speech report and delayed Play.
    @Synchronized
    internal fun retireConversationForOtherRoute(current: (String?) -> Boolean) {
        if (pendingSpeech?.let { !current(it.address) } == true) pendingSpeech = null
        val owner = conversationVolume.owner ?: return
        if (!current(conversationAddress)) cancelConversation(owner, restoreVolume = false)
    }

    /** Retiring a transport must never resume media or restore another route's volume. */
    @Synchronized
    fun cancelConversation(owner: Any, restoreVolume: Boolean = true) {
        if (pendingSpeech?.owner === owner) pendingSpeech = null
        if (!conversationVolume.owns(owner)) return
        volumeTransition?.let(handler::removeCallbacks)
        volumeTransition = null
        conversationPause = ConversationPause.NONE
        val current = runCatching { audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(-1)
        val allowed = restoreVolume && current >= 0 && isMediaRoute(conversationAddress)
        val pending = allowed && runCatching { restoreConversationVolume(current, owner) }
            .onFailure { Log.w("MediaController", "Could not restore conversation volume", it) }
            .getOrDefault(false)
        if (pending) {
            volumeTransition = object : Runnable {
                override fun run() = synchronized(this@MediaController) {
                    if (volumeTransition === this) cancelConversation(owner)
                }
            }.also { handler.postDelayed(it, 50) }
            return
        }
        conversationVolume.cancel(current, owner, restoreAllowed = false)
        conversationAddress = null
    }

    private fun restoreConversationVolume(current: Int, owner: Any): Boolean {
        val restore = conversationVolume.cancellationStep(current, owner)
        if (restore != null) writeConversationVolume(current, restore, owner)
        return conversationVolume.awaitingReadback
    }

    private fun writeConversationVolume(current: Int, level: Int, owner: Any, stillCurrent: () -> Boolean = { true }) {
        // A swipe or volume scale change during the route check retires the whole fade.
        val unchanged = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC) == conversationVolume.originalMaximum &&
            audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) == current
        if (!unchanged || !isMediaRoute(conversationAddress) || !stillCurrent()) {
            conversationVolume.releaseVolume()
            return
        }
        runCatching { audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, level, 0) }
            .onFailure { Log.w("MediaController", "Checking volume after failed write", it) }
        // Confirm synchronous changes now so a subsequent user mute always wins.
        conversationVolume.observe(audioManager.getStreamVolume(AudioManager.STREAM_MUSIC), owner)
    }

    // Exclude other volume writers while the repair or test runs. Playback callbacks
    // must still be able to take the monitor during Binder waits and repair ramps.
    private inline fun <T> withVolumeReservation(waitForSpeech: Boolean, action: () -> T): T? {
        synchronized(this) {
            if (volumeReserved || microphoneCaptureActive) return null
            if (conversationVolume.speaking || volumeTransition != null) return null
            // A routine sync poll can wait for the second speech report. An explicit test interrupts it.
            if (waitForSpeech && pendingSpeech?.fresh(SystemClock.elapsedRealtime()) == true) return null
            pendingSpeech = null
            volumeReserved = true
        }
        try {
            return action()
        } finally {
            synchronized(this) { volumeReserved = false }
        }
    }

    internal fun withIdleMediaVolume(action: () -> Unit) = withVolumeReservation(waitForSpeech = true, action) != null

    internal suspend fun <T> withFitVolume(action: suspend () -> T): T? = withVolumeReservation(waitForSpeech = false) { action() }

    internal fun isMediaRoute(address: String?): Boolean = address != null && runCatching {
        audioManager.getAudioDevicesForAttributes(mediaAttributes).singleOrNull()?.address
            ?.equals(address, ignoreCase = true) == true
    }.getOrDefault(false)

    private fun updateConversationPause(canResume: () -> Boolean, stillCurrent: () -> Boolean) {
        if (conversationPause == ConversationPause.NONE) return
        observeConversationPlayback(audioManager.isMusicActive)
        // A short phrase can end before the player finishes processing Pause.
        if (conversationVolume.speaking || conversationPause == ConversationPause.REQUESTED) return
        val pausedByApp = conversationPause == ConversationPause.PAUSED
        conversationPause = ConversationPause.NONE
        if (!pausedByApp || audioManager.mode != AudioManager.MODE_NORMAL || !canResume()) return
        if (isMediaRoute(conversationAddress) && stillCurrent()) {
            sendMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY)
        }
    }

    private fun runVolumeTransition(owner: Any, stillCurrent: () -> Boolean, delayMs: Long = 0L,
        canResume: () -> Boolean = { false }) {
        volumeTransition?.let(handler::removeCallbacks)
        volumeTransition = object : Runnable {
            override fun run() = synchronized(this@MediaController) {
                if (volumeTransition !== this) return@synchronized
                try {
                    val current = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                    // The active output can change while the volume read is in flight.
                    if (!isMediaRoute(conversationAddress)) {
                        cancelConversation(owner, restoreVolume = false)
                        return@synchronized
                    }
                    if (!stillCurrent()) {
                        cancelConversation(owner)
                        return@synchronized
                    }
                    updateConversationPause(canResume, stillCurrent)
                    val next = conversationVolume.step(current, owner)
                    if (next != null) writeConversationVolume(current, next, owner, stillCurrent)
                    if (next != null || conversationVolume.awaitingReadback ||
                        conversationPause == ConversationPause.REQUESTED) {
                        handler.postDelayed(this, 50)
                    } else if (conversationVolume.speaking) {
                        // Keep observing manual volume and route changes after reaching the ducked level.
                        handler.postDelayed(this, 250)
                    } else {
                        volumeTransition = null
                    }
                } catch (error: RuntimeException) {
                    Log.w("MediaController", "Could not adjust conversation volume", error)
                    cancelConversation(owner, restoreVolume = false)
                }
            }
        }.also { handler.postDelayed(it, delayMs) }
    }
}
