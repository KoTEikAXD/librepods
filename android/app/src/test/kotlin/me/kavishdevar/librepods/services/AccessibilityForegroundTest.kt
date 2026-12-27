package me.kavishdevar.librepods.services

import android.view.accessibility.AccessibilityEvent
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AccessibilityForegroundTest {
    private val content = AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED

    @Test fun ownScrollingSkipsTheLookupOnlyAfterForegroundIsKnown() {
        assertTrue(isOwnContentUpdate(content, StringBuilder("app"), "app", "app"))
        assertFalse(isOwnContentUpdate(content, "app", null, "app"))
        assertFalse(isOwnContentUpdate(content, "app", "camera", "app"))
        assertFalse(isOwnContentUpdate(content, null, "app", "app"))
    }

    @Test fun windowChangesAndCameraContentStillRefreshTheForeground() {
        assertFalse(isOwnContentUpdate(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "app", "app", "app"))
        assertFalse(isOwnContentUpdate(AccessibilityEvent.TYPE_WINDOWS_CHANGED, "app", "app", "app"))
        assertFalse(isOwnContentUpdate(content, "camera", "camera", "app"))
        assertFalse(isOwnContentUpdate(content, "camera", "app", "app"))
    }
}
