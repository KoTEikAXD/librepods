package me.kavishdevar.librepods.bluetooth

import android.Manifest
import android.app.Application
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.flow.MutableStateFlow
import me.kavishdevar.librepods.core.bluetooth.aacp.AACPManager
import me.kavishdevar.librepods.core.bluetooth.aacp.types.AppleEvent
import me.kavishdevar.librepods.core.bluetooth.aacp.types.ControlCommandIdentifier.HPS_GAIN_SWIPE
import me.kavishdevar.librepods.core.bluetooth.att.ATTHandle
import me.kavishdevar.librepods.core.bluetooth.att.ATTManager
import me.kavishdevar.librepods.core.data.StemAction
import me.kavishdevar.librepods.core.data.StemPressBud
import me.kavishdevar.librepods.core.data.StemPressType
import me.kavishdevar.librepods.core.devices.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.*
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37], application = Application::class, shadows = [HearingModeSocketShadow::class])
class AacpAttWritesTest {
    @Test fun fittingConfirmsOnlyActualReadbackAndWaitsWithoutRepeatingTheWrite() = runBlocking<Unit> {
        val baseline = hearingRecord().put(4, -10f).put(80, -2.5f)
        withFixture(hearing = baseline.copyOf()) { device, att, socket ->
            val requested = baseline.copyOf().put(40, 0.75f).also { it[2] = 0x64 }
            val confirmed = requested.copyOf().also { it[2] = 0x60 }
            val prepared = requireNotNull(device.aacp.prepareControlSessionRefresh())
            att.readReturns(ATTHandle.HEARING_AID, baseline, baseline, confirmed)
            att.onWrite(ATTHandle.HEARING_AID) {
                assertArrayEquals("Sending is not confirmation", baseline, device.state.value.hearingAidData)
                assertFalse(device.aacp.requestMicrophoneStream(socket))
                assertNull(device.aacp.prepareControlSessionRefresh())
                assertFalse(device.aacp.refreshControlSession(prepared) { true })
                true
            }
            assertTrue(device.writeATTCharacteristic(ATTHandle.HEARING_AID, requested, baseline))
            assertArrayEquals(confirmed, device.state.value.hearingAidData)
            assertEquals(1, att.writeCount(ATTHandle.HEARING_AID))
            assertEquals(3, att.readCount(ATTHandle.HEARING_AID))
            assertNotNull(device.aacp.prepareControlSessionRefresh())
        }
    }

    @Test fun silentAmplificationSwipeCanBeReversedAndAFreshReportWins() = runBlocking<Unit> {
        withFixture { device, _, socket ->
            val id = HPS_GAIN_SWIPE.value
            fun packet(enabled: Boolean) = byteArrayOf(4, 0, 4, 0, 9, 0, id, if (enabled) 1 else 2, 0, 0, 0)
            val output = Shadow.extract<HearingModeSocketShadow>(socket).output
            assertNull(device.state.value.selectedGainSwipe)
            assertFalse(device.aacp.sendControlCommand(id, true))
            device.aacp.processPacket(packet(false), socket)
            assertEquals(false, device.state.value.confirmedGainSwipe)
            assertFalse(device.aacp.sendControlCommand(id, byteArrayOf(3)))
            assertFalse(device.aacp.sendControlCommand(id, byteArrayOf(1, 1)))
            val stale = Shadow.newInstanceOf(BluetoothSocket::class.java).apply { connect() }
            try {
                assertFalse(device.aacp.sendControlCommand(id, byteArrayOf(1), expectedSocket = stale))
            } finally { stale.close() }
            assertTrue(output.packets.isEmpty())
            for (enabled in listOf(true, false)) {
                assertTrue(device.aacp.sendControlCommand(id, enabled))
                assertArrayEquals(packet(enabled), output.packets.last())
                assertEquals(enabled, device.state.value.selectedGainSwipe)
                assertNull(device.state.value.confirmedGainSwipe)
                assertTrue(device.state.value.gainSwipeUnconfirmed)
            }
            assertEquals(2, output.packets.size)
            device.aacp.processPacket(packet(true), socket)
            assertEquals(true, device.state.value.selectedGainSwipe)
            assertEquals(true, device.state.value.confirmedGainSwipe)
            assertFalse(device.state.value.gainSwipeUnconfirmed)
        }
    }

