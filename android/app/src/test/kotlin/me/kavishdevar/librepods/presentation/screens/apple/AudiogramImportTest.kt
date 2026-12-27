/* SPDX-License-Identifier: GPL-3.0-or-later */
package me.kavishdevar.librepods.presentation.screens.apple

import android.app.Application
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import me.kavishdevar.librepods.R
import me.kavishdevar.librepods.presentation.design.DesignSystem
import me.kavishdevar.librepods.presentation.design.LibrePodsTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@LooperMode(LooperMode.Mode.PAUSED)
class AudiogramImportTest {
    @get:Rule val compose = createComposeRule()

    @Test fun onlyChangedPointsAreReplacedAndThePreviewKeepsPdfRoundingOutOfTheWrite() {
        val ear = AudiogramEar(audiogramHz.associateWith { 5f }, fromPdf = true)
        val previous = FloatArray(8) { 5.00002f }.also { it[4] = -9f }
        val thresholds = ear.thresholds(previous)
        assertEquals(1, ear.differences(previous))
        assertEquals(-9f, previous[4])
        assertArrayEquals(previous.copyOf().apply { this[4] = 5f }, thresholds, 0f)
        val manual = AudiogramEar(audiogramHz.associateWith { 5f })
        assertArrayEquals(FloatArray(8) { 5f }, manual.thresholds(previous), 0f)
    }

