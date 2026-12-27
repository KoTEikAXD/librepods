/* SPDX-License-Identifier: GPL-3.0-or-later */
package me.kavishdevar.librepods.presentation.screens.apple

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextReplacement
import me.kavishdevar.librepods.R
import me.kavishdevar.librepods.core.bluetooth.aacp.types.AudioSourceType
import me.kavishdevar.librepods.core.devices.AppleState
import me.kavishdevar.librepods.core.devices.SettingsReadStatus
import me.kavishdevar.librepods.presentation.design.DesignSystem
import me.kavishdevar.librepods.presentation.design.LibrePodsTheme
import me.kavishdevar.librepods.presentation.viewmodel.hearingEditorIdle
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
// Text selection owns a platform magnifier surface; use real rendering for its lifecycle.
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class HearingThresholdEntryTest {
    @get:Rule val compose = createComposeRule()
    private val value = mutableStateOf<Float?>(5f)
    private val session = mutableStateOf(7L)
    private val revision = mutableStateOf(0L)
    private val enabled = mutableStateOf(true)
    private val edits = mutableListOf<Float>()
    private fun field() = compose.onNodeWithContentDescription("Left 250Hz")
    private fun show() {
        compose.setContent {
            MaterialTheme {
                val focus = LocalFocusManager.current
                Column {
                    HearingThresholdField(value.value, session.value, revision.value, enabled.value, "Left 250Hz") {
                        edits += it
                        value.value = it
                    }
                    Button(onClick = { focus.clearFocus() }) { Text("Other control") }
                }
            }
        }
    }

    @Test fun typingAndOwnReadbackDoNotSendOrReplaceTheActiveText() {
        show()
        field().performClick().performTextReplacement("12,5")
        compose.runOnIdle { assertTrue(edits.isEmpty()); value.value = 3f }
        field().assertTextEquals("12,5").performImeAction()
        compose.runOnIdle { assertEquals(listOf(12.5f), edits) }
        compose.onNodeWithText("Other control").performClick()
        compose.runOnIdle { assertEquals("Done followed by focus loss commits only once", 1, edits.size) }
    }

    @Test fun onlyCompleteFiniteInRangeValuesCommit() {
        show()
        for (invalid in listOf("", "-", ".", "12.", "-,", "--1", "NaN", "Infinity", "-11", "91",
            "-10.0000001", "90.0000001")) {
            field().performClick().performTextReplacement(invalid)
            field().performImeAction()
            field().assertTextEquals("5.0")
        }
        compose.runOnIdle { assertTrue(edits.isEmpty()) }
        for (valid in listOf("-10", "−7,5", "-.5", "0", "90")) {
            field().performClick().performTextReplacement(valid)
            field().performImeAction()
        }
        compose.runOnIdle { assertEquals(listOf(-10f, -7.5f, -.5f, 0f, 90f), edits) }
    }

    @Test fun focusLossSettlesAValidValueOnceWithoutAnApplyButton() {
        show()
        field().performClick().performTextReplacement("-2.5")
        compose.onNodeWithText("Other control").performClick()
        compose.runOnIdle { assertEquals(listOf(-2.5f), edits) }
        for (unchanged in listOf("-2,50", "", "-")) {
            field().performClick().performTextReplacement(unchanged)
            compose.onNodeWithText("Other control").performClick()
            field().assertTextEquals("-2.5")
        }
        compose.runOnIdle { assertEquals(listOf(-2.5f), edits) }
        compose.onNodeWithText("Apply").assertDoesNotExist()
    }

    @Test fun newSessionRevisionOrLostEligibilityDiscardsUnsettledText() {
        show()
        field().performClick().performTextReplacement("25")
        compose.runOnIdle { session.value++; value.value = 8f }
        field().assertTextEquals("8.0").performImeAction()
        field().performClick().performTextReplacement("35")
        compose.runOnIdle { revision.value++; value.value = 9f }
        field().assertTextEquals("9.0").performImeAction()
        field().performClick().performTextReplacement("45")
        compose.runOnIdle { enabled.value = false }
        compose.onNodeWithText("Other control").performClick()
        compose.runOnIdle { assertTrue(edits.isEmpty()) }
    }

    @Test fun hearingEditorReleasesOwnershipUntilTheRestoreIsVerified() {
        val idle = AppleState(controlSession = 7L)
        assertTrue(idle.hearingEditorIdle())
        assertFalse(idle.copy(controlSession = 0).hearingEditorIdle())
        assertFalse(idle.copy(hearingRestoreUnconfirmed = true).hearingEditorIdle())
        assertFalse(idle.copy(audioSource = idle.audioSource.copy(type = AudioSourceType.CALL)).hearingEditorIdle())
        assertFalse(idle.copy(recordingState = idle.recordingState.copy(isRecording = true)).hearingEditorIdle())
        assertFalse(idle.copy(microphoneState = idle.microphoneState.copy(isActive = true)).hearingEditorIdle())
    }

    @Test fun aPartialRestoreOrMissingReadCannotSupplyTheCurrentCurveForImport() {
        val state = AppleState(controlSession = 4, hearingAidData = record(),
            hearingAidReadStatus = SettingsReadStatus.AVAILABLE)
        assertArrayEquals(state.hearingAidData, state.currentFitting())
        assertNull(state.copy(controlSession = 0).currentFitting())
        assertNull(state.copy(hearingRestoreUnconfirmed = true).currentFitting())
        for (status in SettingsReadStatus.entries - SettingsReadStatus.AVAILABLE)
            assertNull(state.copy(hearingAidReadStatus = status).currentFitting())
    }

    @Test fun thresholdEditorFollowsReadStatusAndHidesUnavailableOrDisconnectedData() {
        val status = mutableStateOf(SettingsReadStatus.WAITING)
        val connected = mutableStateOf(true)
        val data = mutableStateOf(byteArrayOf())
        compose.setContent {
            LibrePodsTheme(designSystem = DesignSystem.Apple) {
                UpdateHearingTestScreen(data.value, session = 1, enabled = true, readStatus = status.value,
                    connected = connected.value, navigateBack = null, onEdit = { fail("Unexpected edit") })
            }
        }
        fun message(id: Int) = compose.onNodeWithText(RuntimeEnvironment.getApplication().getString(id)).assertExists()
        message(R.string.settings_waiting)
        field().assertDoesNotExist()
        compose.runOnIdle { status.value = SettingsReadStatus.READING }
        message(R.string.hearing_modes_unknown)
        compose.runOnIdle { status.value = SettingsReadStatus.UNAVAILABLE }
        message(R.string.accommodations_unavailable)
        field().assertDoesNotExist()
        compose.runOnIdle { status.value = SettingsReadStatus.AVAILABLE; data.value = record() }
        field().assertExists()
        compose.runOnIdle { connected.value = false }
        message(R.string.settings_connect_airpods)
        field().assertDoesNotExist()
    }

    @Test fun partialRestoreHidesStaleThresholdsAndExplainsHowToRecover() {
        val partial = mutableStateOf(true)
        val application = RuntimeEnvironment.getApplication()
        val warning = application.getString(R.string.hearing_backup_partial)
        val instruction = application.getString(R.string.hearing_test_value_instruction)
        compose.setContent {
            LibrePodsTheme(designSystem = DesignSystem.Material) {
                UpdateHearingTestScreen(data = record(), session = session.value, enabled = true,
                    restoreUnconfirmed = partial.value, navigateBack = null,
                    onEdit = { fail("Opening the editor must not change the AirPods") })
            }
        }
        compose.onNodeWithText(warning).assertExists()
        compose.onNodeWithText(instruction).assertDoesNotExist()
        field().assertDoesNotExist()
        compose.runOnIdle { session.value++; partial.value = false }
        compose.onNodeWithText(warning).assertDoesNotExist()
        compose.onNodeWithText(instruction).assertExists()
        field().assertExists()
    }

    @Test fun enrolledSignedProfileAcceptsAnEditWithoutChangingTheOtherEar() {
        val signed = record().also { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putFloat(4, -7.5f) }
        val writes = mutableListOf<ByteArray>()
        compose.setContent {
            LibrePodsTheme(designSystem = DesignSystem.Material) {
                UpdateHearingTestScreen(data = signed, session = 1, enabled = true, navigateBack = null,
                    onEdit = { edit -> writes += checkNotNull(edit(signed)) })
            }
        }
        field().assertTextEquals("-7.5")
        val application = RuntimeEnvironment.getApplication()
        compose.onNodeWithText(application.getString(R.string.hearing_test_value_instruction)).assertExists()
        compose.onNodeWithText(application.getString(R.string.hearing_settings_read_only)).assertDoesNotExist()
        compose.runOnIdle { assertTrue(writes.isEmpty()) }
        val right = compose.onNodeWithContentDescription("Right 250Hz")
        right.performClick().performTextReplacement("-10")
        right.performImeAction()
        compose.runOnIdle {
            val expected = signed.copyOf().also {
                it[2] = 0x64
                ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putFloat(52, -10f)
            }
            assertArrayEquals(expected, writes.single())
        }
    }

    @Test fun anUnenrolledSignedProfileRemainsReadOnlyForBothEars() {
        val signed = record().also {
            it[1] = 0
            ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putFloat(4, -7.5f)
        }
        compose.setContent {
            LibrePodsTheme(designSystem = DesignSystem.Material) {
                UpdateHearingTestScreen(data = signed, session = 1, enabled = true, navigateBack = null,
                    onEdit = { fail("A read-only profile cannot start an edit") })
            }
        }
        field().assertTextEquals("-7.5")
        val application = RuntimeEnvironment.getApplication()
        compose.onNodeWithText(application.getString(R.string.hearing_settings_read_only)).assertExists()
        compose.onNodeWithText(application.getString(R.string.hearing_test_value_instruction)).assertDoesNotExist()
        assertNull(updateHearingThreshold(signed, 0, true, 0f))
        assertNull(updateHearingThreshold(signed, 7, false, 10f))
    }

    @Test fun aBandEditPreservesEveryOtherBandAndAdjustmentByte() {
        val baseline = record()
        for (left in listOf(true, false)) for (band in 0..7) {
            val updated = updateHearingThreshold(baseline, band, left, -7.5f)!!
            val offset = (if (left) 4 else 52) + band * 4
            assertEquals(-7.5f, ByteBuffer.wrap(updated).order(ByteOrder.LITTLE_ENDIAN).getFloat(offset), 0f)
            for (index in baseline.indices) if (index != 2 && index !in offset until offset + 4)
                assertEquals("Untouched byte $index", baseline[index], updated[index])
            assertEquals(0x64.toByte(), updated[2])
        }
        assertArrayEquals(record(), baseline)
        assertNull(updateHearingThreshold(baseline, -1, true, 2f))
        assertNull(updateHearingThreshold(baseline, 8, true, 2f))
        assertNull(updateHearingThreshold(baseline, 0, true, 0f))
        assertNull(updateHearingThreshold(baseline, 0, false, 10f))
        assertNull(updateHearingThreshold(baseline, 0, true, Float.NaN))
        assertNull(updateHearingThreshold(baseline, 0, true, Float.NEGATIVE_INFINITY))
        assertNull(updateHearingThreshold(baseline, 0, true, -10.01f))
        assertNull(updateHearingThreshold(baseline, 0, true, 91f))
        assertNull(updateHearingThreshold(baseline.copyOf(103), 0, true, 2f))
    }

    private fun record() = ByteArray(104).also {
        byteArrayOf(2, 2, 0x60, 0).copyInto(it)
        val data = ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN)
        for (band in 0..7) { data.putFloat(4 + band * 4, band.toFloat()); data.putFloat(52 + band * 4, 10f + band) }
        data.putFloat(4, -0f)
        data.putFloat(36, -.25f); data.putFloat(84, .15f)
        data.putFloat(40, -.5f); data.putFloat(88, .75f)
        data.putFloat(44, 1f); data.putFloat(92, 0f)
        data.putFloat(48, .3f); data.putFloat(96, .7f); data.putFloat(100, .4f)
    }
}
