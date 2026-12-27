/* SPDX-License-Identifier: GPL-3.0-or-later */
package me.kavishdevar.librepods.core.devices

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.kavishdevar.librepods.core.bluetooth.aacp.packet.AACPPacket
import me.kavishdevar.librepods.core.bluetooth.aacp.packet.EarDetectionResponsePacket
import me.kavishdevar.librepods.core.bluetooth.aacp.types.MessageOpcode
import me.kavishdevar.librepods.core.bluetooth.aacp.types.AudioSourceType
import me.kavishdevar.librepods.core.bluetooth.aacp.types.ControlCommandIdentifier.LISTENING_MODE
import me.kavishdevar.librepods.core.bluetooth.aacp.withBudRole
import me.kavishdevar.librepods.core.bluetooth.aacp.withWearReport
import org.junit.Assert.*
import org.junit.Test

class EarTipFitCheckTest {
    @Test fun delayedReleaseAfterNotificationMaySettleButACallCannotStartAnEar() = runBlocking {
        val source = ArrayDeque(listOf(AudioSourceType.MEDIA, AudioSourceType.NONE, AudioSourceType.NONE))
        var idleChecks = 0
        assertTrue(awaitListeningIdle({ source.removeFirst() }, { ++idleChecks == 2 }))
        assertTrue(source.isEmpty())
        assertFalse(awaitListeningIdle({ AudioSourceType.CALL }, { true }))
        assertFalse(awaitListeningIdle({ AudioSourceType.UNKNOWN }, { true }))
        assertFalse(awaitListeningIdle({ AudioSourceType.MEDIA }, { true }))
    }

    private val baseline = AppleState(controlStates = mapOf(LISTENING_MODE to byteArrayOf(2)))
    private val automatic = baseline.copy(controlStates = mapOf(LISTENING_MODE to byteArrayOf(1)))
    private fun learned(live: AppleState) = live.controlStates[LISTENING_MODE].contentEquals(byteArrayOf(1))

    @Test fun onlyTheLearnedModeCanReplaceTheBaselineAndTonesLockThatChoice() {
        var live = automatic
        val unknown = ListeningGuard(baseline) { live }
        assertFalse(unknown.canPlay())
        assertFalse(unknown.beginTones())
        for (chosen in listOf(automatic, baseline)) {
            val guard = ListeningGuard(baseline, ::learned) { live }
            live = baseline
            assertTrue(guard.canPlay())
            assertFalse(guard.tonesStarted())
            live = automatic
            assertTrue(guard.canPlay())
            assertFalse(guard.canRestore())
            live = chosen
            assertTrue(guard.beginTones())
            assertTrue(guard.tonesStarted())
            assertTrue(guard.canPlay())
            live = if (chosen === automatic) baseline else automatic
            assertFalse(guard.canPlay())
            assertFalse(guard.beginTones())
            assertFalse(guard.canRestore())
        }
    }

    @Test fun learnedModeDoesNotPermitSettingsChangesSpeechOrALostRoute() {
        for (live in listOf(
            automatic.copy(requestedControls = automatic.controlStates),
            automatic.copy(requestedCustomEq = automatic.customEq),
            automatic.copy(microphoneState = automatic.microphoneState.copy(isActive = true)),
            automatic.copy(recordingState = automatic.recordingState.copy(isRecording = true)),
            automatic.copy(conversationAwarenessSequence = 1),
            automatic.copy(conversationAwarenessState = 2),
            automatic.copy(controlStates = mapOf(LISTENING_MODE to byteArrayOf(3))),
            null,
        )) {
            val guard = ListeningGuard(baseline, ::learned) { live }
            assertFalse(guard.canPlay())
            assertFalse(guard.beginTones())
            assertFalse(guard.canRestore())
        }
    }

