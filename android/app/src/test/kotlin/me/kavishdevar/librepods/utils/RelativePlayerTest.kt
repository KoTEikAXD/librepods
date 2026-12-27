/* SPDX-License-Identifier: GPL-3.0-or-later */
package me.kavishdevar.librepods.utils

import kotlin.math.pow
import kotlinx.coroutines.runBlocking
import me.kavishdevar.librepods.core.bluetooth.aacp.RoomLevel
import org.junit.Assert.*
import org.junit.Test

class RelativePlayerTest {
    @Test fun losingAConfirmedRouteBlocksRestorationEvenIfTheSameBudsReturn() {
        val route = HearingPlaybackRoute()
        assertFalse(route.accepts(false))
        assertTrue(route.accepts(true))
        route.confirmed = true
        assertTrue(route.accepts(true))
        assertFalse(route.accepts(false))
        assertTrue(route.interrupted.get())
        assertFalse(route.accepts(true))
    }

    @Test fun aNoisyGroupCannotBeScoredEvenWhenQuietReturnsBeforeTheLastBeep() {
        val ear = RelativeListening.Ear(right = false)
        val before = ear.next()
        val group = RelativeAudio.Trial(0)
        group.observe(RoomLevel.MODERATE)
        assertTrue(group.usable)
        group.observe(RoomLevel.HIGH)
        group.observe(RoomLevel.LOW)
        assertFalse(group.usable)
        assertFalse(group.advance(0, {}, { fail() }))
        assertTrue(group.advance(RelativeAudio.WINDOW, {}, { if (group.usable) ear.record(true) }))
        assertArrayEquals(before, ear.next(), 0f)
        val retry = RelativeAudio.Trial(0)
        retry.observe(RoomLevel.LOW)
        assertTrue(retry.usable)
        assertThrows(IllegalStateException::class.java) { retry.observe(null) }
    }

