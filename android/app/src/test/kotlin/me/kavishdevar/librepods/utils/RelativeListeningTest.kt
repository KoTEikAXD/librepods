/* SPDX-License-Identifier: GPL-3.0-or-later */
package me.kavishdevar.librepods.utils

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random
import me.kavishdevar.librepods.utils.RelativeListening.Ear
import me.kavishdevar.librepods.utils.RelativeListening.Search
import me.kavishdevar.librepods.utils.RelativeListening.Stage
import me.kavishdevar.librepods.utils.RelativeListening.Status
import org.junit.Assert.*
import org.junit.Test

class RelativeListeningTest {
    @Test fun everyPossibleBoundaryAndChannelIsBoundedAndResolvable() {
        var trains = 0
        for ((hz, trim) in RelativeListening.trims) {
            val grid = (-14..14).map { -66 + trim + 3 * it }.filter { it in -84.0..-43.0 }
            for (p in grid) for (right in listOf(false, true)) {
                val data = HearingBench.listeningTrain(hz, right, p)
                assertTrue(RelativeAudio.valid(data))
                val inactive = if (right) 0 else 1
                assertTrue((inactive until data.size step 2).all { data[it] == 0f })
                trains++
            }
            for (repeat in listOf(false, true)) for (i in 0..grid.size) {
                val search = Search(hz, repeat)
                val trials = mutableListOf<Double>()
                val threshold = grid.getOrNull(i) ?: -30.0
                var point: RelativeListening.Point? = null
                while (point == null) {
                    assertTrue(trials.size < 13 && search.peak in grid)
                    trials += search.peak
                    point = search.record(search.peak >= threshold)
                }
                when (i) {
                    0 -> assertEquals(Status.BELOW, point.status)
                    grid.size -> assertEquals(Status.ABOVE, point.status)
                    else -> {
                        assertEquals(Status.OK, point.status)
                        assertEquals(grid[i], point.peak)
                        assertTrue(trials.count { it == grid[i] } >= 2)
                        assertTrue(trials.count { it == grid[i - 1] } >= 2)
                    }
                }
                if (point.status != Status.OK) assertNull(point.peak)
            }
        }
        assertEquals(218, trains)
        for (invalid in listOf(Double.NaN, Double.POSITIVE_INFINITY, -85.0, -42.99))
            assertThrows(IllegalArgumentException::class.java) { HearingBench.listeningTrain(1000, true, invalid) }
        for (invalid in listOf(0.0, 249.99, 8000.01, Double.NaN, Double.POSITIVE_INFINITY))
            assertThrows(IllegalArgumentException::class.java) { HearingBench.listeningTrain(invalid, true, -66.0) }
    }

    @Test fun standardAndIntermediateTonesKeepTheirFrequencyAndActiveChannelAcrossAllBursts() {
        for (hz in listOf(2000.0, 2022.946103, 4000.0, 4046.688662)) for (right in listOf(false, true)) {
            val data = HearingBench.listeningTrain(hz, right, -43.0)
            assertTrue(RelativeAudio.valid(data))
            val active = if (right) 1 else 0
            assertTrue((1 - active until data.size step 2).all { data[it] == 0f })
            val amplitude = 10.0.pow(-43.0 / 20)
            repeat(3) { burst ->
                val start = 4800 + burst * 19200
                for (p in listOf(1, 1681, 5237, 9600, 11280)) {
                    val ramp = minOf(p, 1681, 11281 - p) / 1681.0
                    val expected = amplitude * ramp * sin(2 * PI * hz * (start + p) / 48000)
                    assertEquals(expected, data[(start + p - 1) * 2 + active].toDouble(), 1e-9)
                }
            }
        }
    }

    @Test fun ignoresLateAndDuplicateTapsAndResetsOnStop() {
        var time = 0L
        val window = RelativeListening.Responses { time }
        window.tap(time)
        window.openAt(time + 100)
        time += 90
        window.tap(time)
        assertFalse(window.close())
        window.openAt(time + 100)
        time += 200
        window.tap(time)
        window.tap(time)
        assertTrue(window.close())
        window.openAt(time)
        window.tap(time)
        window.reset()
        window.openAt(time)
        assertFalse(window.close())
    }

    @Test fun delayedCloseCannotExtendTheTouchDeliveryGracePeriod() {
        var now = 3_000L
        val window = RelativeListening.Responses { now }
        for (delay in listOf(100L, 101L)) {
            window.openAt(now + 40)
            val deadline = now + 40 + RelativeAudio.RESPONSE_MS
            now = deadline + delay
            window.tap(deadline - 1)
            assertEquals(delay == 100L, window.close())
        }
    }

    @Test fun delayedDispatchCannotMoveAPressIntoTheNextGroup() {
        var time = 3_000L
        val window = RelativeListening.Responses { time }
        window.openAt(time + 20)
        time += 300
        window.tap(3019)
        assertFalse(window.close())
        window.openAt(time + 40)
        window.tap(3020)
        window.tap(3340L + RelativeAudio.RESPONSE_MS)
        assertFalse(window.close())
        window.openAt(time + 40)
        window.tap(3340)
        assertTrue(window.close())
    }

