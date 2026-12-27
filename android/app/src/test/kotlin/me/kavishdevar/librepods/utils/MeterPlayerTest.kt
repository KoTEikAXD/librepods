/* SPDX-License-Identifier: GPL-3.0-or-later */
package me.kavishdevar.librepods.utils

import org.junit.Assert.*
import org.junit.Test

class MeterPlayerTest {
    private val base = VolumeProof(9, 7, 1000, 81, -1, -1, -1, false)
    private val low = VolumeProof(9, 8, 2010, 46, 46, 46, 4, false)

    @Test fun eitherTrackMayPrimeButNeitherMayRecoverAConfirmedHandoff() {
        val route = HearingPlaybackRoute()
        repeat(2) {
            assertFalse(route.acceptsMeterTrack(routed = false, matches = false))
            assertTrue(route.acceptsMeterTrack(routed = false, matches = true))
            route.confirmed = true
            assertTrue(route.acceptsMeterTrack(routed = true, matches = true))
        }
        assertFalse(route.acceptsMeterTrack(routed = true, matches = false))
        assertFalse(route.acceptsMeterTrack(routed = false, matches = true))
        assertFalse(route.accepts(true))
        assertFalse(route.acceptsMeterAudio(false, 0, false, false))
    }

    @Test fun focusLossOrCompetingAudioPermanentlyBlocksCleanupEvenAfterSilence() {
        fun route() = HearingPlaybackRoute().apply {
            confirmed = true
            assertTrue(acceptsMeterAudio(true, 1, false, true))
            assertTrue(acceptsMeterAudio(false, 0, false, false))
        }
        val interruptions: List<(HearingPlaybackRoute) -> Unit> = listOf(
            { it.interrupted.set(true) },
            { assertFalse(it.accepts(false)) },
            { assertFalse(it.acceptsMeterAudio(true, 2, false, true)) },
            { assertFalse(it.acceptsMeterAudio(true, 1, true, true)) },
            { assertFalse(it.acceptsMeterAudio(false, 1, false, false)) },
            { assertFalse(it.acceptsMeterAudio(false, 0, false, true)) },
            { assertFalse(it.acceptsMeterAudio(false, 0, true, false)) },
        )
        for (interrupt in interruptions) {
            val owner = route()
            interrupt(owner)
            assertFalse(owner.accepts(true))
            assertFalse(owner.acceptsMeterAudio(false, 0, false, false))
        }
    }

    @Test fun cancellationBeforePollingRequiresTheExactLowerAcknowledgement() {
        for (blind in listOf(false, true)) {
            fun pending() = MeterVolume(base, blind = blind).apply { issue(9, base, 2000) }
            for (bad in listOf(base, low.copy(generation = 10), low.copy(serial = 9),
                low.copy(pending = true), low.copy(accepted = -1), low.copy(label = -1),
                low.copy(level = 45, accepted = 45), low.copy(request = 45),
                low.copy(confirmedMs = 1999), low.copy(confirmedMs = 2101))) {
                assertFalse(pending().confirmedForRestore(bad, 9, 2100))
            }
            val volume = pending()
            assertFalse(volume.confirmedForRestore(low, null, 2100))
            assertFalse(volume.confirmedForRestore(low, 10, 2100))
            assertFalse(volume.matches(low))
            assertTrue(volume.confirmedForRestore(low, 9, 2100))
            assertTrue(volume.matches(low))
            assertTrue(volume.confirmedForRestore(low, 9, 2200))
            assertFalse(volume.confirmedForRestore(low.copy(serial = 9), 9, 2200))
        }
    }
}
