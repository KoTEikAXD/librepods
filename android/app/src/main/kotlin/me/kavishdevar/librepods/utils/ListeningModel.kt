/* SPDX-License-Identifier: GPL-3.0-or-later */
package me.kavishdevar.librepods.utils

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asinh
import kotlin.math.exp
import kotlin.math.sqrt

/** Level is on the experiment's relative scale. Interference is separate history metadata. */
internal data class ListeningSample(
    val hz: Double,
    val level: Double,
    val heard: Boolean,
    val interference: Boolean = false,
    val constraint: Boolean = false,
)

/** One ear's active history, using the logistic Gaussian process from the 24A446 reconstruction. */
internal class ListeningModel(samples: List<ListeningSample>) {
    data class Prediction(val mean: Double, val variance: Double, val probability: Double)

    private val coordinates = DoubleArray(samples.size) { coordinate(samples[it].hz) }
    private val levels = DoubleArray(samples.size) { samples[it].level }
    private val residual = DoubleArray(samples.size)
    private val lower = Array(samples.size) { DoubleArray(it + 1) }
    private val curves = mutableMapOf<Double, Curve>()

    init {
        require(samples.isNotEmpty() && levels.all { it.isFinite() })
        fit(samples)
    }

    private val projectedLevels = levels.copyOf().also { forwardSolve(it) }
    private val meanSlope = levels.dot(residual)
    private val varianceQuadratic = 1.0 - projectedLevels.dot(projectedLevels)

    fun prediction(hz: Double, level: Double): Prediction {
        require(level.isFinite())
        return curves.getOrPut(hz) { curve(coordinate(hz)) }.prediction(level)
    }

    /**
     * The final 85 x 100 grid spans the observed levels with five units of padding.
     * Clamp each 50% crossing to the relative session bounds before interpolating
     * in transformed frequency. The trial-selection grid has different spacing.
     */
    fun thresholds(): Map<Int, Double> {
        val frequencies = grid(coordinate(250.0), coordinate(8000.0), 85)
        val queryLevels = grid(levels.min() - 5.0, levels.max() + 5.0, 100)
        val probabilities = DoubleArray(queryLevels.size)
        val crossings = DoubleArray(frequencies.size) { i ->
            val row = curve(frequencies[i])
            for (j in queryLevels.indices) {
                probabilities[j] = row.prediction(queryLevels[j]).probability
            }
            interpolate(probabilities, queryLevels, 0.5).coerceIn(-10.0, 85.0)
        }
        return bands.associateWith { interpolate(frequencies, crossings, coordinate(it.toDouble())) }
    }

    // At fixed frequency the cross-kernel is k + level * levels. For LLᵀ = C + W⁻¹
    // its contribution to variance is the squared norm of L⁻¹(k + level * levels).
    // Project the two vectors once so each subsequent level costs constant time.
    private fun curve(u: Double): Curve {
        val cross = DoubleArray(levels.size) { kernel(coordinates[it] - u) }
        val meanIntercept = cross.dot(residual)
        forwardSolve(cross)
        return Curve(
            meanIntercept,
            SELF_COVARIANCE - cross.dot(cross),
            -2.0 * cross.dot(projectedLevels),
        )
    }

    private inner class Curve(
        val meanIntercept: Double,
        val varianceIntercept: Double,
        val varianceSlope: Double,
    ) {
        fun prediction(level: Double): Prediction {
            val mean = meanIntercept + meanSlope * level
            val variance = varianceIntercept + level * (varianceSlope + varianceQuadratic * level)
            return Prediction(mean, variance, sigmoid(mean / sqrt(1.0 + PI * variance / 8.0)))
        }
    }

    private fun fit(samples: List<ListeningSample>) {
        val covariance = Array(samples.size) { i ->
            DoubleArray(samples.size) { j ->
                if (i == j) SELF_COVARIANCE + levels[i] * levels[i]
                else kernel(coordinates[i] - coordinates[j]) + levels[i] * levels[j]
            }
        }
        val latent = DoubleArray(samples.size)
        val inverseWeights = DoubleArray(samples.size)
        val solution = DoubleArray(samples.size)
        var delta = Double.POSITIVE_INFINITY
        for (iteration in 0..MAX_UPDATES) {
            for (i in latent.indices) {
                val p = sigmoid(latent[i])
                residual[i] = (if (samples[i].heard) 1.0 else 0.0) - p
                inverseWeights[i] = 1.0 / maxOf(p * (1.0 - p), 1e-5)
                solution[i] = latent[i] + residual[i] * inverseWeights[i]
            }
            // Multiplying the update by W⁻¹ gives a symmetric positive definite
            // system. Keep the final factor and residual for all predictions.
            factor(covariance, inverseWeights)
            if (iteration == MAX_UPDATES || delta <= 1e-9) break
            forwardSolve(solution)
            backwardSolve(solution)
            delta = 0.0
            for (i in latent.indices) {
                val next = covariance[i].dot(solution)
                delta = maxOf(delta, abs(next - latent[i]))
                latent[i] = next
            }
        }
    }

    // Cholesky decomposition reuses the same triangular storage on every iteration.
    private fun factor(covariance: Array<DoubleArray>, inverseWeights: DoubleArray) {
        for (i in lower.indices) {
            val row = lower[i]
            for (j in 0..i) {
                var value = covariance[i][j]
                val other = lower[j]
                for (k in 0 until j) value -= row[k] * other[k]
                row[j] = if (i == j) sqrt(value + inverseWeights[i]) else value / other[j]
            }
        }
    }

    private fun forwardSolve(rhs: DoubleArray) {
        for (i in rhs.indices) {
            val row = lower[i]
            var value = rhs[i]
            for (j in 0 until i) value -= row[j] * rhs[j]
            rhs[i] = value / row[i]
        }
    }

    private fun backwardSolve(rhs: DoubleArray) {
        for (i in rhs.indices.reversed()) {
            val row = lower[i]
            rhs[i] /= row[i]
            for (j in 0 until i) rhs[j] -= row[j] * rhs[i]
        }
    }

    companion object {
        private const val MAX_UPDATES = 15
        private const val SELF_COVARIANCE = 900.0 + 900.0 + 10.0
        private val bands = intArrayOf(250, 500, 1000, 2000, 3000, 4000, 6000, 8000)

        fun coordinate(hz: Double): Double {
            require(hz.isFinite() && hz > 0.0)
            return 6.0 * asinh(hz / 600.0)
        }

        private fun kernel(distance: Double) = 900.0 * exp(-distance * distance / 32.0) + 900.0

        private fun sigmoid(value: Double): Double {
            val e = exp(-abs(value))
            return if (value >= 0.0) 1.0 / (1.0 + e) else e / (1.0 + e)
        }

        private fun DoubleArray.dot(other: DoubleArray): Double {
            var sum = 0.0
            for (i in indices) sum += this[i] * other[i]
            return sum
        }

        private fun grid(first: Double, last: Double, count: Int) =
            DoubleArray(count) { first + (last - first) * it / (count - 1) }

        private fun interpolate(x: DoubleArray, y: DoubleArray, target: Double): Double {
            var low = 0
            var high = x.lastIndex
            while (low < high) {
                val mid = (low + high) / 2
                if (x[mid] < target) low = mid + 1 else high = mid
            }
            // Above the sampled range use the last interval, unless it is flat.
            if (low == 0 || x[low] == target || x[low] == x[low - 1]) return y[low]
            val fraction = (target - x[low - 1]) / (x[low] - x[low - 1])
            return y[low - 1] + fraction * (y[low] - y[low - 1])
        }
    }
}
