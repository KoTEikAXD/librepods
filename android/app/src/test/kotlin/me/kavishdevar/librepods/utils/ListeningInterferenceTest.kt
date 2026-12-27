/* SPDX-License-Identifier: GPL-3.0-or-later */
package me.kavishdevar.librepods.utils

import me.kavishdevar.librepods.core.bluetooth.aacp.ListeningNoise
import me.kavishdevar.librepods.utils.ListeningInterference.masked
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ListeningInterferenceTest {
    private fun history(auditory: Float, instant: Float = 12f) =
        List(32) { ListeningNoise((it - 10) * 100L, auditory, instant, 20f) }

    @Test fun identicalBandTotalsCanHaveDifferentAuditoryVotes() {
        // 9B47 synthetic single-bin replay, same eight band sums in each pair.
        fun checkPair(hz: Double, level: Double, near: Float, edge: Float) {
            assertEquals(true, masked(hz, level, false, history(near)))
            assertEquals(false, masked(hz, level, false, history(edge)))
            assertEquals(false, masked(hz, level, true, history(near)))
        }
        checkPair(2000.0, 15.0, 14.478918f, 8.844969f)
        checkPair(2000.0, 25.0, 29.153288f, 8.845808f)
        checkPair(4000.0, 15.0, 14.60236f, 5.865947f)
        checkPair(4000.0, 25.0, 30.015402f, 5.86668f)
        assertEquals(false, masked(2000.0, 25.0, false, history(14.478918f)))
    }

    @Test fun strictCutoffsUseTheNormalCurveAndNearestCorrection() {
        val cutoffs = mapOf(250 to 30.5f, 500 to 21.5f, 750 to 14f, 1000 to 12.75f, 1500 to 12.75f,
            2000 to 12.5f, 3000 to 10.75f, 4000 to 11f, 6000 to 14.25f, 8000 to 14.25f)
        for ((hz, cutoff) in cutoffs) {
            assertEquals(false, masked(hz.toDouble(), 15.0, false, history(cutoff)))
            assertEquals(true, masked(hz.toDouble(), 15.0, false, history(Math.nextUp(cutoff))))
        }
        // At 650 Hz the interpolated stimulus is -93.6 and the correction steps from 101 to 100.
        assertEquals(false, masked(649.99, 15.0, false, history(16.9f)))
        assertEquals(true, masked(650.0, 15.0, false, history(16.9f)))
        assertEquals(false, masked(1000.0, 15.0, true, history(1017.75f)))
        assertEquals(true, masked(1000.0, 15.0, true, history(Math.nextUp(1017.75f))))
    }

    @Test fun sixOfFirstTenInTheLastTwentyAreRequired() {
        // At 2 kHz the cutoff for this level is 12.5. Indices 12..21 are used.
        fun run(range: IntRange) = masked(2000.0, 15.0, false, history(12.5f).mapIndexed { i, sample ->
            if (i in range) sample.copy(auditory = 13f) else sample
        })
        assertEquals(false, run(0..16))
        assertEquals(true, run(12..17))
        assertEquals(false, run(22..31))
    }

    @Test fun instantUsesItsOwnPrefixAndFixedDenominatorEvenOnShortHistories() {
        fun run(range: IntRange, heard: Boolean = false, size: Int = 32) =
            masked(2000.0, 15.0, heard, history(-12f, 100f).mapIndexed { i, sample ->
                if (i in range) sample.copy(instant = 101f) else sample
            }.takeLast(size))
        // Last 30, first 25 gives indices 2..26.
        assertEquals(false, run(0..13))
        assertEquals(false, run(15..31))
        assertEquals(true, run(2..14))
        assertEquals(false, run(2..14, heard = true))
        assertEquals(false, run(12..23, size = 20))
        assertEquals(true, run(12..24, size = 20))
    }

    @Test fun unmeasuredNoiseCannotCertifyAQuietTrial() {
        for (marker in listOf(0f, -128f, Float.NaN, Float.POSITIVE_INFINITY)) {
            val frames = history(-12f).toMutableList()
            frames[12] = frames[12].copy(auditory = marker)
            assertNull(masked(2000.0, 15.0, false, frames))
        }
        assertNull(masked(2000.0, 15.0, false, history(1f, Float.NaN)))
        assertEquals(true, masked(2000.0, 15.0, false, history(0f, 101f)))
        assertNull(masked(Double.NaN, 15.0, false, history(12f)))
        assertNull(masked(1000.0, Double.NaN, false, history(12f)))
    }

    @Test fun allowsBatchedReportsButRejectsGapsAndMistimedWindows() {
        val frames = history(12f)
        fun run(trace: List<ListeningNoise>) = masked(2000.0, 15.0, false, trace)
        assertEquals(false, run(frames.map { it.copy(elapsedMs = it.elapsedMs / 200 * 200) }))
        assertNull(run(emptyList()))
        assertNull(run(frames.takeLast(9)))
        assertNull(run(frames.reversed()))
        assertNull(run(frames.dropLast(4)))
        assertNull(run(frames.filterNot { it.elapsedMs in 300L..500L }))
        assertNull(run(frames.map { it.copy(elapsedMs = 2100L) }))
        assertNull(run(frames.map { it.copy(elapsedMs = 1050 + it.elapsedMs / 2) }))
    }
}