    @Test fun onlyFiniteBoundedSingleEarTrainsOrSilencePass() {
        val data = FloatArray(172_800)
        assertTrue(RelativeAudio.valid(data))
        assertFalse(RelativeAudio.valid(data.copyOf(data.size - 2)))
        assertFalse(RelativeAudio.valid(data.copyOf(data.size + 2)))
        for (trial in HearingBench.sweepTrials) assertTrue(RelativeAudio.valid(HearingBench.sweepPulses(trial)))
        for (right in listOf(false, true)) {
            assertTrue(RelativeAudio.valid(HearingBench.listeningTrain(1000, right, -43.0)))
            assertTrue(RelativeAudio.valid(HearingBench.listeningTrain(8000, right, -84.0)))
        }

        val limit = 10.0.pow(-43.0 / 20).toFloat()
        val at = 4800 * 2
        data[at] = -limit
        data[54_479 * 2] = limit
        assertTrue(RelativeAudio.valid(data))
        for (extra in listOf(at - 2, at + 1, at + 11_280 * 2, 54_480 * 2)) {
            data[extra] = limit
            assertFalse(RelativeAudio.valid(data))
            data[extra] = 0f
        }
        for (bad in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY,
                Math.nextUp(limit), -Math.nextUp(limit))) {
            data[at] = bad
            assertFalse(RelativeAudio.valid(data))
        }
    }

    @Test fun responseWindowFollowsPlayedStereoFramesAndClosesOnce() {
        val start = 100_037
        val trial = RelativeAudio.Trial(start)
        val calls = mutableListOf<String>()
        fun step(position: Int) = trial.advance(start + position, { calls.add("open") }, { calls.add("close") })
        assertFalse(step(-1))
        assertTrue(calls.isEmpty())
        assertFalse(step(0))
        assertFalse(step(86_400))
        assertFalse(step(105_599))
        assertEquals(listOf("open"), calls)
        assertTrue(step(105_600))
        assertTrue(step(105_601))
        assertEquals(listOf("open", "close"), calls)
        assertThrows(IllegalStateException::class.java) {
            RelativeAudio.Trial(start).advance(start + 4800, { fail() }, { fail() })
        }
        val offset = RelativeAudio.Trial(start)
        assertFalse(offset.advance(start + 4080, { assertEquals(15L, it) }, { fail() }))
    }

    @Test fun theCadenceIncludesTheResponseWindowAndAlreadyQueuedSilence() {
        val random = kotlin.random.Random(11)
        val rate = 48_000
        val first = RelativeAudio.nextStart(null, 0, random)
        assertTrue(first + rate / 10 in rate..2 * rate)
        val starts = List(100) { RelativeAudio.nextStart(first, first + RelativeAudio.WINDOW, random) }
        assertTrue(starts.all { it - first in 3 * rate..4 * rate })
        assertTrue(starts.toSet().size > 1)
        val delayed = first + 6 * rate
        assertEquals(delayed, RelativeAudio.nextStart(first, delayed, random))
    }

    private val base = VolumeProof(4, 17, 1000, 81, 81, 81, 7, false)

    @Test fun anUnchangedVolumeReceiptCannotHideAChangedOrInterruptedStream() {
        val peer = byteArrayOf(1,2,3,4,5,6)
        val source = LongArray(93).apply {
            this[0] = 7; this[1] = 1; this[4] = 1; this[17] = 65535
            this[24] = 3; this[25] = 5; this[26] = 4000; this[29] = 5000
            this[30] = 77; this[31] = 13; this[35] = 7
            peer.forEachIndexed { index, value -> this[36 + index] = value.toLong() }
            this[45] = 10; this[61] = 1; this[71] = 10; this[72] = 10
        }
        fun read(index: Int, value: Long) = checkNotNull(NativeGameSnapshot.parse(source.copyOf().apply {
            this[index] = value
        }))
        val stream = RelativeAudio.Stream(peer)
        val unsupported = checkNotNull(NativeGameSnapshot.parse(source.copyOf().apply {
            this[1] = 0
            fill(0, 24, 42)
        }))
        assertTrue(stream.unavailableAtEntry(unsupported))
        assertFalse(stream.unavailableAtEntry(read(1, 0)))
        assertFalse(stream.unavailableAtEntry(read(35, 0)))
        assertTrue(stream.accepts(read(29, 6000)))
        assertFalse(stream.unavailableAtEntry(unsupported))
        assertFalse(stream.accepts(read(1, 0)))
        assertTrue(stream.accepts(read(29, 7000)))
        for (index in listOf(24, 25, 26, 30, 31, 36, 91, 92)) {
            assertFalse("snapshot field $index", stream.accepts(read(index, source[index] + 1)))
        }
        for (flags in listOf(6L, 5L, 3L, 39L)) {
            assertFalse(RelativeAudio.Stream(peer).accepts(read(35, flags)))
        }
    }

    @Test fun cancellationCanWaitForOnlyOurExactPendingLowering() = runBlocking {
        val ack = VolumeProof(4, 18, 2000, 46, 46, 46, 8, false)
        val pending = ack.copy(pending = true, accepted = -1)
        suspend fun run(vararg replies: VolumeProof, interrupt: Int = -1): VolumeProof? {
            val volume = MeterVolume(base, 16, blind = true)
            volume.issue(9, base, 1500)
            var reads = 0
            return RelativeAudio.loweredForRestore(volume, { reads != interrupt },
                { replies[minOf(reads++, replies.lastIndex)] }, { 2100L }, {})
        }
        assertEquals(ack, run(base, pending, ack))
        assertEquals(ack, run(ack))
        assertNull(run(pending))
        assertNull(run(pending, base, ack))
        assertNull(run(pending, ack, interrupt = 1))
        assertNull(run(ack, interrupt = 1))
        for (other in listOf(pending.copy(generation = 5), pending.copy(serial = 19),
            pending.copy(request = 47), ack.copy(accepted = 45), ack.copy(confirmedMs = 1499))) {
            assertNull(run(other, ack))
        }
    }

    @Test fun delayedRightEarCanOnlyReconfirmTheUnchangedListeningLevel() {
        val prior = base.copy(level = 46, request = 46, accepted = 46)
        val now = 481_000L
        assertFalse(prior.canReconfirmListening(301_000L))
        assertTrue(prior.canReconfirmListening(now))
        assertTrue(prior.copy(request = -1, accepted = -1, label = -1).canReconfirmListening(now))
        for (bad in listOf(prior.copy(generation = 0), prior.copy(serial = 0), prior.copy(pending = true),
                prior.copy(level = 45), prior.copy(level = 47), prior.copy(confirmedMs = 0), prior.copy(label = -1),
                prior.copy(request = 45), prior.copy(accepted = 45), base)) {
            assertFalse(bad.canReconfirmListening(now))
        }
        val ack = prior.copy(serial = 18, label = 8, confirmedMs = now + 50)
        assertFalse(RelativeAudio.canStart(9, ack, now + 299))
        assertTrue(RelativeAudio.restored(prior, prior, ack, now, now + 300))
        assertTrue(RelativeAudio.canStart(9, ack, now + 300))
        for (bad in listOf(prior, ack.copy(pending = true), ack.copy(serial = 19), ack.copy(generation = 5),
                ack.copy(confirmedMs = now - 1), ack.copy(accepted = 45), ack.copy(request = 47))) {
            assertFalse(RelativeAudio.restored(prior, prior, bad, now, now + 300))
        }
    }

    @Test fun freshMatchingStartRequiredEvenWhenVolumeIsAlreadyNine() {
        val direct = base.copy(level = 46, request = 46, accepted = 46)
        assertTrue(RelativeAudio.canStart(9, direct, 1250))
        for (index in 10..16) {
            val proof = base.copy(level = MeterVolume.absolute(index))
            assertTrue(RelativeAudio.canStart(index, proof, 301_000))
        }
        for (level in listOf(0, 8, 10, 17, 25)) assertFalse(RelativeAudio.canStart(level, direct, 1250))
        for (time in listOf(0L, 1249L, 301_001L)) assertFalse(RelativeAudio.canStart(9, direct, time))
        for (wrong in listOf(direct.copy(generation = 0), direct.copy(serial = 0),
                direct.copy(pending = true), direct.copy(level = 45)))
            assertFalse(RelativeAudio.canStart(9, wrong, 1250))
    }

    @Test fun restoreProofRequiresTheNextAcknowledgementOnTheSameLink() {
        val lowered = VolumeProof(4, 18, 2000, 46, 46, 46, 8, false)
        val volume = MeterVolume(base, 16, blind = true)
        volume.issue(9, base, 1500)
        assertFalse(volume.matches(lowered))
        assertTrue(volume.confirm(lowered, 2100))
        assertTrue(volume.matches(lowered))
        assertTrue(volume.canRestore(lowered, 9))
        assertFalse(volume.canRestore(lowered, 10))
        assertFalse(volume.canRestore(lowered.copy(serial = 19), 9))
        val reply = base.copy(serial = 19, confirmedMs = 3000)
        fun confirmed(p: VolumeProof) = RelativeAudio.restored(base, lowered, p, 2900, 3100)
        assertTrue(confirmed(reply))
        for (wrong in listOf(reply.copy(generation = 5), reply.copy(serial = 20), reply.copy(pending = true),
                reply.copy(label = -1), reply.copy(level = 80), reply.copy(request = 80), reply.copy(accepted = 80),
                reply.copy(confirmedMs = 2899), reply.copy(confirmedMs = 3101)))
            assertFalse(confirmed(wrong))
    }
}
