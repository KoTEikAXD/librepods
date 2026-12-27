/* SPDX-License-Identifier: GPL-3.0-or-later */
package me.kavishdevar.librepods.utils

import android.app.Application
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.view.KeyEvent
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import me.kavishdevar.librepods.core.devices.AppleSettings
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentCaptor
import org.mockito.Mockito.*
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
@LooperMode(LooperMode.Mode.PAUSED)
class RoomFocusTest {
    private val audio = mock(AudioManager::class.java).apply {
        `when`(mode).thenReturn(AudioManager.MODE_NORMAL)
        `when`(requestAudioFocus(any(AudioFocusRequest::class.java))).thenReturn(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
    }

    @Test fun conversationPauseAndPendingPlayBothBlockRoomFocus() = runBlocking {
        val owner = Any()
        val address = "00:11:22:33:44:55"
        val output = mock(AudioDeviceInfo::class.java)
        `when`(output.address).thenReturn(address)
        val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()
        val player = mock(AudioPlaybackConfiguration::class.java)
        `when`(player.audioAttributes).thenReturn(attributes)
        `when`(audio.activePlaybackConfigurations).thenReturn(listOf(player))
        `when`(audio.getAudioDevicesForAttributes(any(AudioAttributes::class.java) ?: attributes))
            .thenReturn(listOf(output))
        `when`(audio.isMusicActive).thenReturn(true)
        `when`(audio.getStreamVolume(AudioManager.STREAM_MUSIC)).thenReturn(10)
        `when`(audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)).thenReturn(25)
        val manager = MediaController::class.java.getDeclaredField("audioManager").apply { isAccessible = true }
        val previous = manager.get(null)
        manager.set(null, audio)
        try {
            MediaController.startSpeaking(1, owner, address, AppleSettings(conversationAwarenessPauseMusicEnabled = true))
            val keys = ArgumentCaptor.forClass(KeyEvent::class.java)
            verify(audio, times(2)).dispatchMediaKeyEvent(keys.capture())
            assertTrue(keys.allValues.all { it.keyCode == KeyEvent.KEYCODE_MEDIA_PAUSE })
            `when`(audio.isMusicActive).thenReturn(false)
            `when`(audio.activePlaybackConfigurations).thenReturn(emptyList())
            MediaController.cb.onPlaybackConfigChanged(null)
            assertNull(audio.withRoomFocus(AtomicBoolean()) { fail("Paused for speech") })
            MediaController.stopSpeaking(owner) { true }
            assertNull(audio.withRoomFocus(AtomicBoolean()) { fail("Pending Play") })
            verify(audio, never()).requestAudioFocus(any(AudioFocusRequest::class.java))
        } finally {
            MediaController.cancelConversation(owner, restoreVolume = false)
            manager.set(null, previous)
        }
        assertEquals(42, audio.withRoomFocus(AtomicBoolean()) { 42 })
    }

    @Test fun playbackBeforeOrDuringTheRequestBlocksTheRoomCheck() = runBlocking<Unit> {
        val playing = listOf(mock(AudioPlaybackConfiguration::class.java))
        `when`(audio.activePlaybackConfigurations).thenReturn(playing, emptyList(), playing)
        assertNull(audio.withRoomFocus(AtomicBoolean()) { fail("Other audio active") })
        verify(audio, never()).requestAudioFocus(any(AudioFocusRequest::class.java))
        assertNull(audio.withRoomFocus(AtomicBoolean()) { fail("Other audio started during focus request") })
        val request = ArgumentCaptor.forClass(AudioFocusRequest::class.java)
        verify(audio).requestAudioFocus(request.capture())
        verify(audio).abandonAudioFocusRequest(same(request.value))
        assertTrue(MediaController.withIdleMediaVolume {})
    }

    @Test fun cancellationReleasesOneFocusRequestAndTheSharedReservation() = runBlocking {
        val check = launch(start = CoroutineStart.UNDISPATCHED) {
            audio.withRoomFocus(AtomicBoolean()) { awaitCancellation() }
        }
        try {
            assertTrue(check.isActive)
            assertFalse(MediaController.withIdleMediaVolume { fail("Overlapping repair") })
            assertNull(audio.withRoomFocus(AtomicBoolean()) { fail("Overlapping check") })
        } finally {
            check.cancelAndJoin()
        }
        val request = ArgumentCaptor.forClass(AudioFocusRequest::class.java)
        verify(audio).requestAudioFocus(request.capture())
        verify(audio).abandonAudioFocusRequest(same(request.value))
        assertTrue(MediaController.withIdleMediaVolume {})
    }
}