    @Test fun applyingNeedsFreshReviewAndExplicitConfirmationAndCannotBeRepeatedAfterAnUncertainWrite() {
        val baseline = ByteArray(104).also { byteArrayOf(2, 2, 0x60, 0).copyInto(it) }
        val fitted = mutableStateOf(baseline)
        val draft = readAudiogram(ChartFixture.pdf().inputStream())
        var writes = 0
        val busy = mutableListOf<Boolean>()
        compose.setContent {
            LibrePodsTheme(designSystem = DesignSystem.Material) {
                Column {
                    AudiogramActions(draft, fitted.value, { _, snapshot ->
                        assertNotSame(fitted.value, snapshot)
                        AudiogramReviewResult(R.string.audiogram_saved, AudiogramConfirmation(1, 2, false) {
                            writes++
                            R.string.audiogram_partial
                        })
                    }) { busy.add(it) }
                }
            }
        }
        fun checkProfile() = compose.onNodeWithText("Check profile and back up").performClick()
        fun applyButton() = compose.onNodeWithText("Apply to AirPods")
        applyButton().assertDoesNotExist()
        checkProfile()
        compose.onNodeWithText("† Apple flagged", substring = true).assertExists()
        compose.onNodeWithText("Differences out of 8 · Left 1 · Right 2").assertExists()
        compose.onNodeWithText("Cancel").performClick()
        applyButton().assertDoesNotExist()
        checkProfile()
        compose.runOnIdle { fitted.value = baseline.copyOf().also { it[4] = 1 } }
        applyButton().assertDoesNotExist()
        checkProfile()
        compose.runOnIdle { assertEquals(0, writes) }
        applyButton().performClick()
        compose.runOnIdle { fitted.value = baseline.copyOf() }
        compose.onNodeWithText("The write could not be verified", substring = true).assertExists()
        applyButton().assertDoesNotExist()
        compose.onNodeWithText("Check profile and back up").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(1, writes)
            assertEquals(List(4) { listOf(true, false) }.flatten(), busy)
        }
    }

    @Test fun matchingReadbackDoesNotOfferAWriteOrAnotherBackup() {
        val draft = readAudiogram(EXAMPLE_AUDIOGRAM.byteInputStream())
        val fitted = mutableStateOf(ByteArray(104).also { byteArrayOf(2, 2, 0x60, 0).copyInto(it) })
        compose.setContent {
            LibrePodsTheme(designSystem = DesignSystem.Apple) {
                Column {
                    AudiogramActions(draft, fitted.value, { _, _ ->
                        AudiogramReviewResult(R.string.audiogram_matches_saved)
                    }) {}
                }
            }
        }
        compose.onNodeWithText("Check profile and back up").performClick()
        compose.onNodeWithText("All 16 thresholds match.", substring = true).assertExists()
        compose.onNodeWithText("Apply to AirPods").assertDoesNotExist()
        compose.onNodeWithText("Check profile and back up").assertDoesNotExist()
        compose.runOnIdle { fitted.value = fitted.value.copyOf().also { it[4] = 1 } }
        compose.onNodeWithText("All 16 thresholds match.", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Check profile and back up").assertExists()
        compose.onNodeWithText("Apply to AirPods").assertDoesNotExist()
    }

    @Test fun sixFrequencyImportKeepsBothEarsIndependentAndMarksOnlyGaps() {
        val draft = readAudiogram(("\uFEFF" + EXAMPLE_AUDIOGRAM).byteInputStream())
        assertEquals(-5f, draft.left[250])
        assertEquals(22.5f, draft.left[3000])
        assertTrue(draft.left.estimated(3000))
        assertEquals(25f, draft.right[3000])
        assertFalse(draft.right.estimated(3000))
        assertEquals(27.5f, draft.left[6000])
        assertEquals(40f, draft.right[6000])
        assertTrue(draft.right.estimated(6000))
    }

    @Test fun jsonAcceptsDecimalsAndExponentsButRequiresDigitsAfterTheDecimalPoint() {
        fun read(token: String) = readAudiogram(EXAMPLE_AUDIOGRAM.replace("-5", token).byteInputStream())
        assertEquals(-1.25f, read("-1.25").left[250])
        assertEquals(15f, read("1.5E+1").left[250])
        assertEquals(.3f, read("3e-1").left[250])
        for (invalid in listOf("1.", "1.e1", "-0.")) {
            assertThrows(Exception::class.java) { read(invalid) }
        }
    }

    @Test fun unsafeOrAmbiguousDocumentsAreRejectedAsAWhole() {
        for (bad in listOf(
            EXAMPLE_AUDIOGRAM.replace("dB HL", "dB SPL"),
            EXAMPLE_AUDIOGRAM.replace("\"left\"", "\"right\""),
            EXAMPLE_AUDIOGRAM.replace("\"250\": -5", "\"250\": 2, \"250\": -5"),
            EXAMPLE_AUDIOGRAM.replace("\"250\": -5, ", ""),
            EXAMPLE_AUDIOGRAM.replace("\"250\"", "\"255\""),
            EXAMPLE_AUDIOGRAM.replace("-5", "90.00000001"),
            EXAMPLE_AUDIOGRAM.replace("-5", "-11"),
            EXAMPLE_AUDIOGRAM.replace("-5", "null"),
            EXAMPLE_AUDIOGRAM.replace("-5", "\"15\""),
            EXAMPLE_AUDIOGRAM.replace("-5", "1e300"),
            EXAMPLE_AUDIOGRAM.replace("-5", "1e-300"),
            EXAMPLE_AUDIOGRAM.replace("-5", "NaN"),
            EXAMPLE_AUDIOGRAM.replace("-5", "[]"),
            EXAMPLE_AUDIOGRAM.replaceFirst("{", """{"extra":true,"""),
            EXAMPLE_AUDIOGRAM + "{}",
            EXAMPLE_AUDIOGRAM.padEnd(65537)
        )) {
            assertNotEquals(EXAMPLE_AUDIOGRAM, bad)
            assertThrows(Exception::class.java) { readAudiogram(bad.byteInputStream()) }
        }
        assertThrows(Exception::class.java) {
            readAudiogram((byteArrayOf(-1) + EXAMPLE_AUDIOGRAM.toByteArray()).inputStream())
        }
    }

    @Test fun manualDraftPreservesNegativesZeroAndDecimalCommas() {
        val fields = audiogramHz.associateWith { "5" }.toMutableMap()
        fields[250] = "-10"
        fields[2000] = "−2,5"
        fields[3000] = ""
        fields[6000] = "0"
        fields[8000] = "90"
        val ear = requireNotNull(manualEar(fields))
        assertEquals(-10f, ear[250])
        assertEquals(1.25f, ear[3000])
        assertEquals(0f, ear[6000])
        assertFalse(ear.estimated(6000))
        assertEquals(90f, ear[8000])
        for (bad in listOf("-", "1e4", "12.", "+20", "Infinity", "90.1", "≤10", "20+")) {
            fields[3000] = bad
            assertNull(manualEar(fields))
        }
        fields.remove(3000)
        fields.remove(4000)
        assertNull(manualEar(fields))
    }

    @Test fun previewReportsSignedChangesAgainstEachEarWithoutChangingTheProfile() {
        val fitted = ByteArray(104)
        byteArrayOf(2, 2, 0x60, 0).copyInto(fitted)
        ByteBuffer.wrap(fitted).order(ByteOrder.LITTLE_ENDIAN)
            .putFloat(4, -10f).putFloat(52, 10f).putFloat(56, 15f).putFloat(100, .25f)
        val original = fitted.copyOf()
        compose.setContent {
            LibrePodsTheme(designSystem = DesignSystem.Material) {
                AudiogramImportScreen(fitted) {}
            }
        }
        compose.onNodeWithText("Try an example").performScrollTo().performClick()
        compose.onNodeWithText("Compare with AirPods").performScrollTo().performClick()
        compose.onNodeWithText("Differences out of 8 · Left 8 · Right 6").assertExists()
        compose.onNodeWithText("-5 (-10)").assertExists()
        compose.onNodeWithText("+22.5 dB").assertExists()
        compose.onNodeWithText("Hide AirPods values").performScrollTo().performClick()
        compose.onNodeWithText("+22.5 dB").assertDoesNotExist()
        compose.onNodeWithText("-5").assertExists()
        compose.runOnIdle { assertArrayEquals(original, fitted) }
    }

    @Test fun decimalDeltasRespectTheDisplayedSignAndDoNotRoundTinyChangesToZero() {
        assertNull(thresholdDifference(-0f, 0f))
        assertEquals("+0.1 dB", thresholdDifference(30.2f, 30.1f))
        assertEquals("-0.1 dB", thresholdDifference(-5.1f, -5f))
        assertEquals("+0.000001 dB", thresholdDifference(-5f, -5.000001f))
    }

    @Test fun rtlFrequencyTicksIncreaseInTheSameDirectionAsThePlottedPoints() {
        val draft = readAudiogram(EXAMPLE_AUDIOGRAM.byteInputStream())
        compose.setContent {
            LibrePodsTheme(designSystem = DesignSystem.Material) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        AudiogramReview(draft, null, example = true)
                    }
                }
            }
        }
        // The labels below 1 kHz also occur in the data table.
        val positions = listOf("1k", "2k", "4k", "8k Hz").map {
            compose.onNodeWithText(it).fetchSemanticsNode().boundsInRoot.center.x
        }
        assertTrue(positions.zipWithNext().all { (a, b) -> a < b })
    }

    @Test fun pdfReviewShowsNoiseFlagsAndKeepsTheSignedBaselineUntouched() {
        val draft = readAudiogram(ChartFixture.pdf().inputStream())
        val fitted = ByteArray(104)
        byteArrayOf(2, 2, 0x60, 0).copyInto(fitted)
        val buffer = ByteBuffer.wrap(fitted).order(ByteOrder.LITTLE_ENDIAN)
        ChartFixture.left.forEachIndexed { index, db -> buffer.putFloat(4 + 4 * index, db) }
        ChartFixture.right.forEachIndexed { index, db -> buffer.putFloat(52 + 4 * index, db) }
        buffer.putFloat(4, -2.25002f)
        val original = fitted.copyOf()
        compose.setContent {
            LibrePodsTheme(designSystem = DesignSystem.Apple) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    AudiogramReview(draft, fitted, example = false)
                }
            }
        }
        compose.onNodeWithText("-2.25†").assertExists()
        compose.onNodeWithText("† Apple flagged", substring = true).assertExists()
        compose.onNodeWithText("* Estimated", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Compare with AirPods").performScrollTo().performClick()
        compose.onNodeWithText("Differences out of 8 · Left 0 · Right 0").assertExists()
        compose.onNodeWithText("-2.25† (-2.25)").assertExists()
        compose.onNodeWithText("Apply").assertDoesNotExist()
        compose.runOnIdle { assertArrayEquals(original, fitted) }
    }

    @Test fun reviewingAndClosingTheExamplePreservesTheExistingProfile() {
        val fitted = ByteArray(104)
        byteArrayOf(2, 2, 0x60, 0).copyInto(fitted)
        val before = fitted.copyOf()
        var closed = false
        compose.setContent {
            LibrePodsTheme(designSystem = DesignSystem.Apple) {
                AudiogramImportScreen(fitted) { closed = true }
            }
        }
        compose.onNodeWithText("Try an example").performScrollTo().performClick()
        compose.onNodeWithText("Example audiogram").assertExists()
        compose.onNodeWithText("22.5*").assertExists()
        compose.onNodeWithText("Check profile and back up").assertDoesNotExist()
        compose.onNodeWithText("Compare with AirPods").performScrollTo().performClick()
        compose.onNodeWithText("22.5* (0)").assertExists()
        compose.onNodeWithText("Apply").assertDoesNotExist()
        compose.onNodeWithText("Close preview").performScrollTo().performClick()
        compose.runOnIdle {
            assertTrue(closed)
            assertArrayEquals(before, fitted)
        }
    }
}
