/* SPDX-License-Identifier: GPL-3.0-or-later */
package me.kavishdevar.librepods.utils

import kotlin.math.abs
import kotlin.random.Random

/**
 * Relative listening experiment. All levels are digital sine peaks. The grid is a
 * fixed hypothesis, independent of the listener, their PDFs and stored fitting.
 * These trims are the differences from the 1 kHz knot in the 24A446 B788
 * standard curve. Compare the alternate curve offline against the same raw data.
 */
internal object RelativeListening {
    const val DISPATCH_GRACE_MS = 100L
    val trims = mapOf(250 to 10.75, 500 to 2.75, 1000 to 0.0, 2000 to 2.75,
        3000 to 2.0, 4000 to 1.25, 6000 to -2.5, 8000 to -0.5)

    enum class Status { OK, BELOW, ABOVE, LIMITED, INCONSISTENT }

    class Point(val hz: Int, val status: Status, val peak: Double? = null) {
        init {
            require(hz in trims && (status == Status.OK) == (peak != null))
            require(peak == null || peak in -84.0..-43.0)
        }
    }

    // Move by 6 dB until bracketed. At the 3 dB boundary require two votes
    // on each side, resolving a split with a third trial. Never extrapolate.
    class Search(val hz: Int, repeat: Boolean = false, seed: Double? = null) {
        private val anchor = -66.0 + trims.getValue(hz)
        private val grid = (-14..14).map { anchor + 3 * it }.filter { it in -84.0..-43.0 }
        private val votes = IntArray(grid.size)
        private val presentations = IntArray(grid.size)
        private var position = if (seed != null) grid.indices.minBy { abs(grid[it] - seed) }
            else grid.indexOf(anchor) + if (repeat) 1 else 0
        private var attempts = 0
        val peak get() = grid[position]

        fun record(heard: Boolean): Point? {
            votes[position] += if (heard) 1 else -1
            // A 2:1 majority is as decisive as two agreeing presentations.
            if (++presentations[position] == 3) votes[position] *= 2
            attempts++
            val upper = votes.indexOfFirst { it > 0 }
            val lower = votes.indexOfLast { it < 0 }
            if (attempts > 13) error("Search already ended")
            when {
                votes.first() >= 2 -> return Point(hz, Status.BELOW)
                votes.last() <= -2 -> return Point(hz, Status.ABOVE)
                votes[position] == 0 -> Unit
                upper == -1 -> position = minOf(lower + 2, grid.lastIndex)
                lower == -1 -> position = maxOf(upper - 2, 0)
                upper <= lower -> return Point(hz, Status.INCONSISTENT)
                upper > lower + 1 -> position = (upper + lower) / 2
                votes[upper] < 2 -> position = upper
                votes[lower] > -2 -> position = lower
                else -> return Point(hz, Status.OK, grid[upper])
            }
            return if (attempts == 13) Point(hz, Status.INCONSISTENT) else null
        }
    }

    // No UI cue at presentation time. The UI can only submit a single response
    // inside the current playback interval, including during silent controls.
    class Responses(private val uptimeMs: () -> Long) {
        private var onTap: ((Long, Long, String) -> Unit)? = null
        @Synchronized fun observe(callback: (Long, Long, String) -> Unit) {
            check(!accepting)
            onTap = callback
        }
        private var accepting = false
        private var firstPulseMs = 0L
        private var heard = false
        @Synchronized fun openAt(pulseUptimeMs: Long) {
            check(!accepting)
            firstPulseMs = pulseUptimeMs
            accepting = true
            heard = false
        }
        @Synchronized fun tap(downMs: Long) {
            // A delayed close must not extend the grace period for in-window presses.
            val dispatched = uptimeMs()
            val deadline = firstPulseMs + RelativeAudio.RESPONSE_MS
            val kind = when {
                !accepting -> "outside"
                downMs < firstPulseMs -> "early"
                downMs >= deadline || dispatched > deadline + DISPATCH_GRACE_MS -> "late"
                heard -> "duplicate"
                else -> "heard"
            }
            if (kind == "heard") heard = true
            onTap?.invoke(downMs, dispatched, kind)
        }
        @Synchronized fun remainingMs(): Long {
            check(accepting)
            // Accept delivery through the last inclusive millisecond even when
            // opening and closing AudioTrack observations had different lag.
            return (firstPulseMs + RelativeAudio.RESPONSE_MS + DISPATCH_GRACE_MS + 1 - uptimeMs()).coerceAtLeast(0)
        }
        @Synchronized fun close(): Boolean {
            check(accepting)
            accepting = false
            return heard
        }
        @Synchronized fun reset() {
            onTap = null
            accepting = false
            heard = false
        }
    }

    // The fresh iPhone sequence, expressed on a relative source scale. A digital
    // starting peak is not Apple's 60 dB HL. Carry every observation into the model.
    private class Opening {
        private val order = listOf(1000, 2000, 4000, 8000, 500, 250)
        private var index = 0
        private var previous: Boolean? = null
        private var anchor = -60.0
        val done get() = index == order.size
        val hz get() = order[index]
        var peak = anchor
            private set

        fun record(heard: Boolean) {
            val level = peak - trims.getValue(hz)
            val step = if (heard) -10.0 else 10.0
            val bracket = hz == 1000 || hz == 8000 || hz == 250
            val reverse = previous != null && previous != heard
            val limit = if (heard) peak == -84.0 else peak == -43.0
            val advance = !bracket || reverse || limit
            if (advance) {
                if (hz == 1000) anchor = level + step
                index++
                if (done) return
            }
            previous = if (advance) null else heard
            val next = if (advance && hz == 500) anchor else level + step
            peak = (next + trims.getValue(hz)).coerceIn(-84.0, -43.0)
        }
    }

