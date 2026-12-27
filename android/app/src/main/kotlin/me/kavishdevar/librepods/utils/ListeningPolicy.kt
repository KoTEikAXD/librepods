/* SPDX-License-Identifier: GPL-3.0-or-later */
package me.kavishdevar.librepods.utils

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log2
import kotlin.math.sinh
import kotlin.math.sqrt

/** Keep actual presentations separate from the model's lower-bound constraints. */
internal class ListeningPolicy {
    private var seen = emptyList<ListeningSample>()
    private var openingSize = 0
    private val deleted = mutableListOf<ListeningSample>()
    private var pending: Pair<Double, Double>? = null
    var retained: List<ListeningSample> = emptyList()
        private set
    var covered = false
        private set
    var limitedBands = emptySet<Int>()
        private set

    fun next(history: List<ListeningSample>, initialCount: Int): Pair<Double, Double>? {
        require(history.size in 1..MAX_TRIALS && initialCount in 0..history.size)
        require(seen.isEmpty() || initialCount == openingSize)
        require(history.take(seen.size) == seen)
        if (history.size == seen.size) return pending
        var active = retained + modelRows(history.drop(seen.size))
        // A clamped request can otherwise win every remaining trial. Count
        // presentations even when the model later prunes a response.
        val exhausted = history.asSequence()
            .filter { !it.heard && it.level + listeningOffset(it.hz) == -43.0 }
            .groupingBy { it.hz }.eachCount().filterValues { it >= MAX_CEILING_MISSES }.keys
        var fit = evaluate(active, exhausted)
        val capped = history.size == MAX_TRIALS || active.size >= MAX_TRIALS
        if (!capped && fit.next != null && active.size - initialCount >= 5) {
            val (removed, kept) = active.partition { contradicts(it, fit.crossings) }
            if (removed.isNotEmpty() && kept.isNotEmpty()) {
                fit = evaluate(kept, exhausted)
                active = kept
                deleted += removed
            }
        }
        seen = history.toList()
        openingSize = initialCount
        retained = active
        covered = fit.covered
        limitedBands = if (covered) constrainedBands(fit) else emptySet()
        // Also bound actual presentations, including discarded observations.
        pending = if (capped) null else fit.next
        return pending
    }

    private data class Fit(val crossings: DoubleArray, val next: Pair<Double, Double>?, val covered: Boolean)

    private fun modelRows(added: List<ListeningSample>) = buildList {
        for (sample in added) {
            // Opening levels may be below the adaptive grid's minimum.
            require(!sample.constraint && sample.hz in 250.0..8000.0 &&
                sample.level + listeningOffset(sample.hz) in -84.0..-43.0)
            // 24A446 inserts a constraint before a heard minimum. It never
            // plays this level. The lower digital ceiling cannot imply a hit.
            if (sample.heard && sample.level == levels.first()) {
                add(sample.copy(level = levels.first() - 1, heard = false, constraint = true))
            }
            add(sample)
        }
    }

    // A numeric estimate needs real responses on both sides of the crossing.
    private fun constrainedBands(fit: Fit): Set<Int> {
        if (retained.none { it.constraint }) return emptySet()
        val real = retained.filterNot { it.constraint }
        val coords = DoubleArray(real.size) { ListeningModel.coordinate(real[it].hz) }
        return grid.indices.mapNotNullTo(mutableSetOf()) { i ->
            val band = grid[i]
            val hz = band.hz.toInt()
            hz.takeIf { band.hz == hz.toDouble() && hz in RelativeListening.trims &&
                band.adjustment(real, coords, fit.crossings[i]) != null }
        }
    }