    @Test fun silentHearingSwitchAllowsVerifiedAdjustmentsOnlyOnItsOwnConnection() = runBlocking<Unit> {
        val handle = ATTHandle.HEARING_AID
        val profile = hearingRecord().put(4, -10f).put(80, -2.5f)
        withFixture(hearing = profile.copyOf()) { device, att, socket ->
            val shadow = Shadow.extract<HearingModeSocketShadow>(socket)
            val session = device.state.value.controlSession
            att.readReturns(ATTHandle.TRANSPARENCY, byteArrayOf(2, 0, 0, 0))
            var baseline = profile
            for (enabled in listOf(true, false)) {
                att.readReturns(handle, baseline)
                assertTrue(device.setHearingAidEnabled(enabled, socket, session))
                assertEquals(enabled, device.state.value.hearingModes.hearingAidRequested)
                assertFalse(device.state.value.hearingModes.clinicalReportsKnown)
                val requested = baseline.copyOf().put(40, if (enabled) .75f else -.25f).also { it[2] = 0x64 }
                val confirmed = requested.copyOf().also { it[2] = 0x60 }
                val writes = att.writeCount(handle)
                val reads = att.readCount(handle)
                assertFalse(device.writeATTCharacteristic(handle, requested, baseline, socket, session + 1))
                // Even one threshold hidden in an otherwise valid adjustment must block the whole write.
                for (offset in listOf(4, 32, 52, 80)) {
                    val mixed = requested.copyOf().put(offset, 3f)
                    assertFalse(device.writeATTCharacteristic(handle, mixed, baseline, socket, session))
                }
                assertEquals(writes, att.writeCount(handle))
                assertEquals(reads, att.readCount(handle))
                att.readReturns(handle, baseline, baseline, confirmed)
                att.onWrite(handle) {
                    assertArrayEquals(baseline, device.state.value.hearingAidData)
                    true
                }
                assertTrue(device.writeATTCharacteristic(handle, requested, baseline, socket, session))
                assertEquals(writes + 1, att.writeCount(handle))
                assertEquals(reads + 3, att.readCount(handle))
                assertArrayEquals(confirmed, device.state.value.hearingAidData)
                assertEquals(enabled, device.state.value.hearingModes.hearingAidRequested)
                assertNull(device.state.value.hearingModes.hearingAidEnabled)
                baseline = confirmed
            }
            assertEquals(0, shadow.closes)
            assertEquals(listOf(0x33, 0x2c, 0x0d, 0x33, 0x2c), shadow.output.packets.map { it[6].toInt() })
        }
    }

    @Test fun silentHearingSwitchDoesNotExcuseAStaleFittingOrMissingReadback() = runBlocking<Unit> {
        val handle = ATTHandle.HEARING_AID
        for (stale in listOf(true, false)) withFixture { device, att, socket ->
            val baseline = hearingRecord()
            val session = device.state.value.controlSession
            att.readReturns(handle, baseline)
            att.readReturns(ATTHandle.TRANSPARENCY, byteArrayOf(2, 0, 0, 0))
            assertTrue(device.setHearingAidEnabled(true, socket, session))
            assertEquals(true, device.state.value.hearingModes.hearingAidRequested)
            val requested = baseline.copyOf().put(100, .75f).also { it[2] = 0x64 }
            val changed = baseline.copyOf().put(52, -5f)
            att.readReturns(handle, if (stale) changed else baseline, null)
            att.onWrite(handle) { true }
            assertFalse(device.writeATTCharacteristic(handle, requested, baseline, socket, session))
            assertEquals(if (stale) 0 else 1, att.writeCount(handle))
            assertArrayEquals(if (stale) changed else byteArrayOf(), device.state.value.hearingAidData)
        }
    }

    @Test fun adjustmentSurvivesOnlyTheKnownHeaderSizeChangeWhileQueued() = runBlocking<Unit> {
        val handle = ATTHandle.HEARING_AID
        val baseline = hearingRecord().put(4, -5f)
        val fresh = baseline.copyOf().apply { this[2] = 0x64 }
        val requested = fresh.copyOf().put(100, .25f)
        withFixture(hearing = fresh) { device, att, _ ->
            att.readReturns(handle, fresh, requested)
            att.onWrite(handle) { true }
            assertFalse(device.writeATTCharacteristic(handle, requested, baseline.copyOf().put(4, -4f)))
            assertEquals(0, att.readCount(handle))
            assertTrue(device.writeATTCharacteristic(handle, requested, baseline))
            assertEquals(1, att.writeCount(handle))
            assertArrayEquals(requested, device.state.value.hearingAidData)
        }
    }

