/* SPDX-License-Identifier: GPL-3.0-or-later */
package me.kavishdevar.librepods.presentation.screens.apple

import android.app.Application
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import me.kavishdevar.librepods.R
import me.kavishdevar.librepods.core.bluetooth.aacp.AACPManager
import me.kavishdevar.librepods.core.bluetooth.aacp.NoiseCheck
import me.kavishdevar.librepods.core.bluetooth.aacp.NoisePhase
import me.kavishdevar.librepods.core.bluetooth.aacp.RoomLevel
import me.kavishdevar.librepods.core.bluetooth.aacp.SplNoise
import me.kavishdevar.librepods.core.bluetooth.att.SilentModeResult
import me.kavishdevar.librepods.core.devices.AppleDevice
import me.kavishdevar.librepods.presentation.design.DesignSystem
import me.kavishdevar.librepods.presentation.design.LibrePodsTheme
import me.kavishdevar.librepods.utils.ListeningPhase
import me.kavishdevar.librepods.utils.RelativeListening
import me.kavishdevar.librepods.utils.TestQuietMode
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w360dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@LooperMode(LooperMode.Mode.PAUSED)
class HearingPreparationTest {
    @get:Rule val compose = createComposeRule()

    @Test fun repeatNoiseDoesNotHideDisagreementWithTheEstimate() {
        fun simulate(right: Boolean): RelativeListening.Ear {
            val ear = RelativeListening.Ear(right, kotlin.random.Random(if (right) 19 else 11))
            while (!ear.finished) {
                val probe = ear.probe
                val noisy = right && ear.repeating && probe.hz == 4000.0
                val heard = !probe.silent && probe.level >= (if (noisy) 17.0 else 5.0)
                ear.record(heard, noisy && !heard)
            }
            return ear
        }
        val left = simulate(false)
        val right = simulate(true)
        compose.setContent {
            LibrePodsTheme(designSystem = DesignSystem.Material) {
                Column(Modifier.verticalScroll(rememberScrollState())) { ListeningResults(left, right) }
            }
        }
        compose.onNodeWithText("Over 6 dB off", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("Noisy repeat", useUnmergedTree = true).assertExists()
    }

    @Test fun ringAcknowledgesDownImmediatelyWithoutDuplicatingOnRelease() {
        val taps = mutableListOf<Long>()
        compose.setContent {
            LibrePodsTheme(designSystem = DesignSystem.Apple) {
                ListeningTarget(Modifier, false, { taps += it }, { fail("Unexpected stop") })
            }
        }
        val target = compose.onNodeWithText("Left ear")
        val receipt = compose.onNodeWithText("Tap received", useUnmergedTree = true)
        receipt.assertDoesNotExist()
        compose.mainClock.autoAdvance = false
        target.performTouchInput { down(center) }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(64)
        assertEquals("Touch down must reach the response handler", 1, taps.size)
        receipt.assertIsDisplayed()
        compose.runOnIdle { assertEquals(1, taps.size) }
        compose.mainClock.advanceTimeBy(800)
        receipt.assertDoesNotExist()
        target.performTouchInput { up() }
        compose.runOnIdle { assertEquals(1, taps.size) }
        target.performTouchInput { click(center) }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(64)
        receipt.assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(2, taps.size)
            assertTrue(taps.last() > taps.first())
        }
    }

    @Test fun receiptClearsOnNoiseAndStopNeverSubmitsAResponse() {
        val stage = mutableStateOf(ListeningPhase.LISTENING)
        var taps = 0
        var stops = 0
        compose.setContent {
            LibrePodsTheme(designSystem = DesignSystem.Material) {
                ListeningTarget(Modifier, false, { taps++ }, { stops++ }, stage.value)
            }
        }
        val target = compose.onNodeWithText("Left ear")
        val receipt = compose.onNodeWithText("Tap received", useUnmergedTree = true)
        compose.mainClock.autoAdvance = false
        target.performTouchInput { click(center) }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(64)
        assertEquals(1, taps)
        receipt.assertIsDisplayed()
        compose.runOnIdle { stage.value = ListeningPhase.PAUSED_NOISE }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(64)
        receipt.assertDoesNotExist()
        target.assertHasNoClickAction().performTouchInput { click(center) }
        compose.runOnIdle { stage.value = ListeningPhase.LISTENING }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(64)
        receipt.assertDoesNotExist()
        compose.onNodeWithText("Stop").performClick()
        compose.runOnIdle {
            assertEquals(1, taps)
            assertEquals(1, stops)
        }
    }

