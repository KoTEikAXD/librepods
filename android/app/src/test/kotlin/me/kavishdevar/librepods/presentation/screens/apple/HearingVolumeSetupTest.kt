/* SPDX-License-Identifier: GPL-3.0-or-later */
package me.kavishdevar.librepods.presentation.screens.apple

import android.content.SharedPreferences
import io.github.libxposed.service.XposedService
import me.kavishdevar.librepods.utils.XposedServiceHolder
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.*

class HearingVolumeSetupTest {
    private val previous = XposedServiceHolder.service
    private val service = mock(XposedService::class.java)
    private val prefs = mock(SharedPreferences::class.java)
    private val editor = mock(SharedPreferences.Editor::class.java)
    private val key = "aac_eld_hook"

    @Before fun connect() {
        XposedServiceHolder.service = service
        `when`(service.scope).thenReturn(listOf("com.google.android.bluetooth"))
        `when`(service.getRemotePreferences("me.kavishdevar.librepods")).thenReturn(prefs)
        `when`(prefs.edit()).thenReturn(editor)
        `when`(editor.putBoolean(key, true)).thenReturn(editor)
        `when`(editor.putBoolean(key, false)).thenReturn(editor)
    }

    @After fun disconnect() {
        XposedServiceHolder.service = previous
    }

    @Test fun onlyTheSupportedPhoneAndPlatformOfferSetup() {
        assertTrue(supportsHearingVolumeSetup("mustang", 37))
        for (device in listOf(null, "mustang-test", "other"))
            assertFalse(supportsHearingVolumeSetup(device, 37))
        for (sdk in listOf(33, 36, 38)) assertFalse(supportsHearingVolumeSetup("mustang", sdk))
    }

    @Test fun openingSetupReadsTheDefaultOffPreferenceWithoutWriting() {
        assertEquals(false, aacEldStartupSetting(service))
        verify(prefs).getBoolean(key, false)
        `when`(prefs.getBoolean(key, false)).thenReturn(true)
        assertEquals(true, aacEldStartupSetting(service))
        verify(prefs, never()).edit()
    }

    @Test fun missingServiceAndRevokedBluetoothScopePreventReadsAndWrites() {
        XposedServiceHolder.service = null
        assertNull(aacEldStartupSetting(service))
        assertNull(aacEldStartupSetting(service, true))
        XposedServiceHolder.service = service
        `when`(service.scope).thenReturn(listOf("com.android.settings", "com.android.bluetooth.other"))
        assertNull(aacEldStartupSetting(service))
        assertNull(aacEldStartupSetting(service, true))
        verifyNoInteractions(prefs)
    }

    @Test fun explicitChangesRequireSuccessfulCommitAndMatchingReadback() {
        `when`(service.scope).thenReturn(listOf("com.android.bluetooth"))
        `when`(editor.commit()).thenReturn(true)
        for (choice in listOf(true, false)) {
            `when`(prefs.getBoolean(key, !choice)).thenReturn(choice)
            assertEquals(choice, aacEldStartupSetting(service, choice))
            verify(editor).putBoolean(key, choice)
            verify(prefs).getBoolean(key, !choice)
        }
        verify(editor, times(2)).commit()
    }

    @Test fun failedCommitOrWrongReadbackCannotReportSuccess() {
        `when`(prefs.getBoolean(key, false)).thenReturn(true)
        `when`(editor.commit()).thenReturn(false, true)
        assertNull(aacEldStartupSetting(service, true))
        `when`(prefs.getBoolean(key, true)).thenReturn(true)
        assertNull(aacEldStartupSetting(service, false))
    }

    @Test fun serviceFailureLeavesTheSettingUnknown() {
        `when`(service.scope).thenThrow(SecurityException())
        assertNull(aacEldStartupSetting(service))
        assertNull(aacEldStartupSetting(service, false))
        verifyNoInteractions(prefs)
    }
}
