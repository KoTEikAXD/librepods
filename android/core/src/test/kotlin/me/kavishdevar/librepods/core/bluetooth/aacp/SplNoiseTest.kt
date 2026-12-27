/* SPDX-License-Identifier: GPL-3.0-or-later */
package me.kavishdevar.librepods.core.bluetooth.aacp

import com.google.protobuf.ByteString
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.kavishdevar.librepods.core.bluetooth.aacp.rtbuddy.proto.SensorCommand
import me.kavishdevar.librepods.core.bluetooth.aacp.rtbuddy.proto.SensorDataWX
import me.kavishdevar.librepods.core.bluetooth.aacp.rtbuddy.proto.SensorDescriptor
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class SplNoiseTest {
    private val hid = "0600ff0960a10185010636ff090176c0019501810285010636ff09017560b102c0".hexToByteArray()
    private val owner = StemRoute.Primary(4, false, role = 2)

    private fun report() = ByteBuffer.allocate(57).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("010100fcff00002c00".hexToByteArray())
        listOf(1f, 10f, 100f, 1000f, .1f, .01f, .001f, .0001f).forEach { putFloat(it) }
    }.array()

    @Test fun eightLogPowersAreFreshOnlyForOneSecondAndBadInputInvalidatesThemImmediately() {
        val reader = SplReports()
        val reading = report()
        reader.input(reading, 0, 57, 100)
        val value = reader.snapshot(owner, 1_099)
        assertEquals(999L, value.ageMs)
        assertEquals(4L, value.primaryGeneration)
        assertEquals(2, value.primaryRole)
        assertArrayEquals(doubleArrayOf(0.0, 10.0, 20.0, 30.0, -10.0, -20.0, -30.0, -40.0),
            value.bandsDb.toDoubleArray(), 1e-5)
        assertTrue(reader.snapshot(owner, 1_100).bandsDb.isEmpty())
        val errors = listOf(reading.copyOf(56), reading.copyOf(58)) +
            listOf(0, 1, 2, 5, 6, 7, 8).map { offset -> report().also { it[offset] = 2 } } +
            listOf(0f, -1f, Float.NaN, Float.POSITIVE_INFINITY).map { bad ->
                report().also { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putFloat(37, bad) }
            }
        for (error in errors) {
            reader.input(reading, 0, 57, 200)
            reader.input(error, 0, error.size, 201)
            assertTrue(reader.snapshot(owner, 202).bandsDb.isEmpty())
        }
        assertEquals(errors.size.toLong(), reader.snapshot(owner, 202).rejected)
        val next = report().also {
            it[3] = 1
            it[4] = 0
            ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putFloat(41, Float.NaN)
        }
        reader.input(next, 0, 57, 300)
        assertEquals(value.bandsDb, reader.snapshot(owner, 301).bandsDb)
    }

    private fun sample(sequence: Int, instant: Float = 18f, steady: Float = 21f, tone: Float = 0f) =
        ByteBuffer.wrap(report()).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(3, sequence.toShort())
            putFloat(41, tone)
            putFloat(45, instant)
            putFloat(49, steady)
        }.array()

    @Test fun listeningHistoryIsBoundedFreshAndIndependentOfRoomAnalysis() {
        val history = ListeningNoiseHistory()
        val reader = SplReports().apply { listening = history }
        fun feed(sequence: Int, elapsed: Long, tone: Float = 19f, instant: Float = 18f) {
            reader.input(sample(sequence, instant = instant, tone = tone), 0, 57, elapsed)
        }
        repeat(130) { feed(it, 10_000L + it * 100) }
        val saved = history.snapshot(0, 22_900)
        assertEquals(128, saved.size)
        assertEquals(10_200L, saved.first().elapsedMs)
        assertEquals(saved.takeLast(2), history.snapshot(22_800, 23_400))
        assertTrue(history.snapshot(0, 23_401).isEmpty())
        assertTrue(history.snapshot(0, 22_899).isEmpty())
        feed(130, 23_900)
        assertEquals(1, history.snapshot(0, 23_900).size)
        feed(131, 24_000, Float.NaN)
        assertTrue(history.snapshot(0, 24_000).isEmpty())
        assertEquals(18.0, reader.snapshot(owner, 24_000).instantaneousDbA)
        feed(132, 24_100)
        feed(133, 24_200, instant = -128f)
        assertTrue(history.snapshot(0, 24_200).isEmpty())
        feed(134, 24_300)
        reader.resetAnalysis()
        assertTrue(history.snapshot(0, 24_300).isEmpty())
        assertEquals(128, saved.size)
    }

    @Test fun guidedRoomAndHistoryRejectLateReportsAcrossWrapUntilTheProviderChanges() {
        val history = ListeningNoiseHistory()
        val reader = SplReports().apply { listening = history }
        val descriptor = SensorDescriptorLayout.Service("SPL0", hid, 57, null, true)
        reader.announce(31, descriptor)
        repeat(50) { reader.input(sample(65_500 + it), 0, 57, 1_000L + it * 100) }
        assertEquals(RoomLevel.LOW, reader.snapshot(owner, 5_900).room)
        assertEquals(50, history.snapshot(0, 5_900).size)

        // The last sequence was 13. Neither a changed duplicate nor an older packet is new.
        reader.input(sample(13, tone = 23f), 0, 57, 6_200)
        reader.input(sample(12), 0, 57, 6_401)
        assertEquals(501L, reader.snapshot(owner, 6_401).ageMs)
        assertTrue(history.snapshot(0, 6_401).isEmpty())
        reader.input(sample(11), 0, 57, 6_900)
        assertNull(reader.snapshot(owner, 6_900).room)
        assertEquals(53L, reader.snapshot(owner, 6_900).received)

        reader.announce(31, descriptor)
        reader.input(sample(1), 0, 57, 7_000)
        assertEquals(1, history.snapshot(0, 7_000).size)
        assertNull(reader.snapshot(owner, 7_000).room)
        reader.input(sample(2), 0, 57, 0)
        assertTrue(history.snapshot(0, 7_000).isEmpty())
        assertTrue(reader.snapshot(owner, 7_000).bandsDb.isEmpty())
    }

    @Test fun lateHighReportInsideTheGroupSurvivesRecoveryInTheSameBatch() {
        val history = ListeningNoiseHistory()
        val reader = SplReports().apply { listening = history }
        var sequence = 65_450
        fun feed(time: Long, instant: Float) = reader.input(sample(sequence++, instant), 0, 57, time)
        repeat(80) { feed(100L + it * 100, 18f) }
        repeat(25) { feed(8_100L + it * 100, 41f) }
        assertTrue(history.roomValid(8_401, 10_601, 10_601))

        // The socket read preceded the cutoff even though the player had polled for the last time.
        feed(10_600, 41f)
        assertEquals(RoomLevel.HIGH, reader.snapshot(owner, 10_701).room)
        assertFalse(history.roomValid(8_401, 10_601, 10_701))
        repeat(34) { feed(10_600, 18f) }
        assertEquals(RoomLevel.LOW, reader.snapshot(owner, 10_701).room)
        assertFalse(history.roomValid(8_401, 10_600, 10_701))
        assertFalse(history.roomValid(10_600, 10_701, 10_701))
        assertTrue(history.roomValid(10_601, 10_701, 10_701))
        feed(10_702, -128f)
        assertFalse(history.roomValid(10_601, 10_702, 10_702))
    }

    @Test fun roomCoverageRequiresFreshUnbrokenReadingsAndIgnoresLaterNoiseAndMissingMasking() {
        val history = ListeningNoiseHistory()
        fun add(time: Long, room: RoomLevel? = RoomLevel.LOW, auditory: Float = 12f) =
            history.add(ListeningNoise(time, auditory, 18f, 20f), room)
        add(1_000)
        add(1_500, RoomLevel.MODERATE, Float.NaN)
        assertTrue(history.snapshot(0, 1_500).isEmpty())
        assertTrue(history.roomValid(1_100, 2_000, 2_000))
        assertFalse(history.roomValid(1_100, 2_000, 2_001))
        add(2_001)
        assertFalse(history.roomValid(1_100, 2_001, 2_001))
        add(2_101, RoomLevel.HIGH)
        assertTrue(history.roomValid(2_001, 2_100, 2_101))
        assertFalse(history.roomValid(2_001, 2_101, 2_101))
        add(2_201, null)
        add(2_301)
        assertFalse(history.roomValid(2_201, 2_301, 2_301))
        assertFalse(history.roomValid(2_301, 2_300, 2_301))
        assertFalse(history.roomValid(2_301, 2_302, 2_301))
        assertTrue(history.roomValid(2_301, 2_301, 2_301))
        repeat(128) { add(2_400L + it) }
        assertFalse(history.roomValid(2_301, 2_527, 2_527))
        assertTrue(history.roomValid(2_401, 2_527, 2_527))
    }

    @Test fun maskingEstimateCanChangeIndependentlyOfAllEightBands() {
        val reader = SplReports()
        fun read(sequence: Int, estimate: Float): SplNoise {
            val now = sequence * 100L
            reader.input(sample(sequence, tone = estimate), 0, 57, now)
            return reader.snapshot(owner, now)
        }
        // Replayed 9B47 output for two different spectra in the same band.
        val near = read(1, 40f)
        val far = read(2, 20f)
        assertEquals(40.0, near.toneNoiseDb)
        assertEquals(20.0, far.toneNoiseDb)
        assertEquals(near.bandsDb, far.bandsDb)
        assertEquals(near.instantaneousDbA, far.instantaneousDbA)
        assertEquals(near.stationaryDbA, far.stationaryDbA)
        assertEquals(-12.0, read(3, -12f).toneNoiseDb)
        assertNull(read(4, 0f).toneNoiseDb)
        assertEquals(20.25, read(5, 20.25f).toneNoiseDb)
    }

    @Test fun unalignedReportAdvancesEachHistoryBeforeUiSamplingAndKeepsToneSeparate() {
        val reader = SplReports()
        repeat(50) { i ->
            val packed = byteArrayOf(21, 0) + sample(65530 + i, 24.5f, 22.25f, if (i % 2 == 0) -128f else 91f)
            reader.input(packed, 2, 57, i * 100L)
        }
        val start = reader.snapshot(owner, 4900)
        assertEquals(24.5, start.instantaneousDbA)
        assertEquals(22.25, start.stationaryDbA)
        assertEquals(91.0, start.toneNoiseDb)
        assertEquals(16, start.spectrumDb.size)
        assertEquals(RoomLevel.LOW, start.room)
        repeat(50) { reader.input(sample(it, steady = 38f, tone = -128f), 0, 57, 5000L + it * 100) }
        val noisy = reader.snapshot(owner, 9900)
        assertNull(noisy.toneNoiseDb)
        assertEquals(RoomLevel.HIGH, noisy.room)
        repeat(50) { reader.input(sample(50 + it), 0, 57, 10000L + it * 100) }
        val quiet = reader.snapshot(owner, 14900)
        assertNull(quiet.toneNoiseDb)
        assertEquals(RoomLevel.LOW, quiet.room)
    }

    @Test fun staleReplayInvalidInputOrModeChangeCannotCarryAQuietResultForward() {
        val reader = SplReports()
        fun assertCold(now: Long) {
            val expired = reader.snapshot(owner, now)
            assertNull(expired.room)
            assertNull(expired.instantaneousDbA)
            assertTrue(expired.spectrumDb.isEmpty())
            assertTrue(expired.possibleHz.isEmpty() && expired.elevatedHz.isEmpty())
        }
        repeat(50) { reader.input(sample(it), 0, 57, it * 100L) }
        repeat(12) { reader.input(sample(49), 0, 57, 5000L + it * 100) }
        assertCold(6100)
        reader.input(sample(50), 0, 57, 6200)
        assertNull(reader.snapshot(owner, 6200).room)
        for (invalid in listOf(sample(51, instant = Float.NaN), sample(52, steady = Float.POSITIVE_INFINITY),
            sample(53, steady = -128f))) {
            reader.input(invalid, 0, 57, 6300)
            assertCold(6300)
        }
        assertEquals(3L, reader.snapshot(owner, 6300).rejected)
        reader.input(sample(54), 0, 57, 6400)
        assertNull(reader.snapshot(owner, 6400).room)
        reader.resetAnalysis()
        assertCold(6401)
        assertEquals(64L, reader.snapshot(owner, 6401).received)
    }

    @Test fun requiresExactDescriptorAndUniqueCurrentService() {
        val reader = SplReports()
        fun entry(data: ByteArray = hid, maximum: Long = 57, name: String = "SPL0") =
            SensorDescriptorLayout.Service(name, data, maximum, null, true)
        reader.announce(17, entry(maximum = 56))
        reader.announce(18, entry(name = "activity"))
        reader.announce(19, entry(hid.copyOf().also { it[2] = 0 }))
        assertNull(reader.service)
        reader.announce(18, entry())
        assertEquals(18, reader.service)
        val first = reader.generation
        reader.announce(17, entry())
        assertNull(reader.service)
        reader.announce(17, null)
        assertEquals(18, reader.service)
        assertTrue(reader.generation > first)
        reader.retire()
        assertNull(reader.service)
    }

    private fun frame(body: ByteArray) =
        byteArrayOf(4, 0, 4, 0, 0x17, 0, 0, 0, 16, 0, body.size.toByte(), (body.size ushr 8).toByte()) + body

    private fun catalog(service: Int): ByteArray {
        // 9B47 Probe catalog, including nonzero dictionary padding. Service numbers may change.
        val dictionary = ("d3000000050000810d0000094d61785265706f727453697a65010000400000043900000000000000" +
            "0800000956656e646f72494440000004ac05000000000000100000094163636573736f727953657276696365" +
            "0400000953504c300b0000094d61784649464f53697a650340000004190000000000000010000009" +
            "5265706f727444657363726970746f722100008a").hexToByteArray() + hid + byteArrayOf(1,0,0)
        return frame(SensorDataWX.newBuilder().setSeq(1).setLogType(3)
            .addSensorDescriptor(SensorDescriptor.newBuilder().setServiceValue(service)
                .setSensorDescriptor(ByteString.copyFrom(dictionary)))
            .build().toByteArray())
    }

    @Test fun silentRoomCheckNeedsDistinctTimedReportsEvenWithoutListeningHistory() = runBlocking {
        var clock = 1_000L
        val manager = RTBuddyManager({ error("Unexpected write") }, { error("Unexpected write") },
            { true }, { 9 }, { _, _ -> }, {}, {}, {}, stemAllowed = { true },
            sourceClockNanos = { clock * 1_000_000L })
        fun report(sequence: Int, instant: Float = 18f) = frame(SensorDataWX.newBuilder().setLogType(3)
            .addAnotherSensorStream(ByteString.copyFrom(byteArrayOf(31, 0) + sample(sequence, instant)))
            .build().toByteArray())
        fun snapshot() = synchronized(manager) { checkNotNull(manager.currentSplNoise()) }
        manager.use {
            manager.setStemRole(2)
            manager.feed(catalog(31))
            val ready = CompletableDeferred<SplNoise>()
            val viewer = launch { manager.observeSplNoise().collect { ready.complete(it) } }
            try {
                val before = withTimeout(3_000) { ready.await() }
                manager.measureNoise(before, { false }, { error("Unexpected heartbeat") }) { state ->
                    if (state.phase != NoisePhase.STARTING) return@measureNoise
                    repeat(50) { i ->
                        clock = 1_000L + i * 100
                        manager.feed(report(65_500 + i), clock * 1_000_000L)
                    }
                    assertEquals(RoomLevel.LOW, snapshot().room)
                    // The last sequence is 13 after wrap. A changed duplicate or late packet cannot refresh it.
                    clock += 300
                    manager.feed(report(13, 23f), clock * 1_000_000L)
                    assertEquals(300L, snapshot().ageMs)
                    clock += 700
                    manager.feed(report(12), clock * 1_000_000L)
                    assertEquals(1_000L, snapshot().ageMs)
                    assertNull(snapshot().room)
                    manager.feed(report(14))
                    assertNull(snapshot().ageMs)
                }
                assertEquals(52L, snapshot().received)
                assertEquals(1L, snapshot().rejected)
                manager.feed(report(1))
                assertEquals(0L, snapshot().ageMs)
            } finally {
                viewer.cancelAndJoin()
            }
        }
    }

    @Test fun guidedSessionUsesSocketArrivalForDistinctPackedAndRepeatedFramesOnly() = runBlocking {
        var clock = 50_200L
        val manager = RTBuddyManager({ error("Unexpected write") }, { error("Unexpected write") },
            { true }, { 9 }, { _, _ -> }, {}, {}, {}, stemAllowed = { true },
            sourceClockNanos = { clock * 1_000_000L })
        fun command(sequence: Int, tone: Float) = SensorDataWX.newBuilder().setCommand(SensorCommand.newBuilder()
            .setServiceValue(31).setPayload(ByteString.copyFrom(sample(sequence, 23.5f, 20.25f, tone))))
            .build().toByteArray()
        val burst = frame(byteArrayOf(16, 3) + command(65535, -128f) + command(65535, -128f) + command(0, 0f))
        val packed = frame(SensorDataWX.newBuilder().setLogType(3)
            .addAnotherSensorStream(ByteString.copyFrom(byteArrayOf(31, 0) + sample(1, 21f, 19.5f, -4.25f)))
            .build().toByteArray())
        lateinit var previous: SplNoise
        manager.use {
            manager.setStemRole(2)
            manager.feed(catalog(31))
            assertTrue(manager.withListeningNoise { owner ->
                previous = owner
                manager.feed(burst, 50_000_999_999L)
                assertEquals(200L, synchronized(manager) { manager.currentSplNoise()?.ageMs })
                manager.feed(packed, 50_100_000_000L)
                manager.feed(burst, 50_200_000_000L)
                assertEquals(100L, synchronized(manager) { manager.currentSplNoise()?.ageMs })
                val frames = listOf(ListeningNoise(50_000, -128f, 23.5f, 20.25f),
                    ListeningNoise(50_000, 0f, 23.5f, 20.25f), ListeningNoise(50_100, -4.25f, 21f, 19.5f))
                assertEquals(frames, manager.listeningNoise(owner, 50_000))
                assertEquals(frames.takeLast(1), manager.listeningNoise(owner, 50_001))
                assertTrue(manager.listeningNoise(owner, 50_101).isEmpty())
                clock = 50_601L
                assertTrue(manager.listeningNoise(owner, 0).isEmpty())
                assertEquals(501L, synchronized(manager) { manager.currentSplNoise()?.ageMs })
                true
            })
            assertTrue(manager.listeningNoise(previous, 0).isEmpty())
            assertTrue(manager.withListeningNoise { owner ->
                assertTrue(manager.listeningNoise(owner, 0).isEmpty())
                manager.feed(packed, 50_600_000_000L)
                assertEquals(1, manager.listeningNoise(owner, 0).size)
                assertTrue(manager.listeningNoise(previous, 0).isEmpty())
                repeat(75) { i ->
                    clock = 50_700L + i * 100
                    manager.feed(frame(byteArrayOf(16, 3) + command(2 + i, 0f)), clock * 1_000_000L)
                }
                assertTrue(manager.listeningRoomValid(owner, 55_800, 58_000))
                assertFalse(manager.listeningRoomValid(previous, 55_800, 58_000))
                manager.feed(catalog(31))
                manager.feed(packed, clock * 1_000_000L)
                assertFalse(manager.listeningRoomValid(owner, 55_800, 58_000))
                assertTrue(manager.listeningNoise(owner, 0).isEmpty())
                true
            })
        }
    }

    @Test fun viewerObservesRepeatedAndPackedInputsWithoutWritesAndFencesRoleAndCatalogChanges() = runBlocking {
        var sends = 0
        val manager = RTBuddyManager({ sends++; true }, { sends++; true }, { true }, { 9 }, { _, _ -> }, {}, {}, {},
            sourceClockNanos = { 50_200_000_000L })
        fun snapshot() = synchronized(manager) { manager.currentSplNoise() }
        fun owns(generation: Long) = synchronized(manager) { manager.matchingSplProvider(31, generation) }
        fun command(service: Int) = SensorDataWX.newBuilder().setCommand(SensorCommand.newBuilder()
            .setServiceValue(service).setPayload(ByteString.copyFrom(report()))).build().toByteArray()
        val repeated = frame(byteArrayOf(16, 3) + command(31) + command(31) + command(18))
        manager.use {
            manager.feed(catalog(31))
            manager.feed(repeated)
            val ready = CompletableDeferred<SplNoise>()
            val viewer = launch { manager.observeSplNoise().collect { ready.complete(it) } }
            try {
                val initial = withTimeout(3_000) { ready.await() }
                assertEquals(31, initial.service)
                assertEquals(0L, initial.received)
                manager.feed(repeated.copyOf(20))
                manager.feed(repeated.copyOfRange(20, repeated.size))
                assertEquals(2L, snapshot()?.received)
                assertEquals(0L, snapshot()?.ageMs)
                val packed = SensorDataWX.newBuilder().setLogType(3)
                    .addAnotherSensorStream(ByteString.copyFrom(byteArrayOf(31, 0) + report())).build()
                manager.feed(frame(packed.toByteArray()))
                assertEquals(3L, snapshot()?.received)
                manager.setStemRole(2)
                assertEquals(0L, snapshot()?.received)
                manager.feed(repeated)
                manager.setSuspended(true)
                assertNull(snapshot())
                manager.setSuspended(false)
                assertEquals(0L, snapshot()?.received)
                manager.retireStemProvider()
                assertFalse(owns(initial.providerGeneration))
                manager.stemPrimarySettled()
                manager.feed(repeated)
                assertNull(snapshot()?.service)
                manager.feed(catalog(31))
                assertFalse(owns(initial.providerGeneration))
                manager.feed(repeated)
                assertEquals(2L, snapshot()?.received)
            } finally {
                viewer.cancelAndJoin()
            }
            assertNull(snapshot())
            val reopened = manager.observeSplNoise().first()
            assertEquals(0L, reopened.received)
            assertTrue(owns(reopened.providerGeneration))
            assertEquals(0, sends)
        }
    }
}