    @Test fun conflictingBoostFlagsNeverQualifyForASilentToggle() = runBlocking<Unit> {
        val handle = ATTHandle.HEARING_AID
        val split = hearingRecord().put(44, 1f)
        val off = hearingRecord().apply { this[2] = 0x64 }
        for (echo in listOf(false, true)) withFixture(hearing = split) { device, att, _ ->
            att.readReturns(handle, split, if (echo) off else split)
            att.onWrite(handle) { true }
            assertEquals(echo, device.writeATTCharacteristic(handle, off, split))
            assertEquals(1, att.writeCount(handle))
            assertFalse(device.state.value.boostUnconfirmed)
            assertArrayEquals(if (echo) off else byteArrayOf(), device.state.value.hearingAidData)
        }
    }

    @Test fun silentBoostCanBeReversedEvenWhenBothRealFlagsStillReadOff() = runBlocking<Unit> {
        val handle = ATTHandle.HEARING_AID
        val off = hearingRecord().put(4, -7f).put(80, 14f).put(100, .25f)
        val on = off.copyOf().put(44, 1f).put(92, 1f).also { it[2] = 0x64 }
        withFixture(hearing = off) { device, att, socket ->
            val session = device.state.value.controlSession
            att.readReturns(handle, off)
            att.onWrite(handle) { true }
            assertTrue(device.writeATTCharacteristic(handle, on, off, socket, session))
            val pending = device.state.value
            assertTrue(pending.boostUnconfirmed)
            assertArrayEquals(off, pending.hearingAidData)
            assertArrayEquals(on.copyOf().also { it[2] = 0x60 }, pending.hearingEditorData)
            val reverse = off.copyOf().also { it[2] = 0x64 }
            assertTrue(device.writeATTCharacteristic(handle, reverse, pending.hearingEditorData, socket, session))
            assertFalse(device.state.value.boostUnconfirmed)
            assertArrayEquals(off, device.state.value.hearingEditorData)
            assertEquals(2, att.writeCount(handle))
        }
    }

    @Test fun aLaterAdjustmentMustConfirmEveryByteExceptThePreviouslySentBoostFlags() = runBlocking<Unit> {
        val handle = ATTHandle.HEARING_AID
        val off = hearingRecord().put(4, -7f).put(80, 14f)
        val on = off.copyOf().put(44, 1f).put(92, 1f).also { it[2] = 0x64 }
        for (case in listOf("tone", "missing", "stale", "threshold", "split")) withFixture(hearing = off) { device, att, socket ->
            val session = device.state.value.controlSession
            att.readReturns(handle, off)
            att.onWrite(handle) { true }
            assertTrue(device.writeATTCharacteristic(handle, on, off, socket, session))
            val baseline = device.state.value.hearingEditorData
            val target = on.copyOf().put(40, .5f)
            if (case == "threshold") target.put(80, 15f)
            val fresh = if (case == "stale") off.copyOf().put(84, .25f) else off
            val reply = off.copyOf().put(40, .5f)
            if (case == "split") reply.put(44, 1f)
            att.readReturns(handle, fresh, if (case == "missing") off else reply)
            assertEquals(case, case == "tone", device.writeATTCharacteristic(handle, target, baseline, socket, session))
            assertEquals(if (case == "threshold" || case == "stale") 1 else 2, att.writeCount(handle))
            if (case == "tone") {
                assertArrayEquals(reply, device.state.value.hearingAidData)
                assertArrayEquals(target.copyOf().also { it[2] = 0x60 }, device.state.value.hearingEditorData)
                assertTrue(device.state.value.awaitingHearingReports)
                val write = mockingDetails(att.manager).invocations.last { it.method.name.startsWith("writeCharacteristic") }
                assertArrayEquals(target, write.arguments[1] as ByteArray)
                assertArrayEquals(fresh, write.arguments[2] as ByteArray)
            }
        }
    }