    @Test fun assistiveClickAndKeyboardEachSubmitOneResponse() {
        val taps = mutableListOf<Long>()
        compose.setContent {
            LibrePodsTheme(designSystem = DesignSystem.Apple) {
                ListeningTarget(Modifier, true, { taps += it }, { fail("Unexpected stop") })
            }
        }
        val target = compose.onNodeWithText("Right ear")
        target.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        target.performSemanticsAction(SemanticsActions.OnClick) { assertTrue(it()) }
        compose.runOnIdle { assertEquals(1, taps.size) }
        target.performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        target.performKeyInput { keyDown(Key.Enter) }
        compose.runOnIdle { assertEquals(2, taps.size) }
        target.performKeyInput { keyUp(Key.Enter); keyDown(Key.Spacebar); keyUp(Key.Spacebar) }
        compose.runOnIdle { assertEquals(3, taps.size) }
    }

    @Test fun responseTargetOnlyAcceptsTapsDuringListeningAndStopIsAlwaysAvailable() {
        var taps = 0
        var stops = 0
        val phase = mutableStateOf(ListeningPhase.PREPARING)
        compose.setContent {
            LibrePodsTheme(designSystem = DesignSystem.Material) {
                ListeningTarget(Modifier, true, { taps++ }, { stops++ }, phase.value)
            }
        }
        for (stage in ListeningPhase.entries) {
            compose.runOnIdle { phase.value = stage }
            val label = compose.onNodeWithText("Right ear")
            if (stage == ListeningPhase.LISTENING) label.assertHasClickAction().performClick()
            else label.assertHasNoClickAction()
            compose.onNodeWithText("Stop").assertIsEnabled().performClick()
        }
        compose.runOnIdle {
            assertEquals(1, taps)
            assertEquals(ListeningPhase.entries.size, stops)
        }
    }

    @Test fun unsupportedVolumeReaderBlocksRoomAndFitUntilRetrySucceeds() {
        val device = mock(AppleDevice::class.java)
        var probes = 0
        compose.setContent {
            LibrePodsTheme(designSystem = DesignSystem.Material) {
                val scope = rememberCoroutineScope()
                val checks = remember { SealChecks(scope) { false } }
                HearingPreparation(device, 1L, checks, SealView.Ready,
                    startFit = { fail("Unexpected playback") }, stop = {}, next = {}, back = {},
                    readerAvailable = { ++probes > 1 })
            }
        }
        compose.onNodeWithText("Bluetooth volume unavailable").assertExists()
        compose.onNodeWithText("Continue").assertDoesNotExist()
        compose.onNodeWithText("Try again").performClick()
        compose.onNodeWithText("Before you begin").assertExists()
        compose.onNodeWithText("Continue").assertIsNotEnabled()
        assertEquals(2, probes)
    }

    @Test fun allThreeConfirmationsAreRequiredAndContinueDoesNotStartACheck() {
        val device = mock(AppleDevice::class.java)
        val aacp = mock(AACPManager::class.java)
        `when`(device.aacp).thenReturn(aacp)
        `when`(aacp.observeSplNoise(1L)).thenReturn(flowOf(SplNoise(service = 1, primaryRole = 1)))
        var starts = 0
        compose.setContent {
            LibrePodsTheme(designSystem = DesignSystem.Material) {
                val scope = rememberCoroutineScope()
                val checks = remember { SealChecks(scope) { starts++; false } }
                HearingPreparation(device, 1L, checks, SealView.Ready,
                    startFit = { fail("Unexpected playback") }, stop = {},
                    next = { fail("Skipped room and fit checks") }, back = {}, readerAvailable = { true })
            }
        }
        val proceed = compose.onNodeWithText("Continue")
        val statements = compose.onAllNodes(isToggleable()).assertCountEquals(3)
        proceed.assertIsNotEnabled()
        for (i in 0..2) statements[i].performScrollTo().performClick()
        for (i in 0..2) {
            proceed.assertIsEnabled()
            statements[i].performScrollTo().performClick()
            proceed.assertIsNotEnabled()
            statements[i].performClick()
        }
        proceed.assertIsEnabled().performClick()
        val check = compose.onNodeWithText(RuntimeEnvironment.getApplication().getString(R.string.noise_start))
        check.assertIsDisplayed().assertIsEnabled()
        assertEquals(0, starts)
        check.performClick()
        assertEquals(1, starts)
    }

    private val complete = NoiseCheck(NoisePhase.DONE, seconds = 19, varied = true,
        profileMatches = true, mode = SilentModeResult.RESTORED, finalRoom = RoomLevel.LOW)

