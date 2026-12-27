package me.kavishdevar.librepods.core.devices

import me.kavishdevar.librepods.core.bluetooth.MacAddress
import me.kavishdevar.librepods.core.bluetooth.aacp.localStemHost
import me.kavishdevar.librepods.core.bluetooth.aacp.packet.AudioSourcePacket
import me.kavishdevar.librepods.core.bluetooth.aacp.packet.RoutingRequest
import me.kavishdevar.librepods.core.bluetooth.aacp.types.AudioSource
import me.kavishdevar.librepods.core.bluetooth.aacp.types.AudioSourceType
import me.kavishdevar.librepods.core.bluetooth.aacp.types.ConnectedDevice
import me.kavishdevar.librepods.core.bluetooth.aacp.types.ControlCommandIdentifier.OWNS_CONNECTION
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioSourceSessionTest {
    private val host = MacAddress("12:34:56:78:9A:BC")
    private val idle = AudioSource(MacAddress("00:00:00:00:00:00"), AudioSourceType.NONE)
    private val media = AudioSource(host, AudioSourceType.MEDIA)
    private val request = RoutingRequest(host, false)
    private val hosts = listOf(ConnectedDevice(host, 0, 0, null))
    private val connected = AppleState(controlSession = 7, connectedDevices = hosts)
    private val phone = MacAddress("22:33:44:55:66:AA")
    private val pair = hosts + ConnectedDevice(phone, 0, 0, null)
    private val local = AudioSource(phone, AudioSourceType.MEDIA)

    @Test fun combinedActivityFencesQueuedActionsAndCannotGrantEitherHostControl() {
        val localMedia = connected.withAudioRoute(local, hosts = pair, localHost = phone)
        assertTrue(localMedia.stemControlPermitted)
        val prefix = byteArrayOf(4, 0, 4, 0, 14, 0, 0xbc.toByte(), 0x9a.toByte(), 0x78, 0x56, 0x34, 0x12)
        for (mask in 3..63) {
            val packet = AudioSourcePacket.parse(prefix + mask.toByte())
            assertEquals(mask.toByte(), packet.payload.last())
            val busy = localMedia.withAudioRoute(packet.audioSource, request)
            assertFalse(busy.remoteMediaActive)
            assertFalse(busy.localControlPermitted)
            assertFalse(busy.stemControlPermitted)
            assertEquals(localMedia.stemOwnerGeneration + 1, busy.stemGenerationAfter(localMedia))
            assertTrue(busy.withAudioRoute(local).stemControlPermitted)
            assertFalse(busy.withAudioRoute(media).stemControlPermitted)
        }
        for (mask in 64..255) assertThrows(IllegalArgumentException::class.java) {
            AudioSourcePacket.parse(prefix + mask.toByte())
        }
        assertThrows(IllegalArgumentException::class.java) {
            AudioSourcePacket.parse(prefix.copyOf(6) + ByteArray(6) + 0x22.toByte())
        }
    }

    @Test fun onlyAnActualListedLocalAddressCanResolveTwoHostsWithoutARelay() {
        val sourceFirst = connected.withAudioRoute(media)
        for (invalid in listOf(null, "", "02:00:00:00:00:00", "00:00:00:00:00:00", "ff:ff:ff:ff:ff:ff", "malformed"))
            assertNull(localStemHost(invalid))
        assertTrue(sourceFirst.withAudioRoute(hosts = pair).stemControlPermitted)
        assertTrue(sourceFirst.withAudioRoute(hosts = pair, localHost = MacAddress("00:01:02:03:04:05")).stemControlPermitted)
        val self = localStemHost(phone.value.lowercase())
        assertEquals(phone, self)
        assertTrue(sourceFirst.withAudioRoute(hosts = hosts, localHost = self).stemControlPermitted)
        val listed = connected.withAudioRoute(hosts = pair, localHost = self)
        for (remote in listOf(sourceFirst.withAudioRoute(hosts = pair, localHost = self), listed.withAudioRoute(media))) {
            assertFalse(remote.stemControlPermitted)
            assertTrue(remote.localControlPermitted)
            assertEquals(0L, remote.remoteMediaGeneration)
            assertEquals(1L, remote.stemActionGeneration)
            val returned = remote.withAudioRoute(idle).withAudioRoute(local)
            assertTrue(returned.stemControlPermitted)
            assertEquals(1L, returned.stemActionGeneration)
            val denied = returned.copy(owns = false, liveControlReports = setOf(OWNS_CONNECTION))
            assertFalse(denied.stemControlPermitted)
            assertTrue(denied.copy(controlSession = 8).scopeAudioRoute(7).stemControlPermitted)
        }
    }

    @Test fun knownPeerPlaybackInvalidatesWearResumeWithoutAnotherRoutingRequest() {
        val both = connected.withAudioRoute(hosts = pair)
        val learned = both.withAudioRoute(media, request).withAudioRoute(local)
        val listed = both.withAudioRoute(local, localHost = phone)
        for (start in listOf(learned, listed)) {
            val paused = start.withAudioRoute(idle)
            val owner = checkNotNull(paused.wearMediaGeneration)
            val swapping = paused.copy(stemPrimarySwitching = true, stemPrimaryGeneration = 1)
            assertEquals(owner, swapping.wearMediaGeneration)
            assertEquals(owner, paused.copy(stemRouteGeneration = 1).wearMediaGeneration)
            for (localPause in listOf(paused, swapping)) {
                val peer = localPause.withAudioRoute(media)
                assertTrue(peer.localControlPermitted)
                assertNull(peer.wearMediaGeneration)
                val stopped = peer.withAudioRoute(media).withAudioRoute(idle).withAudioRoute(hosts = pair.reversed())
                assertNull(stopped.wearMediaGeneration)
                assertEquals(owner + 1, stopped.withAudioRoute(local).wearMediaGeneration)
                assertEquals(0L, stopped.copy(controlSession = 8).scopeAudioRoute(7).wearMediaGeneration)
            }
        }
    }

    @Test fun anUnlistedAdapterAddressDoesNotDiscardRelayEvidenceOnPause() {
        val unlisted = MacAddress("00:01:02:03:04:05")
        val both = connected.withAudioRoute(hosts = pair, localHost = unlisted)
        val sourceFirst = both.withAudioRoute(media, localHost = unlisted).withAudioRoute(request = request, localHost = unlisted)
        val relayFirst = both.withAudioRoute(request = request, localHost = unlisted).withAudioRoute(media, localHost = unlisted)
        for (active in listOf(sourceFirst, relayFirst)) {
            val paused = active.withAudioRoute(idle, localHost = unlisted)
                .withAudioRoute(hosts = pair.reversed(), localHost = unlisted)
            assertTrue(paused.localControlPermitted)
            assertFalse(paused.stemControlPermitted)
            assertTrue(paused.withAudioRoute(local, localHost = unlisted).stemControlPermitted)
            assertTrue(paused.withAudioRoute(hosts = pair, localHost = host).stemControlPermitted)
        }
    }

    @Test fun resolvedPeerKeepsPlayThroughPauseCallAndReorderingUntilTheOtherListedPlayerTakesOver() {
        val both = connected.withAudioRoute(hosts = pair)
        val active = both.withAudioRoute(media).withAudioRoute(request = request)
        val idlePeer = active.withAudioRoute(idle).withAudioRoute(hosts = pair.reversed())
        assertFalse(idlePeer.remoteMediaActive)
        assertTrue(idlePeer.localControlPermitted)
        assertFalse(idlePeer.stemControlPermitted)
        assertFalse(idlePeer.withAudioRoute(local.copy(type = AudioSourceType.NONE)).stemControlPermitted)
        assertFalse(idlePeer.withAudioRoute(local.copy(type = AudioSourceType.CALL)).withAudioRoute(idle).stemControlPermitted)
        val stranger = MacAddress("00:01:02:03:04:05")
        assertFalse(idlePeer.withAudioRoute(media.copy(mac = stranger)).stemControlPermitted)
        val phonePlaying = idlePeer.withAudioRoute(local)
        assertTrue(phonePlaying.stemControlPermitted)
        assertTrue(phonePlaying.withAudioRoute(idle).stemControlPermitted)
        assertFalse(phonePlaying.withAudioRoute(media).stemControlPermitted)
        assertTrue(idlePeer.withAudioRoute(hosts = pair.drop(1)).stemControlPermitted)
        assertTrue(idlePeer.withAudioRoute(hosts = pair.drop(1) + ConnectedDevice(stranger, 0, 0, null))
            .withAudioRoute(media.copy(mac = stranger)).stemControlPermitted)
        assertTrue(idlePeer.copy(controlSession = 8).scopeAudioRoute(7).withAudioRoute(hosts = pair)
            .withAudioRoute(media).stemControlPermitted)
    }

    @Test fun localPlaybackCheckNeedsTheSameUnresolvedSessionAndAListedMediaSource() {
        val start = connected.withAudioRoute(hosts = pair)
        val live = start.withAudioRoute(local)
        assertTrue(live.withAudioRoute(hosts = pair.reversed()).canRearmStemsAfter(start))
        for (invalid in listOf(
            live.copy(controlSession = 8),
            live.copy(stemPrimaryGeneration = 1),
            live.copy(stemPrimarySwitching = true),
            live.copy(owns = false, liveControlReports = setOf(OWNS_CONNECTION)),
            live.withAudioRoute(idle),
            live.withAudioRoute(local.copy(type = AudioSourceType.CALL)),
            live.withAudioRoute(local.copy(mac = MacAddress("00:01:02:03:04:05"))),
            live.withAudioRoute(request = request),
            live.withAudioRoute(media, localHost = phone),
            live.withAudioRoute(local, localHost = phone),
        )) assertFalse(invalid.canRearmStemsAfter(start))
    }

    @Test fun cachedOrRetiredAudioCannotBlockAReplacementConnection() {
        for (type in listOf(AudioSourceType.CALL, AudioSourceType.MEDIA)) {
            val live = connected.withAudioRoute(request = request).withAudioRoute(AudioSource(host, type))
            for (reset in listOf(live.scopeAudioRoute(null), live.copy(controlSession = 0).scopeAudioRoute(7),
                live.copy(controlSession = 8).scopeAudioRoute(7))) {
                assertEquals(idle, reset.audioSource)
                assertTrue(reset.connectedDevices.isEmpty())
                assertFalse(reset.remoteMediaActive)
                assertEquals(0L, reset.remoteMediaGeneration)
                assertFalse(reset.withAudioRoute(hosts = hosts).withAudioRoute(media).remoteMediaActive)
            }
        }
    }

    @Test fun eitherOrderConfirmsExactlyOnceAndReleasePreservesTheEdge() {
        val sourceFirst = connected.withAudioRoute(media)
        val requestFirst = connected.withAudioRoute(request = request)
        assertFalse(sourceFirst.remoteMediaActive)
        assertFalse(requestFirst.remoteMediaActive)
        assertTrue(sourceFirst.localControlPermitted)
        assertTrue(requestFirst.localControlPermitted)
        for (active in listOf(sourceFirst.withAudioRoute(request = request), requestFirst.withAudioRoute(media))) {
            val repeated = active.withAudioRoute(media).withAudioRoute(request = request).scopeAudioRoute(7)
            assertTrue(repeated.remoteMediaActive)
            assertFalse(repeated.localControlPermitted)
            assertEquals(1L, repeated.remoteMediaGeneration)
            val released = repeated.withAudioRoute(idle)
            assertFalse(released.remoteMediaActive)
            assertTrue(released.localControlPermitted)
            assertEquals(1L, released.remoteMediaGeneration)
            assertFalse(released.withAudioRoute(media).remoteMediaActive)
            assertEquals(2L, released.withAudioRoute(media).withAudioRoute(request = request).remoteMediaGeneration)
        }
    }

    @Test fun unknownHostMismatchCallAndDepartedHostCannotConfirmOwnership() {
        val foreign = MacAddress("AA:BB:CC:DD:EE:FF")
        val pending = connected.withAudioRoute(request = request)
        assertFalse(connected.withAudioRoute(media).withAudioRoute(request = RoutingRequest(foreign, true)).remoteMediaActive)
        assertFalse(pending.withAudioRoute(media.copy(mac = foreign)).withAudioRoute(media).remoteMediaActive)
        val call = pending.withAudioRoute(AudioSource(host, AudioSourceType.CALL))
        assertEquals(AudioSourceType.CALL, call.audioSource.type)
        assertFalse(call.remoteMediaActive)
        assertFalse(call.localControlPermitted)
        assertFalse(call.withAudioRoute(media).remoteMediaActive)
        val departed = pending.withAudioRoute(media).withAudioRoute(hosts = emptyList())
        assertFalse(departed.remoteMediaActive)
        assertEquals(1L, departed.remoteMediaGeneration)
        assertFalse(departed.withAudioRoute(hosts = hosts).withAudioRoute(request = request).remoteMediaActive)
    }
}
