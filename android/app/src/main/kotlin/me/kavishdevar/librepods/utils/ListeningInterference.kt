/* SPDX-License-Identifier: GPL-3.0-or-later */
package me.kavishdevar.librepods.utils

import kotlin.math.abs
import kotlin.math.roundToInt
import me.kavishdevar.librepods.core.bluetooth.aacp.ListeningNoise

/** Trial-specific 24A446 noise model. SPL0 does not identify the ear or frequency
 * behind byte 41. This estimate cannot establish the acoustic level of a tone. */
internal object ListeningInterference {
    // B788 auditory SNR corrections, in 100 Hz steps from 100 through 8100 Hz.
    private val correction = intArrayOf(
        104, 104, 104, 103, 103, 101, 100, 99, 98, 97,
        96, 96, 95, 95, 94, 94, 94, 94, 94, 94,
        94, 94, 94, 94, 94, 94, 94, 94, 94, 93,
        94, 94, 94, 94, 94, 94, 94, 94, 94, 94,
        94, 95, 95, 95, 96, 96, 96, 97, 97, 97,
        98, 98, 99, 99, 99, 100, 100, 100, 101, 101,
        101, 101, 101, 101, 101, 101, 100, 100, 100, 100,
        100, 100, 100, 100, 100, 100, 100, 100, 99, 99,
        99,
    )

    /** Receive times are relative to the first pulse, oldest first. Null means
     * the trial lacks usable timing or measurements for a decision. */
    fun masked(hz: Double, level: Double, heard: Boolean, frames: List<ListeningNoise>): Boolean? {
        if (hz !in 250.0..8000.0 || !level.isFinite()) return null
        // Take the prefix of each rolling history. A short history still needs
        // more than half of the configured 10 or 25 votes, respectively.
        val auditory = frames.takeLast(20).take(10)
        val instant = frames.takeLast(30).take(25)
        if (!aligned(frames, auditory)) return null

        // Undo the experiment's fixed shift for this comparison only. The normal
        // stimulus curve is interpolated, while the correction rounds halves up.
        val index = (hz / 100).roundToInt() - 1
        val tone = level + (listeningOffset(hz) - LISTENING_SHIFT) + correction[index]
        val auditoryLimit = if (heard) -1000.0 else 5.0
        val instantLimit = if (heard) -1000.0 else -100.0
        val validAuditory = auditory.all { validAuditoryLevel(it.auditory) }
        val validInstant = instant.all { it.instant.isFinite() && it.instant > -128f }
        // The instantaneous branch has zero tone weight. Stationary noise only
        // participates in the independent room check.
        if (validInstant && instant.count { -it.instant < instantLimit } >= 13) return true
        if (validAuditory && auditory.count { tone - it.auditory < auditoryLimit } >= 6) return true
        return if (validAuditory && validInstant) false else null
    }

    private fun validAuditoryLevel(level: Float) = level.isFinite() && level != 0f && level != -128f

    // Android receive-time guard for the observed ~10 Hz stream. Allow batching
    // and three periods of jitter, but require coverage near the pulse train.
    private fun aligned(frames: List<ListeningNoise>, auditory: List<ListeningNoise>): Boolean {
        if (auditory.size < 10 || frames.first().elapsedMs < -1_000L ||
            frames.last().elapsedMs !in RelativeAudio.RESPONSE_MS - 300L..RelativeAudio.RESPONSE_MS.toLong()) return false
        for (i in 1 until frames.size) {
            if (frames[i].elapsedMs - frames[i - 1].elapsedMs !in 0L..300L) return false
        }
        return abs(auditory.first().elapsedMs - 100L) <= 300L && abs(auditory.last().elapsedMs - 1_000L) <= 300L
    }
}