    @Test fun delayedModeExitMustRestoreTheOriginalOnTheSameRoute() = runBlocking {
        for (restored in listOf(baseline, null, baseline.copy(requestedCustomEq = baseline.customEq))) {
            var live: AppleState? = automatic
            val guard = ListeningGuard(baseline, ::learned) { live }
            assertTrue(guard.beginTones())
            val finishing = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { guard.finishMode() }
            assertFalse(finishing.isCompleted)
            assertFalse(guard.tonesStarted())
            assertFalse(guard.canRestore())
            assertFalse(guard.canPlay())
            live = restored
            finishing.await()
            assertFalse(guard.tonesStarted())
            live = baseline
            assertEquals(restored === baseline, guard.canRestore())
            assertEquals(restored === baseline, guard.canPlay())
            live = automatic
            assertFalse(guard.canPlay())
        }
    }

    @Test fun missingModeExitIsBoundedAndCannotAuthorizeALateVolumeIncrease() = runBlocking {
        var live = automatic
        val guard = ListeningGuard(baseline, ::learned) { live }
        assertTrue(guard.beginTones())
        withTimeout(3_000) { guard.finishMode() }
        live = baseline
        assertFalse(guard.awaitSpeechEnd())
        assertFalse(guard.canPlay())
    }

    @Test fun speechCanEndTheTrialWithoutForfeitingTheOriginalVolume() = runBlocking {
        val start = AppleState(conversationAwarenessState = 9, conversationAwarenessSequence = 2)
        var live: AppleState? = start
        val guard = ListeningGuard(start) { live }
        assertTrue(guard.canPlay())
        assertTrue(guard.canRestore())
        val spoken = start.copy(conversationAwarenessSequence = 3)
        for (stage in listOf(0, 1, 2, 3, 5)) {
            live = spoken.copy(conversationAwarenessState = stage)
            assertFalse(guard.canPlay())
            assertFalse(guard.canRestore())
        }
        for (stage in listOf(4, 6, 7, 8, 9, 10)) {
            live = spoken.copy(conversationAwarenessState = stage)
            assertFalse(guard.canPlay())
            assertTrue(guard.canRestore())
        }
        live = spoken.copy(controlStates = mapOf(LISTENING_MODE to byteArrayOf(2)))
        assertFalse(guard.awaitSpeechEnd())
        live = null // The original route or session is gone.
        assertFalse(guard.canPlay())
        assertFalse(guard.awaitSpeechEnd())
    }

    @Test fun restorationWaitsForSpeechButCannotFollowAHandoff() = runBlocking {
        val start = AppleState()
        val speaking = start.copy(conversationAwarenessState = 1, conversationAwarenessSequence = 1)
        for (next in listOf(speaking.copy(conversationAwarenessState = 4), null)) {
            var live: AppleState? = speaking
            val observed = CompletableDeferred<Unit>()
            val guard = ListeningGuard(start) { observed.complete(Unit); live }
            val cleanup = async { guard.awaitSpeechEnd() }
            observed.await()
            assertFalse(cleanup.isCompleted)
            live = next
            assertEquals(next != null, cleanup.await())
            assertFalse(guard.canPlay())
        }
    }

    @Test fun ordinaryListeningStopsForSpeechOrAChangedSoundSetting() {
        val mode = mapOf(LISTENING_MODE to byteArrayOf(2))
        val start = AppleState(controlStates = mode)
        assertTrue(start.copy(controlStates = mapOf(LISTENING_MODE to byteArrayOf(2))).stableListeningSince(start))
        assertFalse(start.copy(conversationAwarenessSequence = 1).stableListeningSince(start))
        assertFalse(start.copy(conversationAwarenessState = 2).stableListeningSince(start))
        assertFalse(start.copy(requestedCustomEq = start.customEq).stableListeningSince(start))
        assertFalse(start.copy(controlStates = emptyMap()).stableListeningSince(start))
        assertFalse(start.copy(requestedControls = mode).stableListeningSince(start))
    }

    @Test fun sealCheckRejectsActiveSpeechAndSpeechThatEndedBetweenChecks() = runBlocking {
        val quiet = AppleState(conversationAwarenessState = 9, conversationAwarenessSequence = 2)
        for (stage in 1..3) {
            val speaking = quiet.copy(conversationAwarenessState = stage)
            assertFalse(quiet.fitAudioClearSince(speaking))
            assertNull(guardedSealCheck<Int>({ speaking.fitAudioClearSince(speaking) }) {
                error("Must not start during speech")
            })
        }
        var live = quiet
        val result = guardedSealCheck({ live.fitAudioClearSince(quiet) }) {
            live = quiet.copy(conversationAwarenessSequence = 3)
            1
        }
        assertNull(result)
        assertEquals(1, guardedSealCheck({ live.fitAudioClearSince(live) }) { 1 })
    }

