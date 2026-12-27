package me.kavishdevar.librepods.shizuku

import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioPlaybackConfiguration
import android.media.session.MediaController.PlaybackInfo
import org.junit.Assert.*
import org.junit.Test
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock

class OwnedMediaPauseTest {
    private val address = "AA:BB:CC:DD:EE:FF"

    private fun track(usage: Int, route: String? = address, content: Int = AudioAttributes.CONTENT_TYPE_UNKNOWN,
        type: Int = AudioDeviceInfo.TYPE_BLUETOOTH_A2DP): AudioPlaybackConfiguration {
        val attributes = mock(AudioAttributes::class.java)
        `when`(attributes.usage).thenReturn(usage)
        `when`(attributes.contentType).thenReturn(content)
        val device = route?.let {
            val output = mock(AudioDeviceInfo::class.java)
            `when`(output.address).thenReturn(it)
            `when`(output.type).thenReturn(type)
            output
        }
        val configuration = mock(AudioPlaybackConfiguration::class.java)
        `when`(configuration.audioAttributes).thenReturn(attributes)
        `when`(configuration.audioDeviceInfo).thenReturn(device)
        return configuration
    }

    @Test fun aNotificationCannotQualifyAStaleSessionEvenWithMusicalContent() {
        assertFalse(OwnedMediaPause.hasMediaOnRoute(emptyList(), address))
        val chime = track(AudioAttributes.USAGE_NOTIFICATION, content = AudioAttributes.CONTENT_TYPE_MUSIC)
        val alert = track(AudioAttributes.USAGE_NOTIFICATION_EVENT)
        assertFalse(OwnedMediaPause.hasMediaOnRoute(listOf(chime, alert), address))
        assertFalse(OwnedMediaPause.hasMediaOnRoute(listOf(track(AudioAttributes.USAGE_UNKNOWN)), address))
    }

    @Test fun anOverlappingAlertDoesNotDecideWhereTheMediaPlays() {
        val alert = track(AudioAttributes.USAGE_NOTIFICATION, type = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
        for (media in listOf(
            track(AudioAttributes.USAGE_MEDIA, content = AudioAttributes.CONTENT_TYPE_SPEECH),
            track(AudioAttributes.USAGE_GAME),
            track(AudioAttributes.USAGE_UNKNOWN, content = AudioAttributes.CONTENT_TYPE_MUSIC),
            track(AudioAttributes.USAGE_UNKNOWN, content = AudioAttributes.CONTENT_TYPE_MOVIE),
        )) {
            assertTrue(OwnedMediaPause.hasMediaOnRoute(listOf(media, alert), address))
            assertTrue(OwnedMediaPause.hasMediaOnRoute(listOf(alert, media), address))
        }
        val elsewhere = track(AudioAttributes.USAGE_MEDIA, route = "AA:BB:CC:DD:EE:00")
        val here = track(AudioAttributes.USAGE_NOTIFICATION)
        assertFalse(OwnedMediaPause.hasMediaOnRoute(listOf(here, elsewhere), address))
    }

    @Test fun callsAndAmbiguousMediaRoutesStillPreventPause() {
        val media = track(AudioAttributes.USAGE_MEDIA)
        for (other in listOf(
            track(AudioAttributes.USAGE_VOICE_COMMUNICATION),
            track(AudioAttributes.USAGE_VOICE_COMMUNICATION_SIGNALLING),
            track(AudioAttributes.USAGE_NOTIFICATION_RINGTONE),
            track(AudioAttributes.USAGE_GAME, route = null),
            track(AudioAttributes.USAGE_MEDIA, type = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER),
            track(AudioAttributes.USAGE_MEDIA, route = "AA:BB:CC:DD:EE:00"),
        )) assertFalse(OwnedMediaPause.hasMediaOnRoute(listOf(media, other), address))
    }

    @Test fun aCastAndReturnOnTheSamePlayerCancelsTheOwnedPause() {
        for (type in listOf(PlaybackInfo.PLAYBACK_TYPE_REMOTE, null)) {
            val claim = PauseClaim()
            claim.observe(true)
            assertTrue(claim.checkLocalPlayback(PlaybackInfo.PLAYBACK_TYPE_LOCAL))
            assertTrue(claim.mayResume())
            assertFalse(claim.checkLocalPlayback(type))
            claim.checkLocalPlayback(PlaybackInfo.PLAYBACK_TYPE_LOCAL)
            assertFalse(claim.mayResume())
        }
    }

    @Test fun onlyTheAcknowledgedOwnedPauseCanResume() {
        val claim = PauseClaim()
        assertFalse(claim.mayResume())
        claim.observe(true)
        assertTrue(claim.mayResume())
        claim.observe(false)
        claim.observe(true)
        assertFalse("A newer play/pause must not restore an old resume permission", claim.mayResume())
    }

    @Test fun anUnrelatedPlaybackChangeBeforeOurPauseCannotBeOwned() {
        val claim = PauseClaim()
        claim.observe(false)
        claim.observe(true)
        assertFalse(claim.mayResume())
    }

    @Test fun reinsertionAfterDispatchDoesNotDiscardThePauseReceipt() {
        val claim = PauseClaim()
        var removed = true
        assertTrue(claim.request({ removed }) {
            removed = false
            claim.observe(true)
        })
        assertFalse(removed)
        assertTrue(claim.mayResume())
        claim.observe(false)
        assertFalse(claim.mayResume())
    }

    @Test fun reinsertionBeforeDispatchAndEarlierPlayerChangesPreventPause() {
        val claim = PauseClaim()
        assertFalse(claim.request({ false }) { fail("Already worn") })
        claim.observe(true)
        assertFalse(claim.request({ true }) { fail("Player already paused") })
    }

    @Test fun playerChangeDuringPauseRevokesTheReceipt() {
        val claim = PauseClaim()
        assertFalse(claim.request({ true }) {
            claim.observe(false)
            claim.observe(true)
        })
        assertFalse(claim.mayResume())
    }
}