    @Test fun boostUsesLiveGainWithoutReplacingThresholdsOrAcceptingFailedWrites() = runBlocking<Unit> {
        val handle = ATTHandle.HEARING_AID
        val off = hearingRecord().put(4, -7f).put(80, 14f)
        val request = off.copyOf().put(44, 1f).put(92, 1f).also { it[2] = 0x64 }
        for (result in listOf("gain", "threshold", "failed", "missing", "conflict")) withFixture(hearing = off) { device, att, _ ->
            val latest = off.copyOf().put(36, .25f).put(84, .25f).also { it[2] = 0x64 }
            if (result == "threshold") latest.put(80, 15f)
            val expected = latest.copyOf().put(44, 1f).put(92, 1f)
            val read = when (result) {
                "missing" -> null
                "conflict" -> expected.copyOf().put(100, .25f)
                else -> expected
            }
            att.readReturns(handle, latest, latest, read)
            att.onWrite(handle) { result != "failed" }
            assertEquals(result == "gain", device.writeATTCharacteristic(handle, request, off))
            assertFalse(device.state.value.boostUnconfirmed)
            assertEquals(if (result == "threshold") 0 else 1, att.writeCount(handle))
            if (result == "gain") {
                assertArrayEquals(expected, device.state.value.hearingAidData)
                val write = mockingDetails(att.manager).invocations.single { it.method.name.startsWith("writeCharacteristic") }
                assertArrayEquals(expected, write.arguments[1] as ByteArray)
                assertArrayEquals(latest, write.arguments[2] as ByteArray)
            }
        }
    }

    @Test fun staleDraftOrFreshDeviceMismatchCannotWrite() = runBlocking<Unit> {
        for (staleCache in listOf(true, false)) withFixture { device, att, _ ->
            val baseline = hearingRecord()
            val changed = baseline.copyOf().put(88, 0.5f)
            val requested = baseline.copyOf().put(40, 0.75f).also { it[2] = 0x64 }
            if (staleCache) seed(device, hearing = changed)
            else att.readReturns(ATTHandle.HEARING_AID, changed)
            assertFalse(device.writeATTCharacteristic(ATTHandle.HEARING_AID, requested, baseline))
            if (staleCache) {
                verifyNoInteractions(att.manager)
                assertArrayEquals(changed, device.state.value.hearingAidData)
            } else {
                assertEquals(0, att.writeCount(ATTHandle.HEARING_AID))
                assertArrayEquals(changed, device.state.value.hearingAidData)
                assertEquals(SettingsReadStatus.AVAILABLE, device.state.value.hearingAidReadStatus)
            }
        }
    }

    @Test fun changedOrMissingConfirmationFailsAndAnUnchangedRecordHasABoundedRetry() = runBlocking<Unit> {
        for (result in listOf("different", "unenrolled", "missing", "unchanged", "write-failed")) withFixture { device, att, _ ->
            val baseline = hearingRecord()
            val requested = baseline.copyOf().put(40, 0.75f).also { it[2] = 0x64 }
            val readback = when (result) {
                "different" -> requested.copyOf().put(88, 0.5f)
                "unenrolled" -> requested.copyOf().also { it[1] = 0 }
                "missing" -> null
                else -> baseline
            }
            att.readReturns(ATTHandle.HEARING_AID, baseline, readback)
            att.onWrite(ATTHandle.HEARING_AID) { result != "write-failed" }
            assertFalse(device.writeATTCharacteristic(ATTHandle.HEARING_AID, requested, baseline))
            assertArrayEquals(byteArrayOf(), device.state.value.hearingAidData)
            assertEquals(1, att.writeCount(ATTHandle.HEARING_AID))
            assertEquals(when (result) { "unchanged" -> 6; "write-failed" -> 1; else -> 2 }, att.readCount(ATTHandle.HEARING_AID))
            assertNotNull(device.aacp.prepareControlSessionRefresh())
        }
    }

    @Test fun microphoneAdmissionAndAReplacedControlConnectionCannotPublishAnOldRead() = runBlocking<Unit> {
        withFixture { device, att, socket ->
            val baseline = hearingRecord()
            val requested = baseline.copyOf().put(40, 0.75f).also { it[2] = 0x64 }
            device.updateMicrophoneState { it.copy(isActive = true) }
            assertNull(device.readATTCharacteristic(ATTHandle.HEARING_AID))
            assertFalse(device.writeATTCharacteristic(ATTHandle.HEARING_AID, requested, baseline))
            verifyNoInteractions(att.manager)
            device.updateMicrophoneState { it.copy(isActive = false) }
            assertTrue(device.aacp.requestMicrophoneStream(socket))
            assertFalse(device.writeATTCharacteristic(ATTHandle.HEARING_AID, requested, baseline))
            verifyNoInteractions(att.manager)
            device.aacp.endMicrophoneStream(socket)
            val replacement = Shadow.newInstanceOf(BluetoothSocket::class.java).apply { connect() }
            val newer = baseline.copyOf().put(88, 0.5f)
            try {
                att.onRead(ATTHandle.HEARING_AID) {
                    bind(device.aacp, replacement)
                    seed(device, hearing = newer)
                    baseline
                }
                assertNull(device.readATTCharacteristic(ATTHandle.HEARING_AID))
                assertArrayEquals(newer, device.state.value.hearingAidData)
            } finally { device.aacp.disconnect(); replacement.close() }
        }
    }

