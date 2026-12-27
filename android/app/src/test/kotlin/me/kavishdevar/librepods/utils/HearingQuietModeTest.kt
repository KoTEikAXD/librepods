/* SPDX-License-Identifier: GPL-3.0-or-later */
package me.kavishdevar.librepods.utils

import android.app.AlarmManager
import android.app.Application
import android.app.AutomaticZenRule
import android.app.NotificationManager
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.SystemClock
import android.service.notification.Condition
import android.service.notification.ZenPolicy
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers
import org.mockito.Mockito
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class HearingQuietModeTest {
    private val manager = Mockito.mock(NotificationManager::class.java)
    private val mode = HearingQuietMode(RuntimeEnvironment.getApplication(), manager)
    private val changes = mutableListOf<Int>()
    private var state = Condition.STATE_FALSE
    private var saved: AutomaticZenRule? = null
    private val app = RuntimeEnvironment.getApplication()
    private val alarms = shadowOf(checkNotNull(app.getSystemService(AlarmManager::class.java)))

    // Consume a one-shot alarm before handing its intent to a fresh receiver owner.
    @Suppress("DEPRECATION")
    private fun takeTimeout(): Intent {
        val alarm = checkNotNull(alarms.nextScheduledAlarm)
        assertTrue(alarms.scheduledAlarms.isEmpty())
        return Intent(shadowOf(checkNotNull(alarm.operation)).savedIntent)
    }

    private fun grant() {
        Mockito.`when`(manager.isNotificationPolicyAccessGranted).thenReturn(true)
        Mockito.`when`(manager.automaticZenRules).thenAnswer {
            saved?.let { mapOf("owned" to it) } ?: emptyMap<String, AutomaticZenRule>()
        }
        Mockito.`when`(manager.addAutomaticZenRule(ArgumentMatchers.any())).thenAnswer {
            saved = it.getArgument(0)
            "owned"
        }
        Mockito.`when`(manager.getAutomaticZenRule("owned")).thenAnswer { saved }
        Mockito.`when`(manager.getAutomaticZenRuleState("owned")).thenAnswer { state }
        Mockito.doAnswer {
            val condition = it.getArgument<Condition>(1)
            assertEquals(saved?.conditionId, condition.id)
            state = condition.state
            changes.add(state)
            null
        }.`when`(manager).setAutomaticZenRuleState(ArgumentMatchers.eq("owned"), ArgumentMatchers.any())
    }

    @Test fun oneAppRuleCoversAllStagesAndLeavesTheGlobalFilterAlone() = runBlocking {
        grant()
        repeat(4) { assertTrue(mode.begin()) }
        assertEquals(listOf(Condition.STATE_TRUE), changes)
        val rule = checkNotNull(saved)
        val policy = checkNotNull(rule.zenPolicy)
        assertEquals(NotificationManager.INTERRUPTION_FILTER_PRIORITY, rule.interruptionFilter)
        assertEquals(ZenPolicy.STATE_ALLOW, policy.priorityCategoryMedia)
        assertEquals(ZenPolicy.STATE_ALLOW, policy.priorityCategoryAlarms)
        assertEquals(ZenPolicy.STATE_DISALLOW, policy.priorityCategoryCalls)
        assertEquals(ZenPolicy.STATE_DISALLOW, policy.visualEffectPeek)
        mode.end()
        mode.end()
        assertEquals(listOf(Condition.STATE_TRUE, Condition.STATE_FALSE), changes)
        Mockito.verify(manager, Mockito.never()).setInterruptionFilter(ArgumentMatchers.anyInt())
    }

    @Test fun missingAccessUsesFocusOnlyAndAnAlreadyActiveRuleIsLeftAlone() = runBlocking {
        assertTrue(mode.begin())
        mode.end()
        Mockito.verify(manager, Mockito.never()).addAutomaticZenRule(ArgumentMatchers.any())
        grant()
        assertTrue(mode.begin())
        mode.end()
        changes.clear()
        state = Condition.STATE_TRUE
        assertTrue(mode.begin())
        mode.end()
        assertTrue(changes.isEmpty())
        saved?.isEnabled = false
        assertFalse(mode.begin())
        assertTrue(changes.isEmpty())
    }

    @Test fun cancellationDuringRuleLookupCannotTakeOverAnotherScreensLease() = runBlocking {
        grant()
        assertTrue(mode.begin())
        val obsolete = HearingQuietMode(RuntimeEnvironment.getApplication(), manager)
        val job = launch(start = CoroutineStart.LAZY) {
            try {
                obsolete.begin()
            } finally {
                obsolete.end()
            }
        }
        Mockito.`when`(manager.automaticZenRules).thenAnswer {
            job.cancel()
            mapOf("owned" to checkNotNull(saved))
        }
        job.join()
        assertTrue(job.isCancelled)
        assertEquals(listOf(Condition.STATE_TRUE), changes)
        mode.end()
        assertEquals(listOf(Condition.STATE_TRUE, Condition.STATE_FALSE), changes)
    }

    @Test fun timeoutOnlyReleasesOurHearingRule() = runBlocking {
        grant()
        assertTrue(mode.begin())
        val preferences = app.getSharedPreferences("hearing_quiet_lease", 0)
        fun token() = checkNotNull(preferences.getString("owned", null))
        val original = token()
        val replacement = HearingQuietMode(app, manager)
        assertTrue(replacement.begin())
        val current = token()
        assertNotEquals(original, current)
        mode.end()
        replacement.expire("different", current)
        replacement.expire("owned", original)
        assertEquals(Condition.STATE_TRUE, state)
        replacement.expire("owned", current)
        assertEquals(Condition.STATE_FALSE, state)
        assertTrue(replacement.begin())
        assertEquals(Condition.STATE_TRUE, state)
        replacement.end()
        assertEquals(Condition.STATE_FALSE, state)
    }

    @Test fun failedTimeoutRetriesAfterTheOriginalAlarmHasBeenConsumed() = runBlocking {
        grant()
        assertTrue(mode.begin())
        Mockito.`when`(manager.getAutomaticZenRule("owned"))
            .thenThrow(IllegalStateException("Service unavailable")).thenReturn(saved)
        val first = takeTimeout()
        val now = SystemClock.elapsedRealtime()
        HearingQuietMode(app, manager).onTimeout(first)
        assertEquals(Condition.STATE_TRUE, state)
        assertEquals(now + 60_000L, alarms.scheduledAlarms.single().triggerAtMs)
        val retry = takeTimeout()
        assertEquals(first.data, retry.data)
        HearingQuietMode(app, manager).onTimeout(retry)
        assertEquals(listOf(Condition.STATE_TRUE, Condition.STATE_FALSE), changes)
        assertTrue(alarms.scheduledAlarms.isEmpty())
    }

    @Test fun timeoutNeverLoopsOrRetriesAccessDenial() = runBlocking {
        grant()
        assertTrue(mode.begin())
        Mockito.`when`(manager.getAutomaticZenRule("owned"))
            .thenThrow(IllegalStateException(), IllegalStateException(), SecurityException()).thenReturn(saved)
        mode.onTimeout(takeTimeout())
        mode.onTimeout(takeTimeout())
        assertTrue(alarms.scheduledAlarms.isEmpty())
        assertTrue(mode.begin())
        mode.onTimeout(takeTimeout())
        assertTrue(alarms.scheduledAlarms.isEmpty())
        assertEquals(listOf(Condition.STATE_TRUE), changes)
        mode.end()
        assertEquals(Condition.STATE_FALSE, state)
    }

    @Test fun replacementStageCancelsRetryAndIgnoresLateDelivery() = runBlocking {
        grant()
        assertTrue(mode.begin())
        Mockito.`when`(manager.getAutomaticZenRule("owned"))
            .thenThrow(IllegalStateException()).thenReturn(saved)
        val first = takeTimeout()
        mode.onTimeout(first)
        assertEquals(1, alarms.scheduledAlarms.size)
        val next = HearingQuietMode(app, manager)
        assertTrue(next.begin())
        val alarm = alarms.scheduledAlarms.single()
        mode.onTimeout(first)
        assertSame(alarm, alarms.scheduledAlarms.single())
        assertEquals(listOf(Condition.STATE_TRUE), changes)
        next.end()
        assertEquals(Condition.STATE_FALSE, state)
        assertTrue(alarms.scheduledAlarms.isEmpty())
    }

    @Test fun failedLeaseRefreshStillLetsTheCurrentOwnerReleaseQuietMode() = runBlocking {
        grant()
        val preferences = app.getSharedPreferences("hearing_quiet_lease", 0)
        var failWrite = true
        val storage = object : SharedPreferences by preferences {
            override fun edit(): SharedPreferences.Editor {
                val editor = preferences.edit()
                if (!failWrite) return editor
                return object : SharedPreferences.Editor by editor {
                    override fun putString(key: String, value: String?) = apply { editor.putString(key, value) }
                    override fun commit(): Boolean {
                        // Android publishes to memory before reporting a disk failure.
                        editor.apply()
                        return false
                    }
                }
            }
        }
        val context = object : ContextWrapper(app) {
            override fun getApplicationContext() = this
            override fun getSharedPreferences(name: String, mode: Int) = storage
        }
        val owner = HearingQuietMode(context, manager)
        assertFalse(owner.begin())
        assertFalse(preferences.contains("owned"))
        assertTrue(changes.isEmpty())
        assertTrue(alarms.scheduledAlarms.isEmpty())
        failWrite = false
        assertTrue(owner.begin())
        val alarm = alarms.scheduledAlarms.single()
        val token = checkNotNull(preferences.getString("owned", null))
        failWrite = true
        assertFalse(owner.begin())
        assertSame(alarm, alarms.scheduledAlarms.single())
        assertEquals(token, preferences.getString("owned", null))
        owner.end()
        assertEquals(listOf(Condition.STATE_TRUE, Condition.STATE_FALSE), changes)
        assertFalse(preferences.contains("owned"))
        assertTrue(alarms.scheduledAlarms.isEmpty())
    }

    @Test fun losingFocusRevokesVolumeControlBeforeStoppingAndRegainCannotResume() = runBlocking {
        val audio = checkNotNull(RuntimeEnvironment.getApplication().getSystemService(AudioManager::class.java))
        val route = HearingPlaybackRoute().apply { confirmed = true }
        var stopped = false
        val request = hearingFocus(AudioAttributes.Builder().build(), route.interrupted) {
            assertTrue(route.interrupted.get())
            stopped = true
        }
        var level = 16
        val volume = SealTestVolume(level, 25, { level.takeIf { route.accepts(true) } }) { level = it }
        audio.requestAudioFocus(request)
        try {
            volume.prepare(0)
            assertEquals(12, level)
            val listener = shadowOf(audio).lastAudioFocusRequest.listener
            listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
            listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
            assertTrue(stopped)
            assertFalse(volume.restore())
            assertEquals(12, level)
        } finally {
            audio.abandonAudioFocusRequest(request)
        }
    }

    @Test fun exclusiveRoomFocusIsReleasedOnFailureAndDenialNeverRunsTheCheck() = runBlocking<Unit> {
        val request = hearingFocus(AudioAttributes.Builder().build(), AtomicBoolean())
        assertEquals(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE, request.focusGain)
        assertTrue(request.willPauseWhenDucked())
        val audio = Mockito.mock(AudioManager::class.java)
        Mockito.`when`(audio.mode).thenReturn(AudioManager.MODE_NORMAL)
        Mockito.`when`(audio.requestAudioFocus(ArgumentMatchers.any(AudioFocusRequest::class.java)))
            .thenReturn(AudioManager.AUDIOFOCUS_REQUEST_FAILED, AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
            .thenThrow(IllegalStateException("Focus service unavailable"))
        assertNull(audio.withRoomFocus(AtomicBoolean(true)) { fail("Already stopped") })
        assertNull(audio.withRoomFocus(AtomicBoolean()) { fail("Unexpected check") })
        val failure = runCatching { audio.withRoomFocus(AtomicBoolean()) { error("Interrupted") } }
        assertEquals("Interrupted", failure.exceptionOrNull()?.message)
        val denied = runCatching { audio.withRoomFocus(AtomicBoolean()) { fail("Unexpected check") } }
        assertEquals("Focus service unavailable", denied.exceptionOrNull()?.message)
        val requested = ArgumentCaptor.forClass(AudioFocusRequest::class.java)
        Mockito.verify(audio, Mockito.times(3)).requestAudioFocus(requested.capture())
        for (focus in requested.allValues) Mockito.verify(audio).abandonAudioFocusRequest(ArgumentMatchers.same(focus))
    }
}