    private fun evaluate(samples: List<ListeningSample>, exhausted: Set<Double>): Fit {
        val model = ListeningModel(samples)
        val coordinates = DoubleArray(samples.size) { ListeningModel.coordinate(samples[it].hz) }
        val crossings = DoubleArray(grid.size)
        var best = Double.NEGATIVE_INFINITY
        var complete = true
        var next: Pair<Double, Double>? = null
        for ((i, band) in grid.withIndex()) {
            val curve = Array(levels.size) { model.prediction(band.hz, levels[it]) }
            val crossing = crossing(curve)
            crossings[i] = crossing
            val adjustment = band.adjustment(samples, coordinates, crossing)
            if (adjustment != null) complete = false
            if (adjustment == null || band.hz in exhausted) continue
            for ((j, level) in levels.withIndex()) {
                if (level !in band.low..band.high) continue
                val score = information(curve[j])
                // Ascending frequency, then level. Keep the first equal maximum.
                if (score > best) {
                    best = score
                    next = band.hz to (level + adjustment).coerceIn(band.low, band.high)
                }
            }
        }
        return Fit(crossings, next, complete)
    }

    private fun crossing(curve: Array<ListeningModel.Prediction>): Double {
        if (curve.all { it.probability < 0.5 }) return levels.last()
        if (curve.all { it.probability > 0.5 }) return levels.first()
        val i = curve.indexOfFirst { it.probability > 0.5 }.coerceAtLeast(1)
        val a = curve[i - 1].probability
        val b = curve[i].probability
        if (a == b) return levels[i - 1]
        return (levels[i - 1] + STEP * (0.5 - a) / (b - a)).coerceIn(levels.first(), levels.last())
    }

    private fun information(prediction: ListeningModel.Prediction): Double {
        val p = prediction.probability.coerceIn(1e-5, 0.99999)
        val scale = sqrt(prediction.variance + 1.0887930451518013)
        val z = prediction.mean / scale
        return -p * log2(p) - (1 - p) * log2(1 - p) - 1.0434524642511518 * exp(-0.5 * z * z) / scale
    }

    private fun contradicts(sample: ListeningSample, crossings: DoubleArray): Boolean {
        val u = ListeningModel.coordinate(sample.hz)
        // Once a region lost a response, keep subsequent evidence there.
        if (deleted.any { abs(it.level - sample.level) <= 1 && abs(ListeningModel.coordinate(it.hz) - u) <= 1 })
            return false
        val i = grid.indexOfFirst { it.u >= u }.coerceAtLeast(1)
        val t = (u - grid[i - 1].u) / (grid[i].u - grid[i - 1].u)
        val fitted = crossings[i - 1] + t * (crossings[i] - crossings[i - 1])
        return if (sample.heard) sample.level < fitted - 4.0 else sample.level > fitted + 4.0
    }

    private class Band(val hz: Double) {
        val u = ListeningModel.coordinate(hz)
        val width = when (hz) {
            250.0, 1000.0, 4000.0, 8000.0 -> 1.2
            500.0, 6000.0 -> 1.6
            else -> 2.2
        }
        private val offset = listeningOffset(hz)
        val low = maxOf(levels.first(), -84.0 - offset)
        val high = minOf(levels.last(), -43.0 - offset)

        /** A band with enough responses on both sides needs no further trials. */
        fun adjustment(samples: List<ListeningSample>, coordinates: DoubleArray, crossing: Double): Double? {
            var heard = 0
            var missed = 0
            for ((j, sample) in samples.withIndex()) {
                if (abs(coordinates[j] - u) > width || abs(sample.level - crossing) > 12.5) continue
                if (sample.heard) heard++ else missed++
            }
            if (heard >= 2 && missed >= 2) return null
            return if (heard + missed >= 3) 1.5 * (missed - heard) else 0.0
        }
    }

    private companion object {
        const val MAX_CEILING_MISSES = 3
        const val MAX_TRIALS = 85
        const val STEP = 2.5
        val levels = DoubleArray(39) { -10.0 + STEP * it }

        // 35 equally spaced transformed frequencies plus six exact anchors.
        val grid = buildList {
            val start = ListeningModel.coordinate(250.0)
            val end = ListeningModel.coordinate(8000.0)
            add(Band(250.0))
            for (i in 1..33) add(Band(600 * sinh((start + (end - start) * i / 34) / 6)))
            add(Band(8000.0))
            for (hz in listOf(500, 1000, 2000, 3000, 4000, 6000)) add(Band(hz.toDouble()))
        }.sortedBy { it.u }
    }
}