    @Test fun transparencyNeedsExactBytesAndHearingExclusionWhileLoudSoundUsesItsBooleanFormat() = runBlocking<Unit> {
        for (matches in listOf(true, false)) withFixture { device, att, _ ->
            val baseline = transparencyRecord().put(44, -0.0f)
            seed(device, transparency = baseline)
            val requested = baseline.copyOf().put(0, 1f)
            val readback = requested.copyOf().also { if (!matches) it.put(44, 0f) }
            att.readReturns(ATTHandle.TRANSPARENCY, baseline, readback)
            att.onWrite(ATTHandle.TRANSPARENCY) { true }
            assertEquals(matches, device.writeATTCharacteristic(ATTHandle.TRANSPARENCY, requested, baseline))
            assertArrayEquals(if (matches) readback else byteArrayOf(), device.state.value.transparencyData)
        }
        withFixture { device, att, socket ->
            val baseline = transparencyRecord()
            reportModes(device, socket, hearing = true)
            assertFalse(device.writeATTCharacteristic(ATTHandle.TRANSPARENCY, baseline.copyOf().put(0, 1f), baseline))
            verifyNoInteractions(att.manager)
            att.readReturns(ATTHandle.LOUD_SOUND_REDUCTION, byteArrayOf(0), byteArrayOf(0), byteArrayOf(1))
            assertArrayEquals(byteArrayOf(0), device.readATTCharacteristic(ATTHandle.LOUD_SOUND_REDUCTION))
            att.onWrite(ATTHandle.LOUD_SOUND_REDUCTION) { true }
            assertFalse(device.writeATTCharacteristic(ATTHandle.LOUD_SOUND_REDUCTION, byteArrayOf(2)))
            assertTrue(device.writeATTCharacteristic(ATTHandle.LOUD_SOUND_REDUCTION, byteArrayOf(1)))
            assertTrue(device.state.value.loudSoundReductionEnabled)
        }
    }

    @Test fun loudSoundReductionNeedsALoadedBaselineAndExactOwnReadback() = runBlocking<Unit> {
        withFixture { device, att, _ ->
            assertFalse(device.writeATTCharacteristic(ATTHandle.LOUD_SOUND_REDUCTION, byteArrayOf(1)))
            verifyNoInteractions(att.manager)
        }
        for (model in listOf(AirPodsModel.UNKNOWN, AirPodsModel.AIRPODS_PRO_1)) withFixture { device, att, _ ->
            device.loadInitialState(device.state.value, AppleSettings(), device.metadata.value.copy(model = model))
            att.readReturns(ATTHandle.LOUD_SOUND_REDUCTION, byteArrayOf(0))
            assertArrayEquals(byteArrayOf(0), device.readATTCharacteristic(ATTHandle.LOUD_SOUND_REDUCTION))
            assertEquals(SettingsReadStatus.AVAILABLE, device.state.value.loudSoundReductionReadStatus)
            assertFalse(device.writeATTCharacteristic(ATTHandle.LOUD_SOUND_REDUCTION, byteArrayOf(1)))
            assertEquals(0, att.writeCount(ATTHandle.LOUD_SOUND_REDUCTION))
        }
        for (baseline in listOf(0, 1)) for (result in listOf("matches", "unchanged", "missing", "malformed")) withFixture { device, att, _ ->
            val original = byteArrayOf(baseline.toByte())
            val requested = byteArrayOf((1 - baseline).toByte())
            val readback = when (result) {
                "matches" -> requested
                "unchanged" -> original
                "missing" -> null
                else -> byteArrayOf(2)
            }
            att.readReturns(ATTHandle.LOUD_SOUND_REDUCTION, original, original, readback)
            assertArrayEquals(original, device.readATTCharacteristic(ATTHandle.LOUD_SOUND_REDUCTION))
            att.onWrite(ATTHandle.LOUD_SOUND_REDUCTION) { true }
            assertFalse(device.writeATTCharacteristic(ATTHandle.LOUD_SOUND_REDUCTION, requested, byteArrayOf(2)))
            assertEquals(0, att.writeCount(ATTHandle.LOUD_SOUND_REDUCTION))
            assertEquals(result == "matches", device.writeATTCharacteristic(ATTHandle.LOUD_SOUND_REDUCTION, requested))
            assertEquals(1, att.writeCount(ATTHandle.LOUD_SOUND_REDUCTION))
            assertEquals(if (result == "matches") SettingsReadStatus.AVAILABLE else SettingsReadStatus.UNAVAILABLE,
                device.state.value.loudSoundReductionReadStatus)
            assertEquals(if (result == "matches") baseline == 0 else baseline == 1, device.state.value.loudSoundReductionEnabled)
        }
    }

