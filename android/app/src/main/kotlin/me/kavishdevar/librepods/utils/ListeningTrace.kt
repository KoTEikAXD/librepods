/* SPDX-License-Identifier: GPL-3.0-or-later */
package me.kavishdevar.librepods.utils

import me.kavishdevar.librepods.core.bluetooth.aacp.ListeningNoise
import me.kavishdevar.librepods.utils.RelativeListening.Probe

/** All trial times are offsets from this attempt. Sensor times are relative
 * to the first pulse at the Android playback head, before Bluetooth latency. */
internal class ListeningTrace(private val start: Long, private val uptimeStart: Long = start) {
    companion object {
        fun start(uptime: () -> Long, elapsed: () -> Long): ListeningTrace {
            // Avoid shifting every sensor cutoff if we cross a tick between reads.
            var before = uptime()
            repeat(4) {
                val value = elapsed()
                val after = uptime()
                if (before == after) return ListeningTrace(value, before)
                before = after
            }
            return ListeningTrace(elapsed(), before)
        }
    }

    // AudioTrack observations and Android touches share uptime. The noise sensor uses elapsed time.
    fun elapsed(uptime: Long) = start + (uptime - uptimeStart)

    class Trial(val probe: Probe, val startMs: Long, val volume: Int) {
        var sentMs: Long? = null
        var queuedMs: Long? = null
        var pulseMs: Long? = null
        var endMs: Long? = null
        var verified = false
        var heard: Boolean? = null
        var masked: Boolean? = null
        var disposition = "interrupted"
        var frames = emptyList<ListeningNoise>()
    }

    private val trials = mutableListOf<Trial>()
    private data class Touch(val down: Long, val dispatch: Long, val kind: String)
    private val taps = mutableListOf<Touch>()
    private var dropped = 0
    val hasTrials get() = trials.isNotEmpty()

    fun begin(probe: Probe, now: Long, volume: Int): Trial =
        Trial(probe, now, volume).also { trials += it }

    // Recorded under the response lock. Detach the callback before serialization.
    fun tap(down: Long, dispatch: Long, kind: String) {
        if (taps.size < 2048) taps += Touch(elapsed(down), elapsed(dispatch), kind) else dropped++
    }

    fun csv(ear: RelativeListening.Ear, outcome: String, restored: Boolean): String = buildString {
        val side = if (ear.right) "R" else "L"
        append("ear,trial,phase,hz,peak_dbfs,model_level,begin_ms,sent_ms,queued_ms,first_pulse_ms,end_ms," +
            "media,bt_before,bt_after,heard,masked,disposition,frames_ms_auditory_instant_stationary," +
            "taps_down_dispatch_kind,dropped_taps,session,no_restore_warning,model_hz_dbfs_status,check_hz_dbfs_status")
        var cursor = 0
        fun levels(points: List<RelativeListening.Point>) = points.joinToString(";") {
            "${it.hz}|${it.peak ?: ""}|${it.status.name.lowercase()}"
        }
        for ((i, row) in trials.withIndex()) {
            val probe = row.probe.takeUnless { it.silent }
            val frames = row.frames.joinToString(";") {
                "${it.elapsedMs}|${it.auditory}|${it.instant}|${it.stationary}"
            }
            val limit = trials.getOrNull(i + 1)?.startMs ?: Long.MAX_VALUE
            val touches = buildString {
                while (cursor < taps.size && taps[cursor].dispatch < limit) {
                    val tap = taps[cursor++]
                    if (isNotEmpty()) append(';')
                    append("${tap.down - start}|${tap.dispatch - start}|${tap.kind}")
                }
            }
            val last = i == trials.lastIndex
            val completed = last && restored && outcome == "complete"
            append('\n')
            append(listOf(
                side, i + 1, row.probe.stage, probe?.hz, probe?.peak, probe?.level, row.startMs - start,
                row.sentMs?.minus(start), row.queuedMs?.minus(start), row.pulseMs?.minus(start),
                row.endMs?.minus(start), RelativeAudio.LEVEL, row.volume, row.volume.takeIf { row.verified },
                row.heard, row.masked, row.disposition, frames,
                touches, dropped, outcome, restored,
                if (completed && ear.usable) levels(ear.readings()) else "",
                if (last) levels(ear.confirmations) else "",
            ).joinToString(",") { it?.toString().orEmpty() })
        }
    }
}

/** A rejected presentation never advances the model or the silent controls. */
internal class ListeningRetries {
    private var maskedAttempts = 0

    fun score(row: ListeningTrace.Trial, roomOK: Boolean): Boolean {
        val probe = row.probe
        val heard = checkNotNull(row.heard)
        if (!probe.silent) row.masked = ListeningInterference.masked(probe.hz, probe.level, heard, row.frames)
        if (!roomOK) {
            row.disposition = "room_retry"
            return false
        }
        if (row.masked == true) {
            // The 24A446 limit of two includes the first flagged presentation.
            maskedAttempts++
            if (!heard && probe.level >= 0.0 && maskedAttempts < 2) {
                row.disposition = "masked_retry"
                return false
            }
        }
        maskedAttempts = 0
        row.disposition = if (probe.silent) "control" else "accepted"
        return true
    }
}
