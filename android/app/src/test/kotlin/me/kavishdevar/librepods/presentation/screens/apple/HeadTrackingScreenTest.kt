package me.kavishdevar.librepods.presentation.screens.apple

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.flow.MutableStateFlow
import me.kavishdevar.librepods.core.data.apple.BuddyState
import me.kavishdevar.librepods.core.devices.AppleState
import me.kavishdevar.librepods.presentation.design.DesignSystem
import me.kavishdevar.librepods.presentation.design.LibrePodsTheme
import me.kavishdevar.librepods.presentation.viewmodel.AppleUiState
import me.kavishdevar.librepods.presentation.viewmodel.AppleViewModel
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.*
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-rUS-w448dp-h998dp-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class HeadTrackingScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test fun rejectedPreviewCannotDisplayAnotherOwnersLiveStream() {
        val viewModel = mock(AppleViewModel::class.java)
        val state = AppleState(controlSession = 1, headTrackingState = BuddyState.ACTIVE)
        `when`(viewModel.uiState).thenReturn(MutableStateFlow(AppleUiState(state = state)))
        `when`(viewModel.startHeadTracking(any() ?: Any())).thenReturn(false, true)
        compose.setContent {
            LibrePodsTheme(designSystem = DesignSystem.Material) { HeadTrackingScreen(viewModel, null) }
        }
        compose.onNodeWithText("No motion received.", substring = true).assertExists()
        compose.onNodeWithContentDescription("Start motion preview").performClick()
        compose.onNodeWithContentDescription("Pause motion preview").assertExists()
    }

    @Test fun previewFollowsVisibilityAndAGestureTestEndsWithItsPrompt() {
        val lifecycleOwner = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.RESUMED }
        }
        val active = mutableSetOf<Any>()
        val callbacks = mutableListOf<(Boolean) -> Unit>()
        val viewModel = mock(AppleViewModel::class.java)
        val state = AppleState(controlSession = 1, headTrackingState = BuddyState.WAITING)
        `when`(viewModel.uiState).thenReturn(MutableStateFlow(AppleUiState(state = state)))
        doAnswer { active.add(it.getArgument(0)) }.`when`(viewModel).startHeadTracking(any() ?: Any())
        doAnswer { active.remove(it.getArgument<Any>(0)) }.`when`(viewModel).stopHeadTracking(any() ?: Any())
        doAnswer {
            callbacks.add(it.getArgument(1))
            active.add(it.getArgument(0))
        }.`when`(viewModel).detectHeadGestures(any() ?: Any(), any<(Boolean) -> Unit>() ?: {})
        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                LibrePodsTheme(designSystem = DesignSystem.Material) { HeadTrackingScreen(viewModel, null) }
            }
        }
        fun foreground(value: Boolean) = compose.runOnIdle {
            lifecycleOwner.lifecycle.currentState = if (value) Lifecycle.State.RESUMED else Lifecycle.State.CREATED
        }
        fun testGesture() = compose.onNodeWithText("Test head gestures").performScrollTo().performClick()
        val preview = compose.runOnIdle { active.single() }
        testGesture()
        compose.runOnIdle { assertEquals(2, active.size) }
        compose.mainClock.advanceTimeBy(3_200)
        compose.runOnIdle { assertEquals(setOf(preview), active) }
        testGesture()
        foreground(false)
        compose.runOnIdle { assertTrue(active.isEmpty()) }
        foreground(true)
        compose.runOnIdle {
            assertEquals(setOf(preview), active)
            callbacks.last()(true)
        }
        compose.onNodeWithContentDescription("Pause motion preview").performClick()
        foreground(false)
        foreground(true)
        compose.runOnIdle { assertTrue(active.isEmpty()) }
        compose.onNodeWithText("Motion preview paused").assertExists()
    }
}