    @Test fun bothPhysicalBudsMustBeWornAndFresh() {
        val left = DeviceComponentState(DeviceComponent.LEFT, ComponentStatus.IN_EAR)
        val right = DeviceComponentState(DeviceComponent.RIGHT, ComponentStatus.IN_EAR)
        val ready = AppleState(liveWearReport = true, componentState = setOf(left, right))
        assertTrue(ready.wearingBothForFit())
        assertFalse(ready.copy(liveWearReport = false).wearingBothForFit())
        assertFalse(ready.copy(componentState = setOf(left)).wearingBothForFit())
        for (invalid in ComponentStatus.entries.filterNot { it == ComponentStatus.IN_EAR }) {
            assertFalse(ready.copy(componentState = setOf(left.copy(status = invalid), right)).wearingBothForFit())
            assertFalse(ready.copy(componentState = setOf(left, right, right.copy(status = invalid))).wearingBothForFit())
        }
    }

    @Test fun guidedFitDetectsAReseatEvenWhenOnlyTheFinalWearReportIsObserved() {
        val left = DeviceComponentState(DeviceComponent.LEFT, ComponentStatus.IN_EAR)
        val right = DeviceComponentState(DeviceComponent.RIGHT, ComponentStatus.IN_EAR)
        val both = EarDetectionResponsePacket(setOf(left, right), true)
        val start = AppleState(controlSession = 1, budRoleRaw = listOf(1)).withWearReport(both)
        assertTrue(start.wearingBothForFit())
        assertEquals(0L, start.guidedWearGeneration)
        val resumed = start.copy(conversationAwarenessSequence = 1).withWearReport(both)
        assertEquals(start.guidedWearGeneration, resumed.guidedWearGeneration)
        for (bud in both.componentStates) {
            val removed = both.copy(componentStates = both.componentStates - bud + bud.copy(status = ComponentStatus.OUT_OF_EAR))
            val reseated = resumed.withWearReport(removed).withWearReport(removed).withWearReport(both)
            assertTrue(reseated.wearingBothForFit())
            assertEquals(start.fitPrimaryGeneration, reseated.fitPrimaryGeneration)
            assertEquals(start.guidedWearGeneration + 1, reseated.guidedWearGeneration)
            assertFalse(reseated.sameGuidedWear(start.controlSession, start.guidedWearGeneration))
            val again = reseated.withWearReport(removed).withWearReport(both).scopeAudioRoute(1)
            assertEquals(2L, again.guidedWearGeneration)
            assertFalse(again.sameGuidedWear(reseated.controlSession, reseated.guidedWearGeneration))
            val reconnect = again.copy(controlSession = 2).scopeAudioRoute(1).withWearReport(both)
            assertEquals(0L, reconnect.guidedWearGeneration)
            assertFalse(reconnect.sameGuidedWear(start.controlSession, start.guidedWearGeneration))
        }
    }

    @Test fun reseatingInvalidatesEntryTonesAndVolumeCleanupEvenWithBothBudsBackIn() = runBlocking {
        val left = DeviceComponentState(DeviceComponent.LEFT, ComponentStatus.IN_EAR)
        val right = DeviceComponentState(DeviceComponent.RIGHT, ComponentStatus.IN_EAR)
        val both = EarDetectionResponsePacket(setOf(left, right), true)
        val removed = both.copy(componentStates = setOf(left, right.copy(status = ComponentStatus.OUT_OF_EAR)))
        val start = baseline.copy(controlSession = 7, guidedWearGeneration = 3).withWearReport(both)
        val reseated = start.withWearReport(removed).withWearReport(both)
        assertTrue(reseated.wearingBothForFit())
        assertFalse(reseated.stableListeningSince(start))
        val stale = ListeningGuard(start) { reseated }
        assertFalse(stale.canPlay())
        assertFalse(stale.beginTones())
        assertFalse(stale.canRestore())
        for (mode in listOf(baseline, automatic)) {
            var live = start.copy(controlStates = mode.controlStates)
            val guard = ListeningGuard(start, ::learned) { live }
            assertTrue(guard.beginTones())
            live = reseated.copy(controlStates = mode.controlStates)
            assertFalse(guard.canPlay())
            live = reseated
            guard.finishMode()
            assertFalse(guard.awaitSpeechEnd())
            assertFalse(guard.canRestore())
        }
        var current = reseated
        val fresh = ListeningGuard(reseated) { current }
        assertTrue(fresh.beginTones())
        fresh.finishMode()
        assertTrue(fresh.canRestore())
        current = current.withWearReport(removed).withWearReport(both)
        assertFalse(fresh.canRestore())
    }

