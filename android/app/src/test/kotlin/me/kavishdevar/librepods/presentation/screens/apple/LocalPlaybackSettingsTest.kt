package me.kavishdevar.librepods.presentation.screens.apple

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.foundation.background
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import me.kavishdevar.librepods.core.devices.AppleSettings
import me.kavishdevar.librepods.presentation.components.apple.audioSettingsSection
import me.kavishdevar.librepods.presentation.components.apple.connectionSettingsSection
import me.kavishdevar.librepods.presentation.components.apple.conversationPlaybackSection
import me.kavishdevar.librepods.presentation.components.primitives.styledListSection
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
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w448dp-h998dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class LocalPlaybackSettingsTest {
    @get:Rule val compose = createComposeRule()

    @Test fun appleSpeakingTracksMatchLabelInsetsAndShareTheFullScaleInBothDirections() {
        val direction = mutableStateOf(LayoutDirection.Ltr)
        val settings = AppleSettings(conversationAwarenessVolume = 75f, conversationAwarenessReducedVolume = 25f)
        compose.setContent {
            LibrePodsTheme(darkTheme = true, designSystem = DesignSystem.Apple) {
                CompositionLocalProvider(LocalLayoutDirection provides direction.value, LocalDensity provides Density(1f)) {
                    val section = conversationPlaybackSection(settings) {}
                    LazyColumn(Modifier.requiredSize(448.dp, 998.dp)
                        .background(MaterialTheme.colorScheme.surfaceContainer).padding(16.dp)) { styledListSection(section) }
                }
            }
        }
        for (dir in listOf(LayoutDirection.Ltr, LayoutDirection.Rtl)) {
            compose.runOnIdle { direction.value = dir }
            for ((label, level) in listOf("When you start speaking" to .75f, "During the conversation" to .25f)) {
                val image = compose.onNodeWithContentDescription(label).captureToImage().asAndroidBitmap()
                // Sample the row inside the rounded corners, where the card background is uniform.
                val y = image.height - 23
                val pixels = 4 until image.width - 4
                val background = Color.blue(image.getPixel(image.width / 2, y - 16))
                val track = pixels.filter { Color.blue(image.getPixel(it, y)) > background + 8 }
                val thumb = pixels.filter { Color.red(image.getPixel(it, y)) > 200 }
                val text = pixels.filter { x -> (0 until y - 23).any { Color.red(image.getPixel(x, it)) > 150 } }
                val rtl = dir == LayoutDirection.Rtl
                val start = if (rtl) image.width - 1 - text.last() else text.first()
                assertEquals("$dir $label text", 16f, start.toFloat(), 3f)
                assertEquals("$dir $label left", 16f, track.first().toFloat(), 1f)
                assertEquals("$dir $label right", 16f, (image.width - 1 - track.last()).toFloat(), 1f)
                val expected = 16f + (image.width - 32) * (if (rtl) 1f - level else level)
                assertEquals("$dir $label", expected, (thumb.first() + thumb.last() + 1) / 2f, 1f)
            }
        }
    }

    @Test fun conversationPlaybackControlsAppearWithTheFeatureAndFitAcrossThemes() {
        data class Profile(val design: DesignSystem, val dark: Boolean, val width: Int, val scale: Float)
        val profiles = listOf(Profile(DesignSystem.Apple, false, 448, 1f),
            Profile(DesignSystem.Apple, true, 320, 1.3f), Profile(DesignSystem.Material, false, 320, 1.3f))
        val profile = mutableStateOf(profiles.first())
        val settings = mutableStateOf(AppleSettings(conversationAwarenessVolume = 43.5f, conversationAwarenessReducedVolume = 20.25f))
        val conversation = mutableStateOf(false)
        compose.setContent {
            val p = profile.value
            val playback = settings.value
            CompositionLocalProvider(LocalDensity provides Density(1f, p.scale)) {
                LibrePodsTheme(darkTheme = p.dark, designSystem = p.design) {
                    val audio = audioSettingsSection(
                        adaptiveVolumeCapability = false,
                        conversationAwarenessCapability = true,
                        loudSoundReductionCapability = false,
                        customEqCapability = false,
                        adaptiveVolumeChecked = false,
                        onAdaptiveVolumeCheckedChange = {},
                        conversationAwarenessChecked = conversation.value,
                        onConversationAwarenessCheckedChange = { conversation.value = it },
                        loudSoundReductionChecked = false,
                        onLoudSoundReductionCheckedChange = {},
                        navigateToEqualizer = {},
                    )
                    val playbackSection = if (conversation.value) {
                        conversationPlaybackSection(playback) { settings.value = it(settings.value) }
                    } else null
                    LazyColumn(Modifier.requiredSize(p.width.dp, 998.dp)
                        .background(MaterialTheme.colorScheme.surfaceContainer).testTag("playback").padding(16.dp)) {
                        audio?.let { styledListSection(it) }
                        playbackSection?.let { styledListSection(it) }
                    }
                }
            }
        }
        compose.onNodeWithText("Relative volume").assertDoesNotExist()
        compose.onNodeWithText("Conversation Awareness", ignoreCase = true).performClick()
        compose.runOnIdle { assertTrue(conversation.value) }
        for (p in profiles) {
            compose.runOnIdle { profile.value = p }
            for (label in listOf("Pause Music", "Relative volume", "When you start speaking · 43.5% of current volume",
                "During the conversation · 20.25% of current volume")) {
                compose.onNodeWithTag("playback").performScrollToNode(hasText(label, ignoreCase = true))
                compose.onNodeWithText(label, ignoreCase = true).assertIsDisplayed()
            }
            val file = File("build/overlay-previews/conversation-${p.design}-${p.dark}-${p.width}.png")
            file.parentFile.mkdirs()
            file.outputStream().use {
                assertTrue(compose.onNodeWithTag("playback").captureToImage().asAndroidBitmap()
                    .compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        }
        compose.onNodeWithTag("playback").performScrollToNode(hasContentDescription("When you start speaking"))
        compose.onNodeWithContentDescription("When you start speaking").performSemanticsAction(SemanticsActions.SetProgress) { action ->
            assertFalse(action(Float.NaN))
            assertFalse(action(Float.POSITIVE_INFINITY))
            assertFalse(action(43.5f))
            assertTrue(action(10f))
        }
        compose.runOnIdle {
            assertEquals(10f, settings.value.conversationAwarenessVolume)
            assertEquals(10f, settings.value.conversationAwarenessReducedVolume)
            settings.value = settings.value.copy(conversationAwarenessVolume = Float.NaN)
        }
        compose.onNodeWithTag("playback").performScrollToNode(hasText("Reset conversation volume"))
        compose.onNodeWithText("Reset conversation volume").performClick()
        compose.onNodeWithTag("playback").performScrollToNode(hasText("When you start speaking · 43% of current volume"))
        compose.onNodeWithText("When you start speaking · 43% of current volume").assertExists()
    }

    @Test fun secondLevelCanReachAFractionalLimitAndRejectsClampedOrRoundedNoOps() {
        val settings = mutableStateOf(AppleSettings(conversationAwarenessVolume = 43.25f))
        var changes = 0
        compose.setContent {
            LibrePodsTheme(designSystem = DesignSystem.Apple) {
                val section = conversationPlaybackSection(settings.value) { changes++; settings.value = it(settings.value) }
                LazyColumn { styledListSection(section) }
            }
        }
        val second = compose.onNodeWithContentDescription("During the conversation")
        second.performSemanticsAction(SemanticsActions.SetProgress) { action ->
            assertFalse(action(20.3f))
            assertTrue(action(100f))
        }
        compose.runOnIdle { assertEquals(43.25f, settings.value.conversationAwarenessReducedVolume) }
        second.performSemanticsAction(SemanticsActions.SetProgress) { assertFalse(it(100f)) }
        compose.runOnIdle { assertEquals(1, changes) }
    }

    @Test fun pauseTemporarilyDisablesVolumeLimitsAndPreservesBothLevels() {
        val settings = mutableStateOf(AppleSettings())
        val design = mutableStateOf(DesignSystem.Apple)
        compose.setContent {
            LibrePodsTheme(designSystem = design.value) {
                val section = conversationPlaybackSection(settings.value) { settings.value = it(settings.value) }
                LazyColumn { styledListSection(section) }
            }
        }
        val progress = SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress)
        for (theme in listOf(DesignSystem.Apple, DesignSystem.Material)) {
            compose.runOnIdle { design.value = theme }
            compose.onAllNodes(progress).assertCountEquals(2)
            compose.onNodeWithContentDescription("During the conversation")
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "20% of current volume"))
            compose.onNodeWithText("Relative volume").performClick()
            compose.onNodeWithContentDescription("During the conversation")
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Up to 20% of maximum volume"))
            compose.onNodeWithText("Pause Music").performClick()
            compose.onNodeWithText("Relative volume").assertIsNotEnabled()
            compose.onNodeWithContentDescription("When you start speaking").assertIsNotEnabled()
            compose.onNodeWithContentDescription("During the conversation").assertIsNotEnabled()
            compose.onAllNodes(progress).assertCountEquals(0)
            compose.onNodeWithText("Pause Music").performClick()
            compose.onNodeWithText("Relative volume").assertIsEnabled().performClick()
            compose.onAllNodes(progress).assertCountEquals(2)
            compose.runOnIdle {
                assertEquals(43f, settings.value.conversationAwarenessVolume)
                assertEquals(20f, settings.value.conversationAwarenessReducedVolume)
                assertTrue(settings.value.relativeConversationAwarenessVolumeEnabled)
            }
        }
    }

    @Test fun earDetectionDoesNotOverwriteTheSavedPhonePauseChoice() {
        val settings = mutableStateOf(AppleSettings(earDetectionEnabled = true, hostAutoPause = false))
        compose.setContent {
            LibrePodsTheme(designSystem = DesignSystem.Apple) {
                val connection = connectionSettingsSection(
                    automaticEarDetectionEnabled = settings.value.earDetectionEnabled,
                    onAutomaticEarDetectionChanged = { settings.value = settings.value.copy(earDetectionEnabled = it) },
                    automaticConnectionEnabled = false,
                    onAutomaticConnectionChanged = {},
                    pauseWhenRemoved = settings.value.hostAutoPause,
                    onPauseWhenRemovedChanged = { settings.value = settings.value.copy(hostAutoPause = it) },
                )
                LazyColumn { styledListSection(connection) }
            }
        }
        compose.onNodeWithText("Pause when removed").assertIsEnabled().performClick()
        compose.onNodeWithText("Automatic Ear Detection", ignoreCase = true).performClick()
        compose.onNodeWithText("Pause when removed").assertIsNotEnabled()
        compose.onNodeWithText("Automatic Ear Detection", ignoreCase = true).performClick()
        compose.onNodeWithText("Pause when removed").assertIsEnabled()
        compose.runOnIdle { assertTrue(settings.value.hostAutoPause) }
    }
}
