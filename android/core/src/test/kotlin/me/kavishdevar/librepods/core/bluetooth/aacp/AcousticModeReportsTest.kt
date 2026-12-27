/* SPDX-License-Identifier: GPL-3.0-or-later */
package me.kavishdevar.librepods.core.bluetooth.aacp

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AcousticModeReportsTest {
    private var now = 10_000L
    private val reports = AcousticModeReports { now }

    @Test fun onlyOneVerifiedTransitionFromThisBaselineCanMatchDuringAnotherCheck() {
        val room = reports.begin(3)
        assertTrue(reports.quiet(2, false))
        assertFalse(reports.matches(2))
        reports.quiet(3, false)
        reports.finish(room, roomVerified = true)
        assertFalse(reports.matches(2))
        val differentBaseline = reports.begin(4)
        reports.quiet(2, false)
        assertFalse(reports.matches(2))
        reports.finish(differentBaseline)
        val ear = reports.begin(3)
        assertFalse(reports.matches(2))
        reports.quiet(2, false)
        assertTrue(reports.matches(2))
        assertFalse(reports.matches(4))
        reports.quiet(3, false)
        assertFalse(reports.matches(2))
        reports.finish(ear)
        reports.reset()
        reports.begin(3)
        reports.quiet(2, false)
        assertFalse(reports.matches(2))
    }

    @Test fun incompleteAmbiguousAndManualChecksCannotTeachATemporaryMode() {
        for (case in 1..3) {
            val room = reports.begin(3)
            reports.quiet(2, requested = case == 1)
            if (case == 2) reports.quiet(1, false)
            reports.finish(room, roomVerified = case != 3)
            reports.begin(3)
            reports.quiet(2, false)
            assertFalse(reports.matches(2))
            reports.reset()
        }
    }

    @Test fun onlyAutomaticChangesDuringMeasurementAreQuiet() {
        assertFalse(reports.quiet(1, requested = false))
        val token = reports.begin(3)
        assertTrue(reports.quiet(1, requested = false))
        assertTrue(reports.quiet(2, requested = false))
        assertFalse(reports.quiet(4, requested = true))
        reports.finish(token)
        assertFalse(reports.quiet(3, requested = false))
    }

    @Test fun restoreGraceStartsAtFinishAndCoversOnlyTheFirstReturn() {
        val token = reports.begin(3)
        assertTrue(reports.quiet(1, requested = false))
        now += 20_000
        reports.finish(token)
        now += 2_000
        assertTrue(reports.quiet(3, requested = false))
        assertFalse(reports.quiet(3, requested = false))
    }

    @Test fun repeatedTemporaryReportDoesNotConsumeOrExtendGrace() {
        for (elapsed in listOf(2_000L, 2_001L)) {
            val token = reports.begin(3)
            assertTrue(reports.quiet(1, requested = false))
            reports.finish(token)
            now += 1_000
            reports.quiet(1, requested = false)
            now += elapsed - 1_000
            val quiet = reports.quiet(3, requested = false)
            if (elapsed == 2_000L) assertTrue(quiet) else assertFalse(quiet)
        }
    }

    @Test fun noGraceWithoutAKnownOutstandingChange() {
        reports.finish(reports.begin(3))
        assertFalse(reports.quiet(3, requested = false))
        val unchanged = reports.begin(3)
        assertTrue(reports.quiet(3, requested = false))
        reports.finish(unchanged)
        assertFalse(reports.quiet(3, requested = false))
        val unknown = reports.begin(null)
        assertTrue(reports.quiet(1, requested = false))
        reports.finish(unknown)
        assertFalse(reports.quiet(3, requested = false))
        val restored = reports.begin(3)
        assertTrue(reports.quiet(1, requested = false))
        assertTrue(reports.quiet(3, requested = false))
        reports.finish(restored)
        assertFalse(reports.quiet(3, requested = false))
    }

    @Test fun manualRequestsAndUnrelatedChangesRetireTheExpectedRestore() {
        for ((mode, requested) in listOf(3 to true, 1 to true, 4 to false)) {
            val token = reports.begin(3)
            assertTrue(reports.quiet(1, requested = false))
            reports.finish(token)
            assertFalse(reports.quiet(mode, requested))
            assertFalse(reports.quiet(3, requested = false))
        }
    }

    @Test fun disconnectClearsActiveMeasurementAndDelayedRestore() {
        val token = reports.begin(3)
        assertTrue(reports.quiet(1, requested = false))
        reports.reset()
        assertFalse(reports.quiet(2, requested = false))
        reports.finish(token)
        assertFalse(reports.quiet(3, requested = false))
        val next = reports.begin(4)
        assertTrue(reports.quiet(1, requested = false))
        reports.finish(next)
        reports.reset()
        assertFalse(reports.quiet(4, requested = false))
    }

    @Test fun staleFinishCannotEndANewerMeasurement() {
        val first = reports.begin(3)
        val second = reports.begin(4)
        reports.finish(first)
        assertTrue(reports.quiet(1, requested = false))
        reports.finish(second)
        assertTrue(reports.quiet(4, requested = false))
        assertFalse(reports.quiet(3, requested = false))
    }
}
