package me.kavishdevar.librepods.core.devices

import org.junit.Assert.*
import org.junit.Test

class HearingModeConfirmationTest {
    private fun control(id: Int, value: Int, second: Int = 0) = byteArrayOf(4, 0, 4, 0, 9, 0, id.toByte(), value.toByte(), second.toByte(), 0, 0)
    private fun pme() = ByteArray(140) { (it * 3).toByte() }.apply {
        byteArrayOf(4, 0, 4, 0, 0x53, 0, 0x84.toByte(), 0, 2, 1, 2, 2).copyInto(this)
    }
    private fun baseline() = HearingModes().withReport(control(0x2c, 1, 2)).withReport(control(0x33, 2)).withReport(pme())

    private fun HearingModes.sent(enabled: Boolean): HearingModes =
        afterHearingAidSend(togglePlan(HearingMode.HEARING_AID, enabled)!!, hearingRevision, assistRevision)

    @Test fun silentToggleAllowsAdjustmentsAndAnotherSwitchWithoutConfirmingClinicalState() {
        var modes = baseline()
        for (target in listOf(true, false, true)) {
            assertTrue(modes.canChange(HearingMode.HEARING_AID, target))
            val packets = modes.togglePlan(HearingMode.HEARING_AID, target)!!.packets
            assertEquals(if (target) listOf(0x33, 0x2c, 0x0d) else listOf(0x33, 0x2c), packets.map { it[6].toInt() })
            assertArrayEquals(control(0x33, if (target) 1 else 2), packets[0])
            assertArrayEquals(control(0x2c, 1, if (target) 1 else 2), packets[1])
            modes = modes.sent(target)
            assertEquals(target, modes.hearingAidSelected)
            assertEquals(target, modes.hearingAidRequested)
            assertNull(modes.uncertain)
            assertNull(modes.hearingAidEnabled)
            assertNull(modes.mediaAssistEnabled)
            assertEquals(false, modes.mediaAssistSelected)
            assertFalse(modes.clinicalReportsKnown)
            assertTrue(modes.canAdjustHearingAid)
            assertFalse(modes.customTransparencyAllowed)
            assertNull(modes.accommodationsReport(1))
            assertNull(modes.plan(HearingMode.HEARING_AID, !target))
            assertFalse(modes.canChange(HearingMode.MEDIA_ASSIST, true))
        }
        val replaced = AppleState(controlSession = 2L, hearingModes = modes).scopeAudioRoute(1L).hearingModes
        assertNull(replaced.hearingAidSelected)
        assertFalse(replaced.canAdjustHearingAid)
        assertFalse(replaced.canChange(HearingMode.HEARING_AID, false))
    }

    @Test fun adjustmentsRequireAnEnrolledIdlePairAndValidReportsBeforeTheSwitch() {
        assertFalse(HearingModes.empty().canAdjustHearingAid)
        assertFalse(HearingModes.empty().withReport(control(0x2c, 1, 2)).canAdjustHearingAid)
        assertFalse(baseline().withReport(control(0x2c, 2, 0)).canAdjustHearingAid)
        val sent = baseline().sent(true)
        for (modes in listOf(baseline(), sent)) {
            assertTrue(modes.canAdjustHearingAid)
            assertFalse(modes.copy(pending = HearingMode.HEARING_AID).canAdjustHearingAid)
            assertFalse(modes.copy(uncertain = HearingMode.HEARING_AID).canAdjustHearingAid)
            assertFalse(modes.withReport(control(0x2c, 1, 0)).canAdjustHearingAid)
            assertFalse(modes.withReport(control(0x33, 0)).canAdjustHearingAid)
        }
    }

    @Test fun lateReportsWinIndependentOfOrderAndRepeatedOldBytesAreStillFresh() {
        val sent = baseline().sent(true)
        val hearing = control(0x2c, 1, 1)
        val gate = control(0x33, 1)
        for ((first, second) in listOf(hearing to gate, gate to hearing)) {
            val partial = sent.withReport(first)
            assertEquals(true, partial.hearingAidRequested)
            assertTrue(partial.canAdjustHearingAid)
            assertNull(partial.hearingAidEnabled)
            val confirmed = partial.withReport(second)
            assertNull(confirmed.hearingAidRequested)
            assertEquals(true, confirmed.hearingAidEnabled)
            assertTrue(confirmed.clinicalReportsKnown)
        }
        val contrary = sent.withReport(control(0x2c, 1, 2))
        assertNull(contrary.hearingAidRequested)
        assertEquals(false, contrary.hearingAidSelected)
        assertFalse(contrary.clinicalReportsKnown)
        assertFalse(contrary.canAdjustHearingAid)
        assertFalse(contrary.canChange(HearingMode.HEARING_AID, true))
        assertTrue(contrary.withReport(control(0x33, 2)).canChange(HearingMode.HEARING_AID, true))
        assertNull(sent.withReport(gate.copyOf(8)).hearingAidSelected)
    }

    @Test fun activeMediaAssistKeepsItsOwnGateAndStillNeedsARealHearingReply() {
        val original = baseline().withReport(control(0x33, 1)).withReport(pme().also { it[10] = 1; it[11] = 1 })
        val sent = original.sent(true)
        assertEquals(true, sent.mediaAssistEnabled)
        assertEquals(true, sent.mediaAssistSelected)
        assertTrue(sent.canAdjustHearingAid)
        assertTrue(sent.sent(false).canAdjustHearingAid)
        assertFalse(sent.clinicalReportsKnown)
        assertNull(sent.hearingAidEnabled)
        assertEquals(listOf(0x2c), sent.togglePlan(HearingMode.HEARING_AID, false)!!.packets.map { it[6].toInt() })
        assertNull(sent.togglePlan(HearingMode.MEDIA_ASSIST, false))
        val confirmed = sent.withReport(control(0x2c, 1, 1))
        assertNull(confirmed.hearingAidRequested)
        assertEquals(true, confirmed.hearingAidEnabled)
    }

    @Test fun changedReportsConfirmWithoutRequiringUnchangedCurvesToBeReportedAgain() {
        val original = baseline()
        val plan = original.plan(HearingMode.HEARING_AID, true)!!
        val confirmed = original.withReport(control(0x33, 1)).withReport(control(0x2c, 1, 1))
        assertTrue(confirmed.confirms(plan))
        assertFalse(original.withReport(control(0x33, 1)).confirms(plan))
        assertFalse(original.confirms(plan))
    }

    @Test fun changedMediaReportIsRequiredAndItsCurvesAndEnrollmentArePreserved() {
        val original = baseline()
        val plan = original.plan(HearingMode.MEDIA_ASSIST, true)!!
        val media = plan.packets.single { it[4] == 0x53.toByte() }
        assertArrayEquals(pme().copyOfRange(12, 140), media.copyOfRange(12, 140))
        assertEquals(1.toByte(), media[9])
        assertFalse(original.withReport(control(0x33, 1)).confirms(plan))
        val early = original.withReport(control(0x33, 1)).withReport(media)
        assertTrue(early.confirms(plan))
        assertFalse(early.confirms(plan, pmeBefore = early.pmeRevision))
        assertTrue(early.withReport(media).confirms(plan, pmeBefore = early.pmeRevision))
        media[24] = (media[24].toInt() xor 1).toByte()
        assertFalse(original.withReport(control(0x33, 1)).withReport(media).confirms(plan))
    }
}
