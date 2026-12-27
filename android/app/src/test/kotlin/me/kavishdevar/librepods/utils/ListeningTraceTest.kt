/* SPDX-License-Identifier: GPL-3.0-or-later */
package me.kavishdevar.librepods.utils

import me.kavishdevar.librepods.core.bluetooth.aacp.ListeningNoise
import me.kavishdevar.librepods.utils.RelativeListening.Ear
import me.kavishdevar.librepods.utils.RelativeListening.Probe
import me.kavishdevar.librepods.utils.RelativeListening.Stage
import org.junit.Assert.*
import org.junit.Test

class ListeningTraceTest {
    @Test fun crossedClockTickIsResampledAndDispatchGraceUsesTheRecordedPulse() {
        val times = ArrayDeque(listOf(50L, 51L, 51L))
        val elapsed = ArrayDeque(listOf(5050L, 5051L))
        val trace = ListeningTrace.start({ times.removeFirst() }, { elapsed.removeFirst() })
        assertEquals(5100L, trace.elapsed(100))
        var now = 2188L
        val gate = RelativeListening.Responses { now }
        gate.openAt(100L)
        assertEquals(113L, gate.remainingMs())
        now = 2295L
        gate.tap(2199L)
        now = 2301L
        assertEquals(0L, gate.remainingMs())
        assertTrue(gate.close())
    }
    private fun trial(level: Double = 0.0, heard: Boolean = false, auditory: Float = 15f): ListeningTrace.Trial {
        val probe = Probe(2000.0, listeningOffset(2000.0) + level, Stage.ADAPTIVE)
        return ListeningTrace.Trial(probe, 0, 46).also { row ->
            row.heard = heard
            row.frames = List(32) { ListeningNoise((it - 10) * 100L, auditory, 20f, 5f) }
        }
    }

    @Test fun secondMaskedMissIsAcceptedWithItsFlagAndResetsTheCount() {
        val gate = ListeningRetries()
        for (level in listOf(0.0, 6.0)) {
            val first = trial(level)
            assertFalse(gate.score(first, true))
            assertEquals("masked_retry", first.disposition)
            val second = trial(level)
            assertTrue(gate.score(second, true))
            assertEquals(true, second.masked)
            assertEquals("accepted", second.disposition)
        }
    }

    @Test fun roomRetriesNeitherConsumeNorResetTheInterferenceRetry() {
        val gate = ListeningRetries()
        val noisy = trial()
        assertFalse(gate.score(noisy, false))
        assertEquals("room_retry", noisy.disposition)
        assertFalse(gate.score(trial(), true))
        assertFalse(gate.score(trial(heard = true), false))
        assertTrue(gate.score(trial(), true))
    }

    @Test fun cleanAnswersAfterAMaskedMissKeepTheirOwnFlagAndResetTheCount() {
        val gate = ListeningRetries()
        for (heard in listOf(false, true)) {
            assertFalse(gate.score(trial(), true))
            val clean = trial(heard = heard, auditory = -30f)
            assertTrue(gate.score(clean, true))
            assertEquals(false, clean.masked)
        }
        assertFalse(gate.score(trial(), true))
    }

    @Test fun belowZeroMissesAndHeardAnswersBypassTheRetryEvenWhenFlagged() {
        val gate = ListeningRetries()
        val below = trial(-0.001)
        assertTrue(gate.score(below, true))
        assertEquals(true, below.masked)
        // Synthetic value above the classifier's much higher heard-response cutoff.
        val heard = trial(heard = true, auditory = 1024f)
        assertTrue(gate.score(heard, true))
        assertEquals(true, heard.masked)
        assertFalse(gate.score(trial(), true))
    }

    @Test fun missingReadingsLeaveTheMaskUnknownAndDoNotRequestARetry() {
        val gate = ListeningRetries()
        val stale = trial().also { it.frames = emptyList() }
        assertTrue(gate.score(stale, true))
        assertNull(stale.masked)
    }