    @Test fun modeEnablingRequiresAFittedProfileAndAcceptsOnlyKnownInactiveTransparency() = runBlocking<Unit> {
        for ((profile, eligible) in listOf(
            hearingRecord() to true,
            hearingRecord().put(4, -10f).put(80, -2.5f) to true,
            hearingRecord().put(4, -5f).also { it[1] = 0 } to false,
            hearingRecord().put(52, Math.nextDown(-10f)) to false,
        )) withFixture { device, att, socket ->
            att.readReturns(ATTHandle.HEARING_AID, profile)
            att.readReturns(ATTHandle.TRANSPARENCY, byteArrayOf(2, 0, 0, 0))
            val output = (Shadow.extract<HearingModeSocketShadow>(socket)).output
            output.onPacket = { packet ->
                if (packet.getOrNull(6) == 0x0d.toByte()) reportModes(device, socket, hearing = true)
            }
            assertEquals(eligible, device.setHearingAidEnabled(true))
            assertNull(device.state.value.hearingModes.pending)
            assertNull(device.state.value.hearingModes.uncertain)
            if (!eligible) {
                assertTrue(output.packets.isEmpty())
                assertEquals(0, att.readCount(ATTHandle.TRANSPARENCY))
            }
            assertEquals(0, att.writeCount(ATTHandle.HEARING_AID))
        }
    }

    private fun hearingPress(device: AppleDevice, socket: BluetoothSocket): AppleEvent.StemPress {
        assertTrue(device.updateStemGestureContext(true, false, null, socket, device.state.value.controlSession))
        assertTrue(device.configureHoldActions(socket))
        assertTrue(device.setStemAction("right", StemPressType.DOUBLE_PRESS, StemAction.TOGGLE_HEARING_AID))
        Shadow.extract<HearingModeSocketShadow>(socket).output.packets.clear()
        return device.captureStemPress(socket, StemPressType.DOUBLE_PRESS, StemPressBud.RIGHT)
    }

    @Test fun hearingShortcutTogglesOnlyTheReportedModeAndNeverWritesTheFitting() = runBlocking<Unit> {
        for (media in listOf(false, true)) withFixture { device, att, socket ->
            val press = hearingPress(device, socket)
            val output = Shadow.extract<HearingModeSocketShadow>(socket).output
            reportModes(device, socket, media = media)
            att.readReturns(ATTHandle.HEARING_AID, hearingRecord().put(4, -5f).put(80, -10f))
            att.readReturns(ATTHandle.TRANSPARENCY, byteArrayOf(2, 0, 0, 0))
            output.onPacket = { packet ->
                if (packet[6] == 0x2c.toByte()) reportModes(device, socket, hearing = packet[8] == 1.toByte(), media = media)
            }
            for (enabled in listOf(true, false)) {
                assertTrue(device.toggleStemHearingAid(press) { true })
                val modes = device.state.value.hearingModes
                assertEquals(enabled, modes.hearingAidEnabled)
                assertEquals(media, modes.mediaAssistEnabled)
                assertNull(modes.pending)
                assertNull(modes.uncertain)
            }
            assertEquals(if (media) listOf(0x2c, 0x0d, 0x2c) else listOf(0x33, 0x2c, 0x0d, 0x33, 0x2c),
                output.packets.map { it[6].toInt() })
            assertEquals(2, att.readCount(ATTHandle.HEARING_AID))
            assertEquals(0, att.writeCount(ATTHandle.HEARING_AID))
            assertEquals(0, att.writeCount(ATTHandle.TRANSPARENCY))
        }
    }