    @Test fun openingStepsDownThenBracketsAndCarriesTheLastResponseAcrossPitches() {
        val ear = Ear(false, Random(45))
        fun expect(hz: Int, level: Double, heard: Boolean) {
            assertFalse(ear.blank)
            assertEquals(Stage.OPENING, ear.probe.stage)
            assertEquals(hz.toDouble(), ear.hz, 0.0)
            assertEquals(level, ear.peak - RelativeListening.trims.getValue(hz), 0.0)
            ear.record(heard)
        }
        expect(1000, -60.0, true)
        expect(1000, -70.0, true)
        expect(1000, -80.0, false)
        expect(2000, -70.0, true)
        expect(4000, -80.0, false)
        expect(8000, -70.0, false)
        expect(8000, -60.0, true)
        // 500 inherits the last 1 kHz response, independently of the 8 kHz branch.
        expect(500, -70.0, false)
        expect(250, -60.0, true)
        expect(250, -70.0, false)
        assertEquals(Stage.ADAPTIVE, ear.probe.stage)
        val pending = ear.probe
        assertArrayEquals(ear.next(), ear.next(), 0f)
        assertEquals(pending, ear.probe)
    }

    @Test fun endpointAndSplitResponsesNeverExceedTheExistingDigitalLimits() {
        for (seed in 1..4) {
            val random = Random(seed)
            val ear = Ear(seed % 2 == 0, random)
            var count = 0
            while (!ear.finished) {
                assertTrue(++count <= 85 + 2 + 5 * 13)
                assertTrue(ear.hz in 250.0..8000.0)
                assertTrue(ear.peak in -84.0..-43.0)
                ear.record(!ear.blank && when (seed) {
                    1 -> true
                    2 -> false
                    else -> random.nextBoolean()
                })
            }
            if (seed <= 2) assertFalse(ear.usable)
        }
    }

    @Test fun repeatedCeilingMissesEndWithoutInventingCoverage() {
        // Two synthetic response curves used to spend 53 and 52 of 85
        // presentations on one clamped stimulus.
        for (target in listOf(250.0, 4000.0)) {
            val ear = Ear(false, Random(11))
            var presentations = 0
            var misses = 0
            while (!ear.finished) {
                val p = ear.probe
                assertNotEquals(Stage.CONFIRMATION, p.stage)
                val threshold = if (target == 250.0) 15.0 else
                    5.0 + 18.0 * exp(-0.5 * (log2(p.hz / target) / 0.4).pow(2))
                if (!p.silent) {
                    assertTrue(++presentations <= 40)
                    if (p.hz == target && p.peak == -43.0) misses++
                }
                ear.record(!p.silent && p.level >= threshold)
            }
            assertEquals(3, misses)
            assertFalse(ear.usable)
            assertThrows(IllegalStateException::class.java) { ear.readings() }
        }
    }

    @Test fun heardFloorEndsTheSearchWithoutClaimingAnUnmeasuredPeak() {
        fun runEar(target: Double, cutoff: Double): Ear {
            val ear = Ear(false, Random(11))
            var groups = 0
            var presentations = 0
            var atFloor = 0
            while (!ear.finished) {
                assertTrue(++groups <= 85 + 2 + 5 * 13)
                val p = ear.probe
                if (!p.silent && !ear.repeating) {
                    presentations++
                    if (p.hz == target && p.level == -10.0) atFloor++
                }
                ear.record(!p.silent && p.level >= if (p.hz == target) cutoff else 5.0)
            }
            if (target == 4000.0) {
                assertEquals(42, presentations)
                assertEquals(1, atFloor)
            }
            return ear
        }
        val floor = runEar(4000.0, -10.0)
        assertTrue(floor.usable)
        assertEquals(setOf(4000), floor.limitedBands)
        assertEquals(7, floor.readings().count { it.peak != null })
        assertEquals(Status.LIMITED, floor.readings().single { it.hz == 4000 }.status)
        assertFalse(floor.agrees(4000))
        assertTrue(RelativeListening.csv(floor, simulate(true)).lines().contains("L,4000,,limited"))
        val neighbor = runEar(4000.0, -9.999999)
        assertTrue(neighbor.usable)
        assertTrue(neighbor.limitedBands.isEmpty())
        val twoK = runEar(2000.0, -10.0)
        assertTrue(twoK.usable)
        assertFalse(twoK.agrees(2000))
    }

    @Test fun acceptedNoiseIsReportedSeparatelyForTheFittedEarAndEachRepeat() {
        fun run(maskFit: Boolean, repeatHz: Double): Ear {
            val ear = Ear(false, Random(11))
            while (!ear.finished) {
                val p = ear.probe
                val heard = !p.silent && p.level >= 5
                val noise = !heard && !p.silent && if (ear.repeating) p.hz == repeatHz else maskFit
                ear.record(heard, noise)
            }
            assertTrue(ear.usable)
            assertTrue(ear.maskedGroups > 0)
            return ear
        }
        val flagged = run(true, 4000.0)
        assertTrue(flagged.maskedCheck(4000))
        assertFalse(flagged.maskedCheck(2000))
        val rows = RelativeListening.csv(flagged, simulate(true)).lines()
        assertEquals(8, rows.count { it.startsWith("L,") && it.endsWith(",ok_noise") })
        assertEquals(8, rows.count { it.startsWith("R,") && it.endsWith(",ok") })
        val repeatOnly = run(false, 2000.0)
        assertTrue(repeatOnly.maskedCheck(2000))
        assertFalse(repeatOnly.maskedFit)
    }

