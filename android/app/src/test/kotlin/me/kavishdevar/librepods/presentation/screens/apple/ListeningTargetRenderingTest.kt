/* SPDX-License-Identifier: GPL-3.0-or-later */
package me.kavishdevar.librepods.presentation.screens.apple

import android.app.Application
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import me.kavishdevar.librepods.presentation.design.DesignSystem
import me.kavishdevar.librepods.presentation.design.LibrePodsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class, qualifiers = "w760dp-h360dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class ListeningTargetRenderingTest {
    @get:Rule val compose = createComposeRule()

    @Test fun shortLandscapeShowsLargeTextReceiptAndKeepsStopSeparate() {
        var responses = 0
        var stops = 0
        compose.setContent {
            LibrePodsTheme(designSystem = DesignSystem.Apple) {
                CompositionLocalProvider(LocalDensity provides Density(1f, 2f)) {
                    // The Apple header plus top and bottom insets, then the panel's own padding.
                    val area = Modifier.fillMaxSize().padding(top = 88.dp, bottom = 24.dp).padding(20.dp)
                    ListeningTarget(area, false, { responses++ }, { stops++ })
                }
            }
        }
        compose.mainClock.autoAdvance = false
        val target = compose.onNodeWithText("Left ear")
        val stop = compose.onNodeWithText("Stop")
        target.performTouchInput { down(center) }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(200)
        val receipt = compose.onNodeWithText("Tap received", useUnmergedTree = true)
        receipt.assertIsDisplayed()
        val label = receipt.fetchSemanticsNode().boundsInRoot
        val area = target.fetchSemanticsNode().boundsInRoot
        assertTrue("The receipt needs a full line at large text sizes", label.height >= 32f)
        assertTrue(label.top >= area.top && label.bottom <= area.bottom)
        assertTrue(area.bottom <= stop.fetchSemanticsNode().boundsInRoot.top)
        target.performTouchInput { cancel() }
        stop.performTouchInput { click(center) }
        compose.runOnIdle {
            assertEquals(1, responses)
            assertEquals(1, stops)
        }
    }
}