    @Test fun unownedOrLostSessionCannotPublish() = runBlocking {
        var owned = false
        assertNull(guardedSealCheck<Int>({ owned }) { error("must not start") })
        owned = true
        assertEquals(1, guardedSealCheck({ owned }) { 1 })
        assertNull(guardedSealCheck({ owned }) { owned = false; 2 })
    }

    @Test fun fitNeedsASettledPrimaryAndRejectsAnEntireSwapBetweenChecks() = runBlocking {
        fun role(value: Byte) = AACPPacket.createUnknownPacket(MessageOpcode.BUD_ROLE, byteArrayOf(value, 0, 0, 0))
        assertNull(AppleState().fitPrimaryGeneration)
        assertNull(AppleState().withBudRole(role(0)).fitPrimaryGeneration)
        val left = AppleState().withBudRole(role(1))
        val generation = requireNotNull(left.fitPrimaryGeneration)
        assertNull(left.copy(stemPrimarySwitching = true).fitPrimaryGeneration)
        assertNull(left.withBudRole(null).fitPrimaryGeneration)
        assertNotEquals(generation, left.withBudRole(null).withBudRole(role(1)).fitPrimaryGeneration)
        var state = left
        val result = guardedSealCheck({ state.fitPrimaryGeneration == generation }) {
            state = state.withBudRole(role(2)).withBudRole(role(1))
            1
        }
        assertEquals(left.budRoleRaw, state.budRoleRaw)
        assertNull(result)
        assertEquals(generation, left.withBudRole(role(1)).fitPrimaryGeneration)
    }

    @Test fun aLocalPlaybackStemRefreshPreservesTheFitAndListeningSession() = runBlocking {
        val role = AACPPacket.createUnknownPacket(MessageOpcode.BUD_ROLE, byteArrayOf(1, 0, 0, 0))
        val start = AppleState(controlSession = 1).withBudRole(role)
        val primary = requireNotNull(start.fitPrimaryGeneration)
        var state = start
        val result = guardedSealCheck({ state.fitPrimaryGeneration == primary }) {
            state = start.copy(stemRouteGeneration = start.stemRouteGeneration + 1)
            assertNotEquals(start.stemActionGeneration, state.stemActionGeneration)
            assertTrue(state.stableListeningSince(start))
            1
        }
        assertEquals(1, result)
        assertEquals(primary, state.fitPrimaryGeneration)
        val lost = state.copy(stemOwnerGeneration = state.stemOwnerGeneration + 1)
        assertNotEquals(primary, lost.fitPrimaryGeneration)
    }

    @Test fun interruptionCancelsPlaybackAndWaitsForCleanup() = runBlocking {
        var cleanup = 0
        withTimeout(3_000) {
            var owned = true
            val result = guardedSealCheck<Int>({ owned }) {
                try { owned = false; awaitCancellation() } finally { cleanup++ }
            }
            assertNull(result)
            assertEquals(1, cleanup)
            val started = CompletableDeferred<Unit>()
            val leaving = async {
                guardedSealCheck<Int>({ true }) {
                    try { started.complete(Unit); awaitCancellation() } finally { cleanup++ }
                }
            }
            started.await()
            leaving.cancelAndJoin()
            assertTrue(leaving.isCancelled)
            assertEquals(2, cleanup)
        }
    }
}