    @Test fun unstableSearchStopsWithNoInventedLevel() {
        val search = Search(4000)
        val p = "nnnnnyyyynyyy".mapNotNull { search.record(it == 'y') }.single()
        assertEquals(Status.INCONSISTENT, p.status)
        assertNull(p.peak)
    }

    private fun simulate(right: Boolean, changedConfirmation: Int? = null): Ear {
        val ear = Ear(right, Random(if (right) 19 else 11))
        val counts = mutableMapOf<Stage, Int>()
        val checks = mutableSetOf<Int>()
        while (!ear.finished) {
            assertTrue(counts.values.sum() < 85 + 2 + 5 * 13)
            val probe = ear.probe
            assertTrue(probe.peak in -84.0..-43.0)
            counts[probe.stage] = counts.getOrDefault(probe.stage, 0) + 1
            when (probe.stage) {
                Stage.SILENCE -> {
                    assertTrue(ear.blank)
                    assertTrue(checkNotNull(ear.next()).all { it == 0f })
                    ear.record(false)
                }
                Stage.OPENING, Stage.ADAPTIVE -> {
                    assertFalse(ear.repeating)
                    if (probe.stage == Stage.ADAPTIVE && counts[Stage.ADAPTIVE] == 1) {
                        assertEquals(4046.688662, probe.hz, 1e-6)
                        assertEquals(2.5, probe.level, 1e-9)
                        assertTrue(RelativeAudio.valid(checkNotNull(ear.next())))
                    }
                    ear.record(probe.level >= 5.0)
                }
                Stage.CONFIRMATION -> {
                    assertTrue(ear.repeating)
                    val hz = probe.hz.toInt()
                    if (checks.add(hz)) assertEquals(if (hz == 1000) 3.0 else 0.0, probe.level, 0.0)
                    ear.record(probe.level >= if (hz == changedConfirmation) 17.0 else 5.0)
                }
            }
        }
        assertNull(ear.next())
        assertEquals(9, counts[Stage.OPENING])
        assertEquals(23, counts[Stage.ADAPTIVE])
        assertEquals(2, counts[Stage.SILENCE])
        assertEquals(listOf(1000, 2000, 3000, 4000, 6000), ear.confirmations.map { it.hz })
        assertEquals(checks, ear.confirmations.map { it.hz }.toSet())
        return ear
    }

    @Test fun fullRunExportsTheUnroundedDenseEstimatesAndKeepsConfirmationsSeparate() {
        val left = simulate(false)
        val right = simulate(true, changedConfirmation = 4000)
        assertTrue(left.usable && right.usable)
        assertTrue(left.confirmations.all { left.agrees(it.hz) })
        assertEquals(listOf(4000), right.confirmations.filterNot { right.agrees(it.hz) }.map { it.hz })
        val firstCheck = checkNotNull(left.confirmations.single { it.hz == 4000 }.peak)
        val changedCheck = checkNotNull(right.confirmations.single { it.hz == 4000 }.peak)
        assertEquals(12.0, changedCheck - firstCheck, 0.0)
        assertEquals(left.readings().map { it.peak }, right.readings().map { it.peak })
        // Offline dense projection for the nine opening and 23 adaptive responses above.
        val expected = doubleArrayOf(
            -51.33403675, -59.18938345, -61.33290348, -58.61440037,
            -59.46666022, -60.81333026, -64.98536092, -61.88027195,
        )
        assertArrayEquals(expected, left.readings().map { checkNotNull(it.peak) }.toDoubleArray(), 1e-7)
        val lines = RelativeListening.csv(left, right).lines()
        assertEquals(17, lines.size)
        assertEquals("ear,hz,peak_dbfs,status", lines.first())
        for ((i, hz) in RelativeListening.trims.keys.withIndex()) {
            val peak = left.readings()[i].peak
            assertEquals("L,$hz,$peak,ok", lines[i + 1])
            assertEquals("R,$hz,$peak,ok", lines[i + 9])
        }
        assertThrows(IllegalArgumentException::class.java) { RelativeListening.csv(right, left) }
        assertThrows(IllegalStateException::class.java) { RelativeListening.csv(left, Ear(true)) }
    }

    @Test fun silenceOrAnUnstableAnchorInvalidatesTheEar() {
        val ear = Ear(false, Random(45))
        while (!ear.blank) ear.record(ear.probe.level >= 5.0)
        ear.record(true)
        val anchor = simulate(false, changedConfirmation = 1000)
        assertFalse(anchor.agrees(1000))
        for (invalid in listOf(ear, anchor)) {
            assertTrue(invalid.finished)
            assertFalse(invalid.usable)
            assertThrows(IllegalStateException::class.java) { invalid.readings() }
        }
    }
}