    enum class Stage { OPENING, ADAPTIVE, SILENCE, CONFIRMATION }

    data class Probe(val hz: Double, val peak: Double, val stage: Stage) {
        val level get() = peak - listeningOffset(hz)
        val silent get() = stage == Stage.SILENCE
    }

    class Ear(val right: Boolean, private val random: Random = Random.Default) {
        var streamObserverAvailable = false
            internal set
        private val opening = Opening()
        private val history = mutableListOf<ListeningSample>()
        private val policy = ListeningPolicy()
        private var initialCount = 0
        private var adaptive: Probe? = null
        private val catches = setOf(random.nextInt(3, 10), random.nextInt(14, 19))
        private var trial = 0
        private var points = emptyList<Point>()
        private val pending = mutableListOf<Search>()
        private val round = ArrayDeque<Search>()
        private val checked = mutableListOf<Point>()
        val limitedBands get() = policy.limitedBands
        val maskedFit get() = policy.retained.any { !it.constraint && it.interference }
        var maskedGroups = 0
            private set
        private val maskedChecks = mutableSetOf<Int>()
        fun maskedCheck(hz: Int) = hz in maskedChecks
        val confirmations get() = checked.sortedBy { it.hz }
        val repeating get() = points.isNotEmpty()
        val blank get() = opening.done && trial in catches
        val probe: Probe get() {
            check(!finished)
            if (!opening.done) return Probe(opening.hz.toDouble(), opening.peak, Stage.OPENING)
            if (blank) return Probe(1000.0, -84.0, Stage.SILENCE)
            return adaptive ?: round.first().let { Probe(it.hz.toDouble(), it.peak, Stage.CONFIRMATION) }
        }
        val hz get() = probe.hz
        val peak get() = probe.peak
        var issue: String? = null
            private set
        val finished get() = issue != null || checked.size == confirmationBands.size
        val usable get() = finished && issue == null

        fun next(): FloatArray? = when {
            finished -> null
            blank -> FloatArray(RelativeAudio.FRAMES * 2)
            else -> HearingBench.listeningTrain(hz, right, peak)
        }

        // Only advance after a usable group. The player can replay the pending
        // probe after noise without advancing the policy, controls or votes.
        fun record(heard: Boolean, interference: Boolean = false) {
            val current = probe
            if (opening.done) trial++
            if (current.silent) {
                if (heard) issue = "A tap landed in a silent interval. Rest a moment and retry this ear."
                return
            }
            if (interference) {
                maskedGroups++
                if (repeating) maskedChecks += current.hz.toInt()
            }
            if (repeating) return confirm(heard)
            history += ListeningSample(current.hz, current.level, heard, interference)
            if (!opening.done) {
                opening.record(heard)
                if (!opening.done) return
                initialCount = history.size
            }
            adaptive = policy.next(history, initialCount)?.let { (hz, level) ->
                Probe(hz, (level + listeningOffset(hz)).coerceIn(-84.0, -43.0), Stage.ADAPTIVE)
            }
            if (adaptive == null) completeModel(current.hz)
        }

        private fun completeModel(lastHz: Double) {
            if (!policy.covered) {
                issue = "Some pitches couldn’t be measured within the test range. No estimate was saved."
                return
            }
            if (policy.retained.filterNot { it.constraint }.map { it.heard }.distinct().size < 2) {
                issue = "There weren’t enough consistent responses across the tested range. Rest and retry this ear."
                return
            }
            points = ListeningModel(policy.retained).thresholds().map { (hz, level) ->
                val peak = level + listeningOffset(hz.toDouble())
                when {
                    !peak.isFinite() -> Point(hz, Status.INCONSISTENT)
                    hz in limitedBands -> Point(hz, Status.LIMITED)
                    level <= -10.0 || peak < -84.0 -> Point(hz, Status.BELOW)
                    peak > -43.0 -> Point(hz, Status.ABOVE)
                    else -> Point(hz, Status.OK, peak)
                }
            }.sortedBy { it.hz }
            // Independent, listener-blind checks. Neither their starting points
            // nor their votes use fitted thresholds or a previous hearing test.
            confirmationBands.mapTo(pending) { Search(it, repeat = it == 1000) }
            refill(lastHz)
        }

        private fun confirm(heard: Boolean) {
            val current = round.removeFirst()
            current.record(heard)?.let {
                checked += it
                pending.remove(current)
            }
            if (finished) {
                if (!agrees(1000)) issue = "The two 1 kHz checks didn’t agree or were outside the range. Retry in a quiet room."
            } else if (round.isEmpty()) refill(current.hz.toDouble())
        }

        private fun refill(lastHz: Double) {
            pending.shuffle(random)
            if (pending.size > 1 && pending.first().hz.toDouble() == lastHz) pending += pending.removeAt(0)
            round.addAll(pending)
        }

        fun agrees(hz: Int): Boolean {
            val estimate = points.firstOrNull { it.hz == hz }?.peak ?: return false
            val check = checked.firstOrNull { it.hz == hz }?.peak ?: return false
            return abs(estimate - check) <= 6.0
        }

        fun readings(): List<Point> {
            check(usable)
            return points
        }
    }

    private val confirmationBands = listOf(1000, 2000, 3000, 4000, 6000)

    fun csv(left: Ear, right: Ear): String = buildString {
        require(!left.right && right.right)
        append("ear,hz,peak_dbfs,status")
        for (ear in listOf(left, right)) {
            val side = if (ear.right) "R" else "L"
            for (p in ear.readings()) {
                val status = if (p.status == Status.OK && ear.maskedFit) "ok_noise" else p.status.name.lowercase()
                append("\n$side,${p.hz},${p.peak ?: ""},$status")
            }
        }
    }
}
