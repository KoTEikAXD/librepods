/* SPDX-License-Identifier: GPL-3.0-or-later */
package me.kavishdevar.librepods.utils

import org.junit.Assert.*
import org.junit.Test

class ListeningPolicyTest {
    @Test fun onlyAHeardModelMinimumInsertsOneSeparateConstraint() {
        val floor = ListeningSample(4000.0, -10.0, true)
        val history = listOf(floor.copy(level = -10.01), floor.copy(heard = false), floor,
            floor.copy(level = -9.99), ListeningSample(2000.0, 20.25, false))
        val policy = ListeningPolicy()
        val next = policy.next(history, history.size)
        assertEquals(history, policy.retained.filterNot { it.constraint })
        val constraint = floor.copy(level = -11.0, heard = false, constraint = true)
        assertEquals(constraint, policy.retained[2])
        assertEquals(floor, policy.retained[3])
        assertEquals(next, policy.next(history, history.size))
        assertEquals(1, policy.retained.count { it.constraint })
        assertThrows(IllegalArgumentException::class.java) { policy.next(history + constraint, history.size) }
    }

    @Test fun modelRowLimitDoesNotCreateCoverageOrAnExtraPresentation() {
        val policy = ListeningPolicy()
        val history = List(83) { ListeningSample(1000.0, 5.0, false) } + ListeningSample(4000.0, -10.0, true)
        assertNull(policy.next(history, 10))
        assertFalse(policy.covered)
        assertEquals(85, policy.retained.size)
        assertEquals(history, policy.retained.filterNot { it.constraint })
    }

    private val opening = listOf(1000, 1000, 2000, 4000, 8000, 8000, 500, 250, 250)
        .mapIndexed { i, hz ->
            val heard = i % 2 == 0
            ListeningSample(hz.toDouble(), if (heard) 6.0 else -4.0, heard)
        }

    @Test fun followsTheReferenceTrajectoryUntilAllFrequencyWindowsHaveBothResponses() {
        // Offline 24A446 policy, relative opening at +6, synthetic listener hears levels >= 5.
        val expected = listOf(
            4046.688662 to 2.5, 4801.085252 to 7.5, 2209.111718 to 2.5,
            556.279912 to 0.0, 8000.0 to 0.0, 250.0 to 2.5,
            1170.866266 to 0.0, 3127.432578 to 9.5, 8000.0 to 4.0,
            1063.516183 to 4.0, 3127.432578 to 8.0, 5228.553330 to 6.5,
            556.279912 to 2.5, 2630.451400 to 2.0, 1546.719255 to 8.0,
            4000.0 to 6.5, 6000.0 to 5.0, 627.649309 to 6.5, 250.0 to 6.5,
            8000.0 to 8.0, 6000.0 to -2.0, 6000.0 to -0.5, 1000.0 to 8.0,
        )
        val policy = ListeningPolicy()
        val history = opening.toMutableList()
        for ((targetHz, targetLevel) in expected) {
            val (hz, level) = checkNotNull(policy.next(history, opening.size))
            assertEquals(targetHz, hz, 1e-6)
            assertEquals(targetLevel, level, 0.0)
            history += ListeningSample(hz, level, level >= 5)
        }
        assertNull(policy.next(history, opening.size))
        assertTrue(policy.covered)
        assertEquals(history, policy.retained)
    }

    @Test fun prunesAfterFiveAdaptiveRowsAndPreservesLaterEvidenceInTheSameRegion() {
        val history = opening + listOf(
            ListeningSample(1000.0, 16.0, false),
            ListeningSample(250.0, -4.0, false, interference = true),
            ListeningSample(2000.0, -4.0, false),
            ListeningSample(4000.0, 6.0, true),
            ListeningSample(8000.0, 6.0, true),
        )
        val policy = ListeningPolicy()
        policy.next(history.dropLast(1), opening.size)
        assertEquals(history.dropLast(1), policy.retained)
        val refit = policy.next(history, opening.size)
        assertEquals(1000.0 to 2.5, refit)
        val kept = history.filterIndexed { i, _ -> i != 0 && i != 9 }
        assertEquals(kept, policy.retained)
        assertEquals(refit, policy.next(history, opening.size))
        val repeated = listOf(history[0], history[9])
        policy.next(history + repeated, opening.size)
        assertEquals(kept + repeated, policy.retained)
    }

    @Test fun oneSidedHistoryStaysPlayableAndEndsWithoutClaimingCoverage() {
        val policy = ListeningPolicy()
        val history = MutableList(4) { ListeningSample(1000.0, 16.0, false) }
        while (history.size < 85) {
            val (hz, level) = checkNotNull(policy.next(history, 4))
            assertTrue(hz in 250.0..8000.0)
            assertTrue(level in -10.0..85.0)
            assertTrue(level + listeningOffset(hz) in -84.0..-43.0)
            history += ListeningSample(hz, level, false)
        }
        assertNull(policy.next(history, 4))
        assertFalse(policy.covered)
        assertTrue(policy.retained.all { !it.heard })
    }

    @Test fun clampsTheImbalanceAdjustmentToTheFrequencySpecificPeakLimit() {
        // All rows except 250 Hz have two responses on both sides of their crossing.
        val history = listOf(500, 1000, 2000, 4000, 6000, 8000).flatMap { hz ->
            List(4) { i -> ListeningSample(hz.toDouble(), if (i < 2) 7.0 else 12.0, i >= 2) }
        } + List(3) { ListeningSample(250.0, 7.0, false) } + ListeningSample(250.0, 10.0, true)
        val policy = ListeningPolicy()
        val (hz, level) = checkNotNull(policy.next(history, history.size))
        assertEquals(250.0, hz, 0.0)
        assertEquals(-43.0, level + listeningOffset(hz), 0.0)
        assertNull(policy.next(history + ListeningSample(hz, level, true), history.size))
        assertTrue(policy.covered)
    }

    @Test fun retainsLowOpeningLevelsAndRejectsChangedOrUnplayableObservations() {
        val policy = ListeningPolicy()
        val low = listOf(ListeningSample(1000.0, -18.0, true))
        val next = policy.next(low, 1)
        assertEquals(low, policy.retained)
        assertThrows(IllegalArgumentException::class.java) { policy.next(low, 0) }
        assertThrows(IllegalArgumentException::class.java) { policy.next(opening, 1) }
        for (invalid in listOf(
            ListeningSample(249.0, 0.0, false),
            ListeningSample(8001.0, 0.0, false),
            ListeningSample(1000.0, Double.NaN, false),
            ListeningSample(1000.0, -18.1, false),
            ListeningSample(1000.0, 23.1, false),
        )) {
            assertThrows(IllegalArgumentException::class.java) { policy.next(low + invalid, 1) }
        }
        assertEquals(next, policy.next(low, 1))
    }
}
