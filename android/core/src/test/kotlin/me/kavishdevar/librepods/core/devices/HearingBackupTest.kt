/* SPDX-License-Identifier: GPL-3.0-or-later */
package me.kavishdevar.librepods.core.devices

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import me.kavishdevar.librepods.core.bluetooth.aacp.packet.AACPPacket
import me.kavishdevar.librepods.core.bluetooth.aacp.types.AudioSourceType
import me.kavishdevar.librepods.core.bluetooth.aacp.types.ControlCommandIdentifier.HEARING_AID_GENERIC
import me.kavishdevar.librepods.core.bluetooth.aacp.types.ControlCommandIdentifier.HPS_GAIN_SWIPE
import me.kavishdevar.librepods.core.bluetooth.aacp.types.ControlCommandIdentifier.OWNS_CONNECTION
import me.kavishdevar.librepods.core.bluetooth.aacp.types.MessageOpcode
import me.kavishdevar.librepods.core.bluetooth.aacp.withBudRole
import me.kavishdevar.librepods.core.bluetooth.att.ATTHandle
import me.kavishdevar.librepods.core.data.apple.BuddyState
import me.kavishdevar.librepods.core.devices.HearingChange.*
import me.kavishdevar.librepods.core.devices.HearingRestoreResult.*
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class HearingBackupTest {
    private val address = "02:00:00:00:00:31"
    private val info = AppleMetadata(model = AirPodsModel.AIRPODS_PRO_3, modelNumber = "A3063",
        serialNumber = "test-pair", leftSerialNumber = "test-left", rightSerialNumber = "test-right", version1 = "9B47")
    private val pair = requireNotNull(AppleState(controlSession = 1, liveFirmwareMetadata = info).hearingBackupPair(address))
    private fun flag(on: Boolean): Byte = if (on) 1 else 2
    private fun worn(left: ComponentStatus, right: ComponentStatus) = setOf(
        DeviceComponentState(DeviceComponent.LEFT, left), DeviceComponentState(DeviceComponent.RIGHT, right))

    // Distinct values for all eight thresholds per side and the independent adjustment words.
    private fun fitting(own: Float = .4f) = ByteBuffer.allocate(104).order(ByteOrder.LITTLE_ENDIAN).apply {
        put(byteArrayOf(2, 2, 0x60, 0))
        repeat(2) { side ->
            repeat(8) { putFloat(10f + side * 8 + it) }
            putFloat(.12f + side).putFloat(.35f - side).putFloat(1f).putFloat(.52f - .1f * side)
        }
        putFloat(own)
    }.array()

    private fun transparency(on: Boolean = false) = ByteBuffer.allocate(104).order(ByteOrder.LITTLE_ENDIAN)
        .putFloat(0, if (on) 1f else 0f).putFloat(4, -0.0f).putFloat(100, .75f).array()

    private fun state(
        active: Boolean = false, shared: Boolean = false, voice: Boolean = false, media: Boolean = false,
        curve: Float = 0f, enrollment: Byte = 0, gain: Byte = 1, support: ByteArray = byteArrayOf(1),
    ): AppleState {
        val pme = ByteBuffer.allocate(140).order(ByteOrder.LITTLE_ENDIAN).apply {
            put(byteArrayOf(4, 0, 4, 0, 0x53, 0, 0x84.toByte(), 0, 2, enrollment, flag(voice), flag(media)))
            if (curve != 0f) repeat(32) { putFloat(curve + .125f * it) }
        }.array()
        val modes = HearingModes()
            .withReport(byteArrayOf(4, 0, 4, 0, 9, 0, 0x2c, 1, flag(active), 0, 0))
            .withReport(byteArrayOf(4, 0, 4, 0, 9, 0, 0x33, flag(shared), 0, 0, 0))
            .withReport(pme)
        return AppleState(controlSession = 7, liveWearReport = true, liveFirmwareMetadata = info, hearingModes = modes,
            componentState = worn(ComponentStatus.OUT_OF_EAR, ComponentStatus.OUT_OF_EAR),
            liveControlReports = setOf(HPS_GAIN_SWIPE, HEARING_AID_GENERIC),
            controlStates = mapOf(HPS_GAIN_SWIPE to byteArrayOf(gain), HEARING_AID_GENERIC to support))
    }

    private fun capture(live: AppleState = state(), profile: ByteArray = fitting(), ct: ByteArray = transparency()) =
        requireNotNull(HearingBackup.capture(pair, live, profile, ct))

    @Test fun swapBetweenChecksRetiresBothBackupAndRestoreEvenIfTheOriginalPrimaryReturns() {
        fun role(value: Byte) = AACPPacket.createUnknownPacket(MessageOpcode.BUD_ROLE, byteArrayOf(value, 0, 0, 0))
        val first = state().withBudRole(role(1))
        val reading = HearingReading(capture(first), first.controlSession, Any(), HearingRoute(first))
        assertTrue(reading.route.matches(first.withBudRole(role(1))))
        assertTrue(reading.route.matches(first.copy(stemRouteGeneration = first.stemRouteGeneration + 1)))
        assertFalse(reading.route.matches(first.copy(stemOwnerGeneration = first.stemOwnerGeneration + 1)))
        val switching = first.withBudRole(null)
        assertFalse(switching.backupReady(false))
        assertFalse(switching.backupReady(true))
        assertFalse(reading.route.matches(switching))
        for (returned in listOf(switching.withBudRole(role(1)), first.withBudRole(role(2)).withBudRole(role(1)))) {
            assertEquals(first.budRoleRaw, returned.budRoleRaw)
            assertEquals(first.controlSession, returned.controlSession)
            assertEquals(first.stemOwnerGeneration, returned.stemOwnerGeneration)
            assertTrue(reading.profile.changesFrom(capture(returned)).isEmpty())
            assertFalse(reading.route.matches(returned))
            assertTrue(returned.backupReady(true))
            assertTrue(HearingRoute(returned).matches(returned))
        }
    }

    @Test fun reconnectUsesFreshIdentityAndReportsWithoutDependingOnPrimaryOrName() {
        val first = state()
        val second = first.copy(controlSession = 9, leftIsPrimary = false,
            liveFirmwareMetadata = info.copy(modelNumber = "A3064", name = "renamed"))
        assertEquals(pair, second.hearingBackupPair(address))
        val old = capture(first)
        val restored = requireNotNull(HearingBackup.decode(pair, old.encode()))
        assertTrue(restored.changesFrom(capture(second)).isEmpty())
        val refreshed = second.copy(hearingAidData = fitting(), transparencyData = transparency())
        assertTrue(restored.stillMatches(refreshed))
        assertFalse(restored.stillMatches(refreshed.copy(hearingAidData = fitting(.8f))))
        assertFalse(restored.stillMatches(refreshed.copy(controlSession = 0)))
        assertFalse(restored.stillMatches(refreshed.copy(hearingModes = HearingModes())))
        assertNull(first.copy(controlSession = 0).hearingBackupPair(address))
        assertNull(first.hearingBackupPair(""))
        assertNotEquals(pair, first.hearingBackupPair("02:00:00:00:00:32"))
        for (invalid in listOf(null, info.copy(model = AirPodsModel.UNKNOWN), info.copy(version1 = "9B48"),
            info.copy(leftSerialNumber = ""), info.copy(rightSerialNumber = "test-left"), info.copy(serialNumber = "a|b"))) {
            assertNull(second.copy(liveFirmwareMetadata = invalid).hearingBackupPair(address))
        }
        for (changed in listOf(info.copy(serialNumber = "other"), info.copy(leftSerialNumber = "other"),
            info.copy(rightSerialNumber = "other"))) {
            val replacement = requireNotNull(second.copy(liveFirmwareMetadata = changed).hearingBackupPair(address))
            assertNull(HearingBackup.decode(replacement, old.encode()))
        }
        val modes = second.hearingModes
        for (missing in listOf(modes.copy(hearingRevision = 0), modes.copy(assistRevision = 0),
            modes.copy(pmeRevision = 0), modes.copy(hearingReport = null), modes.copy(pmeReport = null))) {
            assertNull(HearingBackup.capture(pair, second.copy(hearingModes = missing), fitting(), transparency()))
        }
    }

    @Test fun staleReportsCannotKeepASavedComparisonCurrent() {
        val live = state().copy(hearingAidData = fitting(), transparencyData = transparency())
        val saved = capture(live)
        assertTrue(saved.stillMatches(live))
        val edit = live.accommodationsRequest
        for (invalid in listOf(
            live.copy(hearingRestoreUnconfirmed = true),
            live.copy(stemPrimarySwitching = true),
            live.copy(liveWearReport = false),
            live.copy(accommodationsRequest = edit.copy(pending = true)),
            live.copy(accommodationsRequest = edit.copy(requested = AccommodationsSelection(true, false, null))),
            live.copy(accommodationsRequest = edit.copy(result = AccommodationsResult.UNCONFIRMED)),
        )) {
            assertFalse(invalid.backupReady(false))
            assertFalse(saved.stillMatches(invalid))
            assertNull(HearingBackup.capture(pair, invalid, fitting(), transparency()))
        }
    }

    @Test fun caseChecksRequireBothBudsOutAndNeverGiveFittingAccessInCase() {
        for (left in ComponentStatus.entries) for (right in ComponentStatus.entries) {
            val live = state().copy(liveWearReport = true, componentState = worn(left, right))
            val allowed = setOf(ComponentStatus.IN_CASE, ComponentStatus.OUT_OF_EAR)
            assertEquals(left in allowed && right in allowed, live.backupReady(false, caseCheck = true))
            assertFalse(live.backupReady(true, caseCheck = true))
            assertFalse(live.copy(liveWearReport = false).backupReady(false, caseCheck = true))
            if (ComponentStatus.IN_CASE in listOf(left, right)) {
                assertFalse(live.backupReady(false))
                assertFalse(live.backupReady(true))
            }
        }
    }

    @Test fun oldWearAndIncompleteRestoreCannotAuthorizeAnotherWrite() {
        val original = state()
        val partial = original.copy(hearingRestoreUnconfirmed = true)
        assertFalse(partial.scopeAudioRoute(7).backupReady(true))
        val reconnect = partial.copy(controlSession = 9).scopeAudioRoute(7)
        assertFalse(reconnect.backupReady(true))
        assertFalse(original.scopeAudioRoute(null).backupReady(true))
        assertTrue(reconnect.copy(liveWearReport = true).backupReady(true))
    }

    @Test fun zeroSwipeReportRetiresConfirmationButKeepsThisSessionsSwitchVisible() {
        val id = HPS_GAIN_SWIPE
        val live = state().withControlReport(id, byteArrayOf(1))
        assertEquals(true, live.confirmedGainSwipe)
        assertTrue(capture(live).hasGainSwipe)
        for (bad in listOf(byteArrayOf(), byteArrayOf(3), byteArrayOf(0, 1), ByteArray(5))) {
            assertSame(live, live.withControlReport(id, bad))
        }

        val missing = live.withControlReport(id, byteArrayOf(0))
        assertEquals(true, missing.selectedGainSwipe)
        assertNull(missing.confirmedGainSwipe)
        assertFalse(id in missing.liveControlReports)
        assertFalse(capture(missing).hasGainSwipe)
        assertSame(missing, missing.withControlReport(id, ByteArray(4)))
        val reconnected = missing.copy(controlSession = 8).scopeAudioRoute(7)
        assertNull(reconnected.selectedGainSwipe)
        assertNull(reconnected.withControlReport(id, byteArrayOf(0)).selectedGainSwipe)

        val fresh = missing.withControlReport(id, byteArrayOf(2, 0, 0, 0))
        assertEquals(false, fresh.selectedGainSwipe)
        assertEquals(false, fresh.confirmedGainSwipe)
        assertEquals(2.toByte(), capture(fresh).gain)
        assertEquals(false, fresh.withControlReport(id, ByteArray(4)).selectedGainSwipe)
    }

    @Test fun zeroSwipeReportCannotConfirmOrOverrideASilentChoice() {
        val id = HPS_GAIN_SWIPE
        val original = state()
        val previous = original.controlStates[id]
        val pending = original.withControlRequest(id, byteArrayOf(2), previous)
        val missing = pending.withControlReport(id, ByteArray(4))
        assertEquals(false, missing.selectedGainSwipe)
        assertNull(missing.confirmedGainSwipe)
        assertNull(HearingBackup.capture(pair, missing, fitting(), transparency()))
        assertEquals(true, missing.withControlRequest(id, byteArrayOf(1), previous).selectedGainSwipe)
        assertEquals(true, missing.withControlReport(id, byteArrayOf(1)).confirmedGainSwipe)
        assertNull(missing.copy(controlSession = 8).scopeAudioRoute(7).selectedGainSwipe)
    }

    @Test fun silentSwipeChoiceSurvivesTransientControlExpiryButCannotEnterABackup() {
        val original = state()
        assertEquals(true, original.confirmedGainSwipe)
        assertNull(original.copy(controlSession = 0).confirmedGainSwipe)
        assertNull(original.copy(liveControlReports = emptySet()).confirmedGainSwipe)
        assertNull(original.copy(controlStates = mapOf(HPS_GAIN_SWIPE to byteArrayOf(1, 2))).confirmedGainSwipe)
        val previous = original.controlStates[HPS_GAIN_SWIPE]
        val pending = original.withControlRequest(HPS_GAIN_SWIPE, byteArrayOf(2), previous)
        assertNull(pending.confirmedGainSwipe)
        assertNull(pending.copy(controlStates = pending.controlStates + pending.requestedControls).confirmedGainSwipe)
        val expired = pending.copy(requestedControls = emptyMap())
        assertEquals(false, expired.selectedGainSwipe)
        val backOn = expired.withControlRequest(HPS_GAIN_SWIPE, byteArrayOf(1), previous)
        assertEquals(true, backOn.selectedGainSwipe)
        assertNull(backOn.confirmedGainSwipe)
        assertFalse(backOn.backupReady(true))
        assertNull(backOn.copy(controlSession = 8).scopeAudioRoute(7).selectedGainSwipe)
        assertNull(expired.confirmedGainSwipe)
        assertTrue(expired.gainSwipeUnconfirmed)
        assertFalse(expired.backupReady(true))
        assertNull(HearingBackup.capture(pair, expired, fitting(), transparency()))
        assertTrue(expired.withControlReport(HPS_GAIN_SWIPE, byteArrayOf(4)).gainSwipeUnconfirmed)
        val confirmed = expired.withControlReport(HPS_GAIN_SWIPE, byteArrayOf(2, 0, 0, 0))
        assertEquals(false, confirmed.selectedGainSwipe)
        assertEquals(false, confirmed.confirmedGainSwipe)
        assertTrue(confirmed.backupReady(true))
        assertEquals(setOf(GAIN_SWIPE), capture(original).changesFrom(capture(confirmed)))
        assertFalse(confirmed.withControlRequest(HPS_GAIN_SWIPE, byteArrayOf(2), previous).gainSwipeUnconfirmed)
        assertFalse(expired.copy(controlSession = 8).scopeAudioRoute(7).gainSwipeUnconfirmed)
    }

    @Test fun aSentBoostIsNeverAConfirmedFittingOrABackup() {
        val pending = state().copy(sentBoost = true)
        assertTrue(pending.awaitingHearingReports)
        assertFalse(pending.backupReady(false))
        assertNull(HearingBackup.capture(pair, pending, fitting(), transparency()))
        assertFalse(pending.copy(controlSession = 8).scopeAudioRoute(7).boostUnconfirmed)
    }

    @Test fun silentHearingSwitchKeepsBackupWaitingUntilBothReportsArrive() {
        val initial = state()
        val sent = initial.hearingModes.withRequestState(null, null, hearingAidRequested = true)
        val target = state(active = true, shared = true).hearingModes
        val gate = sent.withReport(requireNotNull(target.assistReport))
        for (modes in listOf(sent, gate)) {
            val waiting = initial.copy(hearingModes = modes)
            assertTrue(waiting.awaitingHearingReports)
            assertFalse(waiting.backupReady(false))
        }
        val reported = initial.copy(hearingModes = gate.withReport(requireNotNull(target.hearingReport)))
        assertFalse(reported.awaitingHearingReports)
        assertTrue(reported.backupReady(false))
    }

    @Test fun changingSourcesNeedsNewCurvesAlongsideTheNewFlag() {
        val old = state(curve = .5f).hearingModes
        val target = state(shared = true).hearingModes
        val command = requireNotNull(target.assistReport)
        val atSend = old.withReport(requireNotNull(old.pmeReport))
        val gateOnly = atSend.withReport(command)
        assertFalse(gateOnly.confirmsBackupSource(atSend, command))
        val both = gateOnly.withReport(requireNotNull(target.pmeReport))
        assertTrue(both.confirmsBackupSource(atSend, command))
        assertFalse(both.confirmsBackupSource(atSend, requireNotNull(old.assistReport)))
    }

    @Test fun curveOnlyRestoreWaitsForTheWholeReportWithOriginalEnrollment() {
        val before = capture(state(voice = true, curve = 1f))
        val target = capture(state(voice = true, curve = 2f))
        val command = replay(target, before, target).single().bytes
        val modes = before.modes
        val repeated = modes.withReport(before.pme)
        assertFalse(repeated.confirmsBackupDestinations(modes, command))
        assertFalse(repeated.withReport(command).confirmsBackupDestinations(modes, command))
        assertTrue(repeated.withReport(target.pme).confirmsBackupDestinations(modes, command))
    }

    @Test fun readAllowsWearButRestoreRequiresBothOutAndUncontestedIdleControl() {
        val base = state()
        for (left in ComponentStatus.entries) for (right in ComponentStatus.entries) {
            val live = base.copy(componentState = worn(left, right))
            val readable = setOf(ComponentStatus.IN_EAR, ComponentStatus.OUT_OF_EAR)
            assertEquals(left in readable && right in readable, live.backupReady(false))
            assertEquals(left == ComponentStatus.OUT_OF_EAR && right == ComponentStatus.OUT_OF_EAR, live.backupReady(true))
        }
        val request = base.accommodationsRequest
        for (invalid in listOf(base.copy(componentState = emptySet()),
            base.copy(componentState = base.componentState + DeviceComponentState(DeviceComponent.LEFT, ComponentStatus.IN_EAR)),
            base.copy(owns = false, liveControlReports = setOf(OWNS_CONNECTION)),
            base.copy(audioSource = base.audioSource.copy(type = AudioSourceType.CALL)),
            base.copy(audioSource = base.audioSource.copy(type = AudioSourceType.MEDIA), remoteMediaSender = base.audioSource.mac),
            base.copy(hearingModes = base.hearingModes.copy(pending = HearingMode.MEDIA_ASSIST)),
            base.copy(hearingModes = base.hearingModes.copy(uncertain = HearingMode.HEARING_AID)),
            base.copy(accommodationsRequest = request.copy(pending = true)),
            base.copy(accommodationsRequest = request.copy(requested = AccommodationsSelection(true, false, null))),
            base.copy(accommodationsRequest = request.copy(result = AccommodationsResult.UNCONFIRMED)),
            base.copy(hrmState = BuddyState.WAITING), base.copy(headTrackingState = BuddyState.ACTIVE))) {
            assertFalse(invalid.backupReady(false))
            assertFalse(invalid.backupReady(true))
        }
    }

    @Test fun allRecordsAreCopiedAndOptionalReportsCannotComeFromCache() {
        val live = state(voice = true, curve = -4f, support = byteArrayOf(1, 0, 2))
        val profile = fitting()
        val ct = transparency()
        val saved = capture(live, profile, ct)
        val wire = saved.encode()
        profile.fill(0)
        ct.fill(0)
        live.hearingModes.pmeReport!!.fill(0)
        live.controlStates.getValue(HEARING_AID_GENERIC).fill(0)
        val decoded = requireNotNull(HearingBackup.decode(pair, wire))
        assertArrayEquals(wire, saved.encode())
        assertArrayEquals(wire, decoded.encode())
        assertArrayEquals(fitting(), decoded.fitting)
        assertArrayEquals(transparency(), decoded.transparency)
        assertArrayEquals(byteArrayOf(1, 0, 2, 0), decoded.support)
        val cached = capture(state().copy(liveControlReports = emptySet()))
        assertFalse(cached.hasGainSwipe)
        assertFalse(cached.hasSupport)
        assertNotNull(HearingBackup.decode(pair, cached.encode()))
        for (id in listOf(HEARING_AID_GENERIC, HPS_GAIN_SWIPE)) {
            val queued = state().copy(requestedControls = mapOf(id to byteArrayOf(2)))
            assertNull(HearingBackup.capture(pair, queued, fitting(), transparency()))
        }
    }

    @Test fun signedFittingsRoundTripAcrossReconnectAndRestoreWithoutChangingOtherFields() {
        val signed = fitting().also {
            ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN)
                .putFloat(4, -10f).putFloat(32, -5f).putFloat(52, -.5f).putFloat(80, 90f)
        }
        val disk = capture(profile = signed).encode()
        val saved = requireNotNull(HearingBackup.decode(pair, disk))
        assertTrue(saved.fittingWritable)
        assertArrayEquals(signed, saved.fitting)
        assertArrayEquals(disk, saved.encode())
        val reconnected = state().copy(controlSession = 10, leftIsPrimary = false,
            hearingAidData = signed.copyOf().apply { this[2] = 0x64 }, transparencyData = transparency())
        assertTrue(saved.stillMatches(reconnected))
        val zeroed = signed.copyOf().also {
            ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putFloat(4, 0f).putFloat(32, 0f).putFloat(52, 0f)
        }
        val edited = capture(profile = zeroed)
        assertEquals(setOf(FITTING), saved.changesFrom(edited))
        assertFalse(saved.stillMatches(reconnected.copy(hearingAidData = zeroed)))
        val restore = replay(saved, edited, capture(reconnected, reconnected.hearingAidData)).single()
        assertEquals(ATTHandle.HEARING_AID, restore.handle)
        assertArrayEquals(reconnected.hearingAidData, restore.bytes)
        assertArrayEquals(zeroed.copyOf().apply { this[2] = 0x64 }, replay(edited, saved, edited).single().bytes)
        val otherControl = capture(state(gain = 2), signed)
        assertEquals(setOf(GAIN_SWIPE), saved.changesFrom(otherControl))
        assertEquals(GAIN_SWIPE, replay(saved, otherControl, saved).single().field)
        assertArrayEquals(disk, saved.encode())
    }

    @Test fun malformedOrUnfittedRecordsAreNeverRestoreCandidates() {
        val wire = capture().encode()
        assertNull(HearingBackup.decode(pair, wire.copyOf(wire.size - 1)))
        assertNull(HearingBackup.decode(pair, wire + byteArrayOf(0)))
        val version = wire.copyOf().also { it[0] = 0 }
        assertNull(HearingBackup.decode(pair, version))
        for (bytes in listOf(fitting().copyOf(100), fitting(Float.NaN), fitting().also { it[1] = 0 },
            fitting().also { it[2] = 0x61 }, fitting().also { it.fill(0, 92, 96) })) {
            assertNull(HearingBackup.capture(pair, state(), bytes, transparency()))
        }
        assertNull(HearingBackup.capture(pair, state(), fitting(), transparency().copyOf(100)))
        assertNull(HearingBackup.capture(pair, state(gain = 3), fitting(), transparency()))
        assertNull(HearingBackup.capture(pair, state(support = ByteArray(5)), fitting(), transparency()))
        val corrupt = wire.copyOf().also { it.fill(0, 33 + 44, 33 + 48) }
        assertNull(HearingBackup.decode(pair, corrupt))
        for (value in listOf(Math.nextDown(-10f), Math.nextUp(90f), Float.NaN)) {
            val invalid = wire.copyOf()
            ByteBuffer.wrap(invalid).order(ByteOrder.LITTLE_ENDIAN).putFloat(33 + 52, value)
            assertNull(HearingBackup.decode(pair, invalid))
        }
    }

    private fun replay(saved: HearingBackup, vararg reads: HearingBackup?): List<HearingRestore.Step> {
        val steps = mutableListOf<HearingRestore.Step>()
        val queue = reads.iterator()
        val result = runBlocking {
            HearingRestore(saved, requireNotNull(reads.first())).run({ queue.next() }) { before, step, markAttempt ->
                assertSame(reads[steps.size], before)
                if (step.handle == null) markAttempt()
                steps.add(step)
                true
            }
        }
        assertEquals(RESTORED, result)
        assertFalse(queue.hasNext())
        assertEquals(reads.size - 1, steps.size)
        return steps
    }

    @Test fun importedAudiogramChangesOnlySignedThresholdsAndRestoresInOneWrite() {
        val data = fitting().also { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putFloat(40, -0f) }
        val live = state(active = true, shared = true, voice = true, media = true, gain = 2)
        val original = capture(live, data)
        val disk = original.encode()
        val saved = requireNotNull(HearingBackup.decode(pair, disk))
        val left = floatArrayOf(-10f, -7.5f, -3f, 0f, .5f, 2f, 6f, 9f)
        val right = floatArrayOf(90f, 80f, 65f, 56.75f, 42f, 36f, 21f, 13f)
        val reading = HearingReading(original, 7, Any(), HearingRoute(live))
        val target = requireNotNull(reading.audiogramTarget(saved, left, right))
        val expected = data.copyOf()
        val words = ByteBuffer.wrap(expected).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0..7) {
            words.putFloat(4 + i * 4, left[i])
            words.putFloat(52 + i * 4, right[i])
        }
        left.fill(0f)
        right.fill(Float.NaN)
        assertArrayEquals(capture(live, expected).encode(), target.encode())
        assertEquals(setOf(FITTING), target.changesFrom(saved))
        val write = replay(target, original, capture(live, expected)).single()
        assertEquals(ATTHandle.HEARING_AID, write.handle)
        assertArrayEquals(expected.copyOf().apply { this[2] = 0x64 }, write.bytes)
        assertTrue(target.matchesFitting(write.bytes))
        assertFalse(saved.matchesFitting(write.bytes))
        val reconnected = capture(live.copy(controlSession = 11), write.bytes)
        val restore = replay(saved, reconnected, original).single()
        assertEquals(ATTHandle.HEARING_AID, restore.handle)
        assertArrayEquals(data.copyOf().apply { this[2] = 0x64 }, restore.bytes)
        assertArrayEquals(disk, saved.encode())
        assertArrayEquals(disk, original.encode())
    }

    @Test fun invalidUnchangedOrUnreviewedAudiogramsHaveNoTarget() {
        val original = capture()
        val unknown = state().hearingModes.withReport(byteArrayOf(4, 0, 4, 0, 9, 0, 0x2c, 1, 0, 0, 0))
        val unenrolled = unknown.withReport(byteArrayOf(4, 0, 4, 0, 9, 0, 0x2c, 2, 0, 0, 0))
        for (modes in listOf(unknown, unenrolled)) {
            assertNull(HearingBackup.capture(pair, state().copy(hearingModes = modes), fitting(), transparency()))
        }
        val left = FloatArray(8) { 10f + it }
        val right = FloatArray(8) { 18f + it }
        assertNull(original.withAudiogram(left, right))
        val zero = capture(profile = fitting().also { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putFloat(4, -0f) })
        assertNull(zero.withAudiogram(left.copyOf().apply { this[0] = 0f }, right))
        for (bad in listOf(FloatArray(7), FloatArray(9), FloatArray(8) { Float.NaN },
            FloatArray(8) { Float.POSITIVE_INFINITY }, FloatArray(8) { Math.nextDown(-10f) },
            FloatArray(8) { Math.nextUp(90f) })) {
            assertNull(original.withAudiogram(bad, right))
            assertNull(original.withAudiogram(left, bad))
        }
        val reading = HearingReading(original, 7, Any(), HearingRoute(state()))
        val other = requireNotNull(HearingBackup.capture("fd".repeat(32), state(), fitting(), transparency()))
        for (old in listOf(other, capture(profile = fitting(.9f)), capture(state(gain = 2)),
            capture(state(support = byteArrayOf(2))), capture(state(curve = 1f)))) {
            assertNull(reading.audiogramTarget(old, right, left))
        }
        assertNull(capture(state(shared = true), ct = transparency(true)).withAudiogram(right, left))
    }

    @Test fun anImportReplacesTheUndoSnapshotOnlyAfterAnEligibleFreshRead() = runBlocking {
        val reviewed = capture()
        var backups = 0
        val transaction = HearingRestore(reviewed) {
            backups++
            null // The rollback file could not be verified.
        }
        for (blocked in listOf(null, capture(state(gain = 2)), capture(profile = fitting(.6f)))) {
            assertEquals(RECHECK, transaction.run({ blocked }) { _, _, _ -> error("stale review") })
        }
        assertEquals(0, backups)
        var attempted = false
        assertEquals(RECHECK, transaction.run({ reviewed }, { attempted = true }) { _, _, _ -> error("no backup") })
        assertEquals(1, backups)
        assertFalse(attempted)
    }

    @Test fun changedBeforeOrAfterImportNeverRetriesOrWritesOtherSettings() = runBlocking {
        val original = capture()
        val target = requireNotNull(original.withAudiogram(FloatArray(8) { -5f }, FloatArray(8) { 2f }))
        val changed = capture(state(gain = 2))
        val transaction = HearingRestore(target, original)
        assertEquals(RECHECK, transaction.run({ changed }) { _, _, _ -> throw AssertionError("stale review") })
        for (after in listOf(null, original, capture(state(gain = 2), target.fitting),
            capture(profile = target.fitting.copyOf().also { it[52] = 1 }))) {
            var writes = 0
            val result = transaction.run({ if (writes == 0) original else after }) { _, step, _ ->
                assertEquals(ATTHandle.HEARING_AID, step.handle)
                writes++
                true
            }
            assertEquals(PARTIAL, result)
            assertEquals(1, writes)
        }
    }

    @Test fun wholeAudiogramIsOneWriteEachWayAndPreservesTheOriginal() {
        val data = fitting()
        val numbers = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        numbers.putFloat(4, 0f).putFloat(8, .25f).putFloat(12, 1f).putFloat(52, 90f)
            .putFloat(16, -10f).putFloat(80, -.5f)
        val original = capture(profile = data)
        val disk = original.encode()
        val temporary = requireNotNull(original.trialTarget(original, true))
        val after = ByteBuffer.wrap(temporary.fitting).order(ByteOrder.LITTLE_ENDIAN)
        for (start in listOf(4, 52)) for (i in 0..7) {
            val n = start + i * 4
            assertEquals(1f, kotlin.math.abs(after.getFloat(n) - numbers.getFloat(n)), .00001f)
        }
        for (i in data.indices) if (i !in 4..35 && i !in 52..83) assertEquals(data[i], temporary.fitting[i])
        assertEquals(setOf(FITTING), original.changesFrom(temporary))
        assertEquals(ATTHandle.HEARING_AID, replay(temporary, original, temporary).single().handle)
        val reopened = requireNotNull(HearingBackup.decode(pair, disk))
        val newReading = capture(state().copy(controlSession = 10, leftIsPrimary = false),
            temporary.fitting.copyOf().apply { this[2] = 0x64 })
        val back = requireNotNull(reopened.trialTarget(newReading, false))
        assertEquals(ATTHandle.HEARING_AID, replay(back, newReading, original).single().handle)
        assertArrayEquals(disk, back.encode())
        assertArrayEquals(disk, original.encode())
    }

    @Test fun neverRestoreOverUnexpectedThresholdsOrOtherChangesDuringATrial() {
        val original = capture()
        val temporary = requireNotNull(original.temporaryAudiogram())
        assertNull(original.trialTarget(original, false))
        assertNull(original.trialTarget(temporary, true))
        for (i in listOf(4, 35, 36, 52, 83, 88, 100)) {
            val other = temporary.fitting.copyOf()
            other[i] = (other[i].toInt() xor 1).toByte()
            val changed = HearingBackup.capture(pair, state(), other, transparency()) ?: continue
            assertNull(original.trialTarget(changed, false))
        }
        assertNull(original.trialTarget(capture(state(gain = 2), temporary.fitting), false))
        assertNull(original.trialTarget(capture(state(gain = 2)), true))
    }

    @Test fun onlyCountMayNormalizeAndWriteChangesJustTheFitting() {
        val saved = capture()
        val write = fitting().also { it[2] = 0x64 }
        val fresh = capture(profile = write)
        assertTrue(saved.changesFrom(fresh).isEmpty())
        assertFalse(saved.restorableFrom(fresh))
        for (i in write.indices) {
            val altered = write.copyOf().also { it[i] = (it[i].toInt() xor 1).toByte() }
            assertFalse("different byte $i", HearingBackup.sameFitting(saved.fitting, altered))
        }
        val edited = capture(profile = fitting(.6f))
        assertTrue(saved.onlyOwnVoiceChangedInFitting(edited))
        val changedThreshold = fitting(.6f).also { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putFloat(4, 17f) }
        assertFalse(saved.onlyOwnVoiceChangedInFitting(capture(profile = changedThreshold)))
        val step = replay(saved, edited, fresh).single()
        assertEquals(FITTING, step.field)
        assertEquals(ATTHandle.HEARING_AID, step.handle)
        assertArrayEquals(write, step.bytes)
        assertArrayEquals(fitting(), saved.fitting)
    }

    @Test fun legacyPreservesSplitDestinationsAndReportsEnrollmentZeroButSendsTwo() {
        for (voice in listOf(false, true)) {
            val saved = capture(state(voice = voice, media = !voice, curve = 2f))
            val current = capture(state(voice = !voice, media = voice, curve = 1f))
            assertEquals(false, saved.modes.mediaAssistEnabled)
            assertEquals(setOf(DESTINATIONS, CURVES), saved.changesFrom(current))
            val step = replay(saved, current, saved).single()
            assertEquals(DESTINATIONS, step.field)
            assertArrayEquals(saved.pme.copyOf().apply { this[9] = 2 }, step.bytes)
            assertEquals(0, saved.pme[9].toInt())
            val onlyCurve = capture(state(voice = voice, media = !voice, curve = 1f))
            assertArrayEquals(step.bytes, replay(saved, onlyCurve, saved).single().bytes)
        }
    }

    @Test fun clinicalSourceHidesLegacyCurvesBeforeEditingOnlyTheDestinationFlags() {
        val legacy = capture(state(voice = true, curve = -6f))
        val masked = capture(state(shared = true, voice = true))
        val target = capture(state(shared = true, media = true))
        val steps = replay(target, legacy, masked, target)
        assertEquals(listOf(SOURCE, DESTINATIONS), steps.map { it.field })
        assertArrayEquals(target.source, steps.first().bytes)
        assertArrayEquals(masked.pme.copyOf().apply { this[10] = 2; this[11] = 1 }, steps.last().bytes)
        // The inverse transition reveals the old curves with no need for a legacy write.
        assertArrayEquals(legacy.source, replay(legacy, masked, legacy).single().bytes)
    }

    @Test fun neverOverwriteJustRevealedCurvesWithoutReview() = runBlocking {
        val saved = capture()
        val masked = capture(state(shared = true))
        val reads = listOf(masked, capture(state(curve = 1f))).iterator()
        val sent = mutableListOf<HearingChange>()
        assertEquals(PARTIAL, HearingRestore(saved, masked).run({ reads.next() }) { _, step, markAttempt ->
            markAttempt()
            sent.add(step.field)
            true
        })
        assertEquals(listOf(SOURCE), sent)
    }

    @Test fun stopConflictingProcessorFirstAndGainSwipeLast() {
        val before = capture(state(gain = 2), fitting(.5f), transparency(true))
        val off = capture(state(gain = 2), fitting(.5f))
        val fitted = capture(state(gain = 2))
        val gate = capture(state(shared = true, gain = 2))
        val active = capture(state(shared = true, active = true, gain = 2))
        val target = capture(state(shared = true, active = true))
        val steps = replay(target, before, off, fitted, gate, active, target)
        assertEquals(listOf(TRANSPARENCY, FITTING, SOURCE, ACTIVATION, GAIN_SWIPE), steps.map { it.field })
        assertEquals(ATTHandle.TRANSPARENCY, steps.first().handle)
        assertArrayEquals(off.transparency, steps.first().bytes)
        assertArrayEquals(target.hearing, steps[3].bytes)
        assertArrayEquals(byteArrayOf(4, 0, 4, 0, 9, 0, 0x2f, 1, 0, 0, 0), steps.last().bytes)
        val custom = capture(state(gain = 2), ct = transparency(true))
        assertEquals(listOf(ACTIVATION, SOURCE, TRANSPARENCY),
            replay(custom, active, gate, fitted, custom).map { it.field })
    }

    @Test fun noOpUnsafeOrChangedSinceReviewNeverIssueAWireCommand() = runBlocking {
        val saved = capture()
        val edited = capture(profile = fitting(.7f))
        val noGain = capture(state().copy(liveControlReports = setOf(HEARING_AID_GENERIC)))
        val masked = capture(state(shared = true, voice = true))
        val unusual = capture(state(shared = true, voice = true, curve = 3f))
        val other = requireNotNull(HearingBackup.capture("fd".repeat(32), state(), fitting(), transparency()))
        for ((target, live) in listOf(saved to saved, saved to other, saved to noGain, noGain to saved,
            saved to capture(state(support = byteArrayOf(2))), saved to capture(state(enrollment = 2)),
            capture(state(enrollment = 1, curve = 2f)) to capture(state(enrollment = 1)),
            unusual to masked, masked to unusual)) {
            assertFalse(target.restorableFrom(live))
            assertEquals(RECHECK, HearingRestore(target, live).run({ live }) { _, _, _ -> throw AssertionError("unexpected write") })
        }
        for (changed in listOf(null, saved, capture(state(gain = 2), fitting(.7f)))) {
            assertEquals(RECHECK, HearingRestore(saved, edited).run({ changed }) { _, _, _ -> throw AssertionError("unreviewed") })
        }
    }

    @Test fun blockedAacpRestoreOnlyRequiresRecheckBeforeTheFirstAdmittedWrite() = runBlocking {
        val saved = capture()
        val gate = capture(state(shared = true))
        val active = capture(state(shared = true, active = true))
        val restore = HearingRestore(saved, active)
        var attempted = false
        assertEquals(RECHECK, restore.run({ active }, { attempted = true }) { _, step, _ ->
            assertEquals(ACTIVATION, step.field)
            false // The route changed before socket admission.
        })
        assertFalse(attempted)
        assertEquals(PARTIAL, restore.run({ active }, { attempted = true }) { _, _, markAttempt ->
            markAttempt()
            false // The socket failed after admission.
        })
        assertTrue(attempted)
        val reads = listOf(active, gate).iterator()
        assertEquals(PARTIAL, restore.run({ reads.next() }) { _, step, markAttempt ->
            if (step.field == ACTIVATION) { markAttempt(); true } else false
        })
    }

    @Test fun lostOwnerIgnoredWriteOrUnexpectedControlChangeStopsWithoutRetry() = runBlocking {
        val original = capture(profile = fitting(.8f))
        val saved = capture(state(gain = 2))
        for (after in listOf(null, original, capture(profile = fitting(.9f)), saved, capture(state(support = byteArrayOf(2))))) {
            var sends = 0
            val result = HearingRestore(saved, original).run({ if (sends == 0) original else after }) { _, step, _ ->
                assertEquals(FITTING, step.field)
                sends++
                true
            }
            assertEquals(PARTIAL, result)
            assertEquals(1, sends)
        }
        val restore = HearingRestore(saved, original)
        assertEquals(RECHECK, restore.run({ throw java.io.IOException() }) { _, _, _ -> false })
        assertEquals(PARTIAL, restore.run({ original }) { _, _, _ -> false })
        assertEquals(PARTIAL, restore.run({ original }) { _, _, _ -> throw java.io.IOException() })
        try {
            restore.run({ original }) { _, _, _ -> throw CancellationException() }
            fail("Cancellation must escape the restore coordinator")
        } catch (_: CancellationException) {
            // Cancellation releases the outer session lock.
        }
    }
}