    @Test fun discardingAPassedRoomCheckReleasesQuietMode() {
        val device = mock(AppleDevice::class.java)
        val aacp = mock(AACPManager::class.java)
        val app = RuntimeEnvironment.getApplication()
        val sensor = MutableStateFlow(SplNoise(service = 5, primaryRole = 1))
        `when`(device.context).thenReturn(app)
        `when`(device.aacp).thenReturn(aacp)
        `when`(aacp.observeSplNoise(1L)).thenReturn(sensor)
        runBlocking {
            `when`(device.checkNoise(anyLong(), any<SplNoise>() ?: SplNoise(),
                any<() -> Boolean>() ?: { false }, any<(NoiseCheck) -> Unit>() ?: {}))
                .thenReturn(complete, complete, complete.copy(finalRoom = RoomLevel.HIGH))
        }
        val quiet = object : TestQuietMode {
            var active = false
            override suspend fun begin(): Boolean { active = true; return true }
            override fun end() { active = false }
        }
        lateinit var dispatcher: OnBackPressedDispatcher
        compose.setContent {
            dispatcher = checkNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
            LibrePodsTheme(designSystem = DesignSystem.Material) {
                val scope = rememberCoroutineScope()
                val checks = remember { SealChecks(scope, quiet) { true } }
                HearingPreparation(device, 1L, checks, SealView.Ready,
                    startFit = { fail("Unexpected playback") }, stop = {}, next = {}, back = {},
                    readerAvailable = { true })
            }
        }
        val proceed = compose.onNodeWithText("Continue")
        val statements = compose.onAllNodes(isToggleable())
        for (i in 0..2) statements[i].performScrollTo().performClick()
        proceed.performClick()
        val start = compose.onNodeWithText(app.getString(R.string.noise_start))
        start.performClick()
        proceed.assertIsEnabled()
        compose.runOnIdle { assertTrue(quiet.active); sensor.value = sensor.value.copy(providerGeneration = 2L) }
        start.assertIsEnabled()
        compose.runOnIdle { assertFalse(quiet.active) }
        start.performClick()
        proceed.performClick()
        compose.onNodeWithText(app.getString(R.string.seal_start)).assertIsEnabled()
        compose.runOnIdle { assertTrue(quiet.active); dispatcher.onBackPressed() }
        start.assertIsEnabled()
        compose.runOnIdle { assertFalse(quiet.active) }
        start.performClick()
        val noisy = compose.onNodeWithText("It’s too noisy here")
        noisy.assertExists()
        compose.runOnIdle { sensor.value = sensor.value.copy(providerGeneration = 3L) }
        noisy.assertDoesNotExist()
        compose.onNodeWithText("The AirPods noise sensor changed. Check the room again.").assertExists()
    }

    @Test fun roomPassBelongsToTheProviderThatMeasuredIt() {
        val source = SplNoise(service = 5, primaryGeneration = 2L, primaryRole = 1, providerGeneration = 9L)
        assertTrue(complete.readyForFit(source, source.copy(received = 100L, ageMs = 50L)))
        assertFalse(complete.readyForFit(null, source))
        assertFalse(complete.readyForFit(source, SplNoise()))
        assertFalse(complete.readyForFit(source, source.copy(primaryGeneration = 3L)))
        assertFalse(complete.readyForFit(source, source.copy(primaryRole = 2)))
        assertFalse(complete.readyForFit(source, source.copy(service = 4)))
        assertFalse(complete.readyForFit(source, source.copy(providerGeneration = 10L)))
    }

    @Test fun onlyFreshLowAndModerateResultsQualify() {
        assertTrue(complete.readyForFit())
        assertTrue(complete.copy(finalRoom = RoomLevel.MODERATE).readyForFit())
        assertFalse(complete.copy(finalRoom = RoomLevel.HIGH).readyForFit())
        assertFalse(complete.copy(finalRoom = null).readyForFit())
        assertFalse(complete.copy(varied = false).readyForFit())
    }

    @Test fun quietRoomCannotOverrideIncompleteChecksOrUnverifiedCleanup() {
        for (phase in NoisePhase.entries - NoisePhase.DONE) {
            assertFalse(phase.name, complete.copy(phase = phase).readyForFit())
        }
        for (mode in SilentModeResult.entries - SilentModeResult.RESTORED) {
            assertFalse(mode.name, complete.copy(mode = mode).readyForFit())
        }
        assertFalse(complete.copy(mode = null).readyForFit())
        assertFalse(complete.copy(profileMatches = null).readyForFit())
        assertFalse(complete.copy(profileMatches = false).readyForFit())
    }
}