    @Test fun newHearingPressCanReverseASilentScreenOrStemSwitchWithoutReopening() = runBlocking<Unit> {
        withFixture { device, att, socket ->
            val first = hearingPress(device, socket)
            val shadow = Shadow.extract<HearingModeSocketShadow>(socket)
            reportModes(device, socket)
            att.readReturns(ATTHandle.HEARING_AID, hearingRecord())
            att.readReturns(ATTHandle.TRANSPARENCY, byteArrayOf(2, 0, 0, 0))
            assertTrue(device.setHearingAidEnabled(true))
            assertEquals(true, device.state.value.hearingModes.hearingAidRequested)
            assertFalse(device.toggleStemHearingAid(first) { false })
            assertEquals(3, shadow.output.packets.size)
            for (target in listOf(false, true)) {
                val press = device.captureStemPress(socket, StemPressType.DOUBLE_PRESS, StemPressBud.RIGHT)
                assertTrue(device.toggleStemHearingAid(press) { true })
                val modes = device.state.value.hearingModes
                assertEquals(target, modes.hearingAidSelected)
                assertNull(modes.hearingAidEnabled)
                assertNull(modes.pending)
                assertNull(modes.uncertain)
            }
            assertEquals(listOf(0x33, 0x2c, 0x0d, 0x33, 0x2c, 0x33, 0x2c, 0x0d),
                shadow.output.packets.map { it[6].toInt() })
            assertEquals(4, att.readCount(ATTHandle.HEARING_AID))
            assertEquals(0, att.writeCount(ATTHandle.HEARING_AID))
            assertEquals(0, att.writeCount(ATTHandle.TRANSPARENCY))
            assertEquals(0, shadow.closes)
        }
    }

    @Test fun hearingShortcutDropsBusyUnknownAndRetiredPressesWithoutAWrite() = runBlocking<Unit> {
        withFixture { device, att, socket ->
            val press = hearingPress(device, socket)
            val lock = AppleDevice::class.java.getDeclaredField("hearingLock").apply { isAccessible = true }.get(device) as Mutex
            lock.lock()
            try {
                val duplicate = async(start = CoroutineStart.UNDISPATCHED) { device.toggleStemHearingAid(press) { true } }
                assertTrue(duplicate.isCompleted)
                assertFalse(duplicate.await())
            } finally { lock.unlock() }
            assertFalse(device.toggleStemHearingAid(press.copy(sourceSession = press.sourceSession + 1)) { true })
            device.aacp.processPacket(byteArrayOf(4, 0, 4, 0, 9, 0, 0x2c, 1, 0, 0, 0), socket)
            assertFalse(device.toggleStemHearingAid(press) { true })
            assertEquals(0, att.readCount(ATTHandle.HEARING_AID))
            reportModes(device, socket)
            att.readReturns(ATTHandle.HEARING_AID, hearingRecord())
            var current = true
            att.onRead(ATTHandle.TRANSPARENCY) {
                current = false
                byteArrayOf(2, 0, 0, 0)
            }
            assertFalse(device.toggleStemHearingAid(press) { current })
            assertFalse(current)
            assertNull(device.state.value.hearingModes.pending)
            assertNull(device.state.value.hearingModes.uncertain)
            assertTrue(Shadow.extract<HearingModeSocketShadow>(socket).output.packets.isEmpty())
        }
    }

    @Test fun queuedClinicalModeChangesCannotMigrateToAReplacementControlOwner() = runBlocking<Unit> {
        for (mode in HearingMode.entries) for (replaceSocket in listOf(false, true)) for (explicitOwner in listOf(false, true)) withFixture { device, att, socket ->
            val lock = AppleDevice::class.java.getDeclaredField("hearingLock").apply { isAccessible = true }.get(device) as Mutex
            val session = device.state.value.controlSession
            lock.lock()
            val request = async(start = CoroutineStart.UNDISPATCHED) {
                when {
                    mode == HearingMode.HEARING_AID && explicitOwner -> device.setHearingAidEnabled(true, socket, session)
                    mode == HearingMode.HEARING_AID -> device.setHearingAidEnabled(true)
                    explicitOwner -> device.setMediaAssistEnabled(true, socket, session)
                    else -> device.setMediaAssistEnabled(true)
                }
            }
            assertFalse(request.isCompleted)
            val replacement = Shadow.newInstanceOf(BluetoothSocket::class.java).apply { connect() }
            try {
                if (replaceSocket) bind(device.aacp, replacement)
                else {
                    @Suppress("UNCHECKED_CAST")
                    val state = AppleDevice::class.java.getDeclaredField("_state").apply { isAccessible = true }
                        .get(device) as MutableStateFlow<AppleState>
                    state.value = state.value.copy(controlSession = session + 1)
                }
                lock.unlock()
                assertFalse(request.await())
                verifyNoInteractions(att.manager)
            } finally { if (lock.isLocked) lock.unlock(); request.cancel(); replacement.close() }
        }
    }