    @Test fun onlySuccessfulCleanupExportsTheEightFittedPeaksAlongsideFiveBlindChecks() {
        val trace = ListeningTrace(10_000)
        val ear = Ear(false, kotlin.random.Random(11))
        val gate = ListeningRetries()
        var now = 10_000L
        while (!ear.finished) {
            val probe = ear.probe
            val row = trace.begin(probe, now, 46)
            row.verified = true
            row.heard = !probe.silent && probe.level >= 5
            assertTrue(gate.score(row, true))
            ear.record(checkNotNull(row.heard))
            now += 3500
        }
        assertTrue(ear.usable)
        val lines = trace.csv(ear, "complete", true).lines()
        val header = lines.first().split(',')
        assertEquals(2, lines.count { ",SILENCE," in it })
        val model = header.indexOf("model_hz_dbfs_status")
        val checks = header.indexOf("check_hz_dbfs_status")
        assertTrue(lines.drop(1).dropLast(1).all { it.split(',')[model].isEmpty() })
        val last = lines.last().split(',')
        assertEquals(8, last[model].split(';').size)
        assertEquals(5, last[checks].split(';').size)
        for ((outcome, restored) in listOf("interrupted" to true, "complete" to false)) {
            val invalid = trace.csv(ear, outcome, restored).lines().last().split(',')
            assertEquals("", invalid[model])
        }
    }

    @Test fun openingTheWindowLateDoesNotShiftASilentControlOrTheRecordedPulse() {
        val trace = ListeningTrace(10_000L, 400L)
        var uptime = 400L
        val responses = RelativeListening.Responses { uptime }
        responses.observe(trace::tap)
        val row = trace.begin(Probe(1000.0, -84.0, Stage.SILENCE), 10_000L, 46)
        val pulse = uptime + 100
        row.pulseMs = trace.elapsed(pulse)
        uptime += 12 // Playback has already advanced while waiting for the response lock.
        responses.openAt(pulse)
        uptime = pulse + RelativeAudio.RESPONSE_MS
        responses.tap(uptime)
        row.heard = responses.close()
        assertEquals(false, row.heard)
        assertTrue(ListeningRetries().score(row, true))
        val csv = trace.csv(Ear(false), "interrupted", false).lines()
        val values = csv.first().split(',').zip(csv.last().split(',')).toMap()
        assertEquals("100", values["first_pulse_ms"])
        assertEquals("2200|2200|late", values["taps_down_dispatch_kind"])
        responses.openAt(uptime)
        responses.tap(uptime)
        assertTrue(responses.close())
    }

    @Test fun dispatchGracePreservesTheExactBoundaryAndNoClockOrIdentifierIsExported() {
        val base = 9000000L
        var now = base
        val trace = ListeningTrace(base)
        val responses = RelativeListening.Responses { now }
        responses.observe(trace::tap)
        val ear = Ear(true)
        val row = trace.begin(ear.probe, now, 46)
        row.sentMs = now + 5
        row.queuedMs = now + 8
        now += 20
        row.pulseMs = now + 100
        responses.openAt(now + 100)
        responses.tap(now)
        now += 2250
        responses.tap(now - 51)
        responses.tap(now - 51)
        responses.tap(now - 50)
        row.heard = responses.close()
        assertEquals(true, row.heard)
        row.verified = true
        row.frames = listOf(ListeningNoise(-100, 5f, 6f, 7f))
        val retries = ListeningRetries()
        assertTrue(retries.score(row, true))
        now += 1000
        val silent = trace.begin(Probe(1000.0, -84.0, Stage.SILENCE), now, 46)
        responses.tap(now)
        responses.reset()
        responses.tap(now + 7)
        silent.heard = false
        assertTrue(retries.score(silent, true))
        assertNull(silent.masked)
        val lines = trace.csv(ear, "interrupted", false).lines()
        assertEquals(3, lines.size)
        assertEquals(1, lines.map { it.split(',').size }.distinct().size)
        assertTrue(lines[1].startsWith("R,1,OPENING,1000.0,-60.0,6.0,0,5,8,120,,9,46,46,true,,accepted,"))
        assertTrue(lines[1].contains("-100|5.0|6.0|7.0"))
        assertTrue(lines[1].contains("20|20|early;2219|2270|heard;2219|2270|duplicate;2220|2270|late"))
        assertTrue(lines[2].startsWith("R,2,SILENCE,,,,3270,"))
        assertTrue(lines[2].contains(",3270|3270|outside,0,interrupted,false,"))
        assertFalse(lines.any { it.contains("9000") })
    }
}
