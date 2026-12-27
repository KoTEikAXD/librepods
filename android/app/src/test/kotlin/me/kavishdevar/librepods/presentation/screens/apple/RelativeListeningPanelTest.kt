/* SPDX-License-Identifier: GPL-3.0-or-later */
package me.kavishdevar.librepods.presentation.screens.apple

import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import me.kavishdevar.librepods.core.devices.ListeningResult
import me.kavishdevar.librepods.utils.ListeningArchive
import me.kavishdevar.librepods.utils.ListeningTrace
import me.kavishdevar.librepods.utils.RelativeListening.Ear
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RelativeListeningPanelTest {
    @get:Rule val folder = TemporaryFolder()

    private fun completedEar(right: Boolean): Ear {
        val ear = Ear(right, Random(if (right) 19 else 11))
        while (!ear.finished) {
            val trial = ear.probe
            ear.record(!trial.silent && trial.level >= 5.0)
        }
        assertTrue(ear.usable)
        return ear
    }

    private val left = completedEar(false)
    private val right = Ear(true, Random(19))
    private val retry = ListeningPanelState(left = left).preparing()

    @Test fun publicAttemptsKeepResultsInMemoryWithoutOpeningTheArchive() = runBlocking {
        val trace = ListeningTrace(0)
        trace.begin(right.probe, 0, 46)
        for (outcome in listOf(null, ListeningResult.INTERRUPTED, ListeningResult.COMPLETE)) {
            val ear = if (outcome == ListeningResult.COMPLETE) completedEar(true) else right
            assertTrue(trace.saveBenchAttempt(false, ear, outcome, restored = true) {
                error("Public listening must not open the archive for writing")
            })
            assertSame(ear.takeIf { it.usable }, retry.finish(ear, outcome).right)
        }
    }

    @Test fun onlyBenchBuildsRetainTrialsAndSkipEmptyAttempts() = runBlocking {
        val archive = ListeningArchive(folder.root)
        val trace = ListeningTrace(0)
        assertTrue(trace.saveBenchAttempt(true, right, null, restored = true) { archive })
        assertFalse(archive.hasAttempts())
        trace.begin(right.probe, 0, 46)
        assertTrue(trace.saveBenchAttempt(true, right, null, restored = true) { archive })
        assertTrue(archive.hasAttempts())
    }

    @Test fun activeSideDoesNotChangeWhileSavingACompletedLeftEar() {
        val saving = ListeningPanelState().preparing().finish(left, ListeningResult.COMPLETE)
        assertSame(left, saving.left)
        assertFalse(saving.activeRight)
        assertEquals("Start right ear", saving.action.label)
        assertTrue(saving.preparing().activeRight)
    }

    @Test fun stopBeforeQuietModeIsReadyReplacesOldErrorsAndKeepsTheCompletedSide() {
        val timedOut = retry.finish(right, ListeningResult.INTERRUPTED, "Timed out")
        assertEquals("Timed out", timedOut.note)
        val stopped = timedOut.preparing()
        assertTrue(stopped.note.startsWith("Stopped."))
        assertTrue(stopped.canStart)
        assertSame(left, stopped.left)
        assertNull(stopped.right)
        assertEquals(ListeningAction.RIGHT, stopped.action)
    }

    @Test fun failedPreflightAndToneSubmissionRequireReconnectInsteadOfOfferingARetry() {
        for (result in listOf(ListeningResult.MODE, ListeningResult.TONE_INFO, ListeningResult.INTERRUPTED)) {
            val state = retry.finish(right, result, "Reconnect before starting a new test.",
                needsReconnect = result == ListeningResult.INTERRUPTED)
            assertTrue(state.note.contains("reconnect", ignoreCase = true))
            assertTrue(state.reconnect)
            assertFalse(state.canStart)
            assertEquals("Done", state.action.label)
        }
    }

    @Test fun volumeWarningRequiresAcknowledgementBeforeRetryingOnlyTheInterruptedEar() {
        for (result in listOf(null, ListeningResult.INTERRUPTED)) {
            val warning = retry.finish(right, result, "Interrupted", cleanup = ListeningCleanup("Check media volume"))
            assertEquals("Check media volume", warning.volumeWarning)
            assertEquals("I checked my media volume", warning.action.label)
            assertFalse(warning.canStart)
            val checked = warning.checkedVolume()
            assertTrue(checked.canStart)
            assertTrue(checked.volumeWarning.isEmpty())
            assertSame(left, checked.left)
            assertNull(checked.right)
            assertEquals(ListeningAction.RIGHT, checked.action)
        }
    }

    @Test fun volumeAcknowledgementCannotDismissUnconfirmedModeExit() {
        val cleanup = ListeningCleanup("Keep media paused and reconnect.", modeExitUnconfirmed = true)
        val blocked = retry.finish(right, null, cleanup = cleanup)
        assertTrue(blocked.volumeWarning.isEmpty())
        assertEquals("Keep media paused and reconnect.", blocked.note)
        assertEquals(ListeningAction.DONE, blocked.action)
        assertFalse(blocked.checkedVolume().canStart)
    }

    @Test fun aCompletedEarWithUnverifiedCleanupCannotAdvanceUntilAFreshAttemptFinishes() {
        val discarded = completedEar(true)
        val cleanup = ListeningCleanup("Check media volume")
        val interrupted = retry.finish(discarded, ListeningResult.INTERRUPTED, cleanup = cleanup)
        assertNull(interrupted.right)
        val warning = retry.finish(discarded, ListeningResult.COMPLETE, cleanup = cleanup)
        assertNull(warning.right)
        assertEquals(ListeningAction.CHECK_VOLUME, warning.action)
        val fresh = completedEar(true)
        val done = warning.checkedVolume().preparing().finish(fresh, ListeningResult.COMPLETE)
        assertSame(left, done.left)
        assertSame(fresh, done.right)
        assertEquals(ListeningAction.DONE, done.action)
    }

    @Test fun unconfirmedModeExitBlocksACompletedEarEvenWithoutWarningText() {
        val blocked = retry.finish(completedEar(true), ListeningResult.COMPLETE,
            cleanup = ListeningCleanup(modeExitUnconfirmed = true))
        assertNull(blocked.right)
        assertTrue(blocked.note.contains("reconnect"))
        assertEquals(ListeningAction.DONE, blocked.action)
    }
}