    private suspend fun withFixture(hearing: ByteArray = hearingRecord(),
                                    block: suspend (AppleDevice, ATTScript, BluetoothSocket) -> Unit) {
        val script = ATTScript()
        mockConstruction(ATTManager::class.java, withSettings().defaultAnswer { script.answer(it) }).use { construction ->
            val context = RuntimeEnvironment.getApplication()
            shadowOf(context).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT)
            val adapter = context.getSystemService(BluetoothManager::class.java).adapter
            val device = AppleDevice(context, adapter, adapter.getRemoteDevice("00:11:22:33:44:55"), ConnectionState.CONNECTED)
            seed(device, hearing = hearing)
            val socket = Shadow.newInstanceOf(BluetoothSocket::class.java).apply { connect() }
            bind(device.aacp, socket)
            reportModes(device, socket)
            script.manager = construction.constructed().single()
            try { block(device, script, socket) }
            finally { device.aacp.disconnect(); socket.close() }
        }
    }

    // Script the typed boundary by JVM method name so app tests need no access to internal write/session APIs.
    private class ATTScript {
        lateinit var manager: ATTManager
        private val reads = mutableMapOf<ATTHandle, () -> ByteArray?>()
        private val writes = mutableMapOf<ATTHandle, () -> Boolean>()
        private val token = Any()
        fun readReturns(handle: ATTHandle, vararg values: ByteArray?) {
            val remaining = values.toMutableList()
            onRead(handle) { if (remaining.size > 1) remaining.removeAt(0) else remaining.firstOrNull() }
        }
        fun onRead(handle: ATTHandle, read: () -> ByteArray?) { reads[handle] = read }
        fun onWrite(handle: ATTHandle, write: () -> Boolean) { writes[handle] = write }
        fun readCount(handle: ATTHandle) = count("readCharacteristic", handle)
        fun writeCount(handle: ATTHandle) = count("writeCharacteristic", handle)
        private fun count(method: String, handle: ATTHandle) = mockingDetails(manager).invocations.count {
            it.method.name.startsWith(method) && it.arguments.firstOrNull() == handle
        }
        fun answer(invocation: org.mockito.invocation.InvocationOnMock): Any? = when {
            invocation.method.name.startsWith("readCharacteristic") -> {
                (invocation.arguments[2] as () -> Unit).invoke()
                reads[invocation.arguments[0] as ATTHandle]?.invoke()
            }
            invocation.method.name.startsWith("writeCharacteristic") -> writes[invocation.arguments[0] as ATTHandle]?.invoke() ?: false
            invocation.method.name.startsWith("sessionToken") -> token
            invocation.method.name.startsWith("ownsSession") -> invocation.arguments[0] === token
            else -> RETURNS_DEFAULTS.answer(invocation)
        }
    }

    private fun seed(device: AppleDevice, hearing: ByteArray = hearingRecord(), transparency: ByteArray = transparencyRecord()) {
        device.loadInitialState(device.state.value.copy(hearingAidData = hearing, transparencyData = transparency),
            AppleSettings(), AppleMetadata(model = AirPodsModel.AIRPODS_PRO_3, modelNumber = "A3063", version1 = "9A348"))
    }

    private fun reportModes(device: AppleDevice, socket: BluetoothSocket, hearing: Boolean = false, media: Boolean = false) {
        device.aacp.processPacket(byteArrayOf(4, 0, 4, 0, 9, 0, 0x2c, 1, if (hearing) 1 else 2, 0, 0), socket)
        device.aacp.processPacket(byteArrayOf(4, 0, 4, 0, 9, 0, 0x33, if (hearing || media) 1 else 2, 0, 0, 0), socket)
        device.aacp.processPacket(ByteArray(140).also {
            byteArrayOf(4, 0, 4, 0, 0x53, 0, 0x84.toByte(), 0, 2, 1, if (media) 1 else 2, if (media) 1 else 2).copyInto(it)
        }, socket)
    }

    private fun hearingRecord() = ByteArray(104).also { byteArrayOf(2, 2, 0x60, 0).copyInto(it) }
    private fun transparencyRecord() = ByteArray(104)
    private fun ByteArray.put(offset: Int, value: Float) = apply {
        ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN).putFloat(offset, value)
    }
    private fun bind(manager: AACPManager, socket: BluetoothSocket) {
        AACPManager::class.java.getDeclaredField("socket").apply { isAccessible = true }.set(manager, socket)
    }
}
