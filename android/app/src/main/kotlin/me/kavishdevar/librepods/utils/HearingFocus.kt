/* SPDX-License-Identifier: GPL-3.0-or-later */
package me.kavishdevar.librepods.utils

import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import java.util.concurrent.atomic.AtomicBoolean

// Routing can be unsettled while priming. Once confirmed, even a brief handoff
// observed only by the player ends permission to restore the previous volume.
internal class HearingPlaybackRoute {
    val interrupted = AtomicBoolean()
    @Volatile var confirmed = false

    fun accepts(matches: Boolean): Boolean {
        if (confirmed && !matches) interrupted.set(true)
        return matches && !interrupted.get()
    }
}

// Exclusive focus also covers short notification sounds when the user has
// not granted Modes access. Never resume a measurement on focus regain.
internal fun hearingFocus(attributes: AudioAttributes, interrupted: AtomicBoolean, onLoss: () -> Unit = {}) =
    AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
        .setAudioAttributes(attributes)
        .setWillPauseWhenDucked(true)
        .setOnAudioFocusChangeListener({ change ->
            if (change < 0) {
                interrupted.set(true)
                onLoss()
            }
        }, Handler(Looper.getMainLooper()))
        .build()

internal suspend fun <T> AudioManager.withRoomFocus(stop: AtomicBoolean, run: suspend () -> T): T? =
    // A conversation pause can look idle while Play is still scheduled.
    MediaController.withFitVolume {
        fun idle() = mode == AudioManager.MODE_NORMAL && !isMusicActive &&
            activePlaybackConfigurations.isEmpty() && activeRecordingConfigurations.isEmpty() && !stop.get()
        if (stop.get() || !idle()) return@withFitVolume null
        val focus = hearingFocus(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build(), stop)
        try {
            // AudioManager registers the listener before the service grants or denies focus.
            if (requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED && idle()) run() else null
        } finally {
            abandonAudioFocusRequest(focus)
        }
    }
