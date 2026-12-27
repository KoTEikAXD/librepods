/* SPDX-License-Identifier: GPL-3.0-or-later */
package me.kavishdevar.librepods.presentation.screens.apple

import android.os.Build
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.libxposed.service.XposedService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.kavishdevar.librepods.utils.NativeGameTransportRules
import me.kavishdevar.librepods.utils.XposedServiceHolder
import me.kavishdevar.librepods.utils.XposedState

private const val AAC_ELD_HOOK = "aac_eld_hook"

internal fun supportsHearingVolumeSetup(device: String?, sdk: Int) = device == "mustang" && sdk == 37

// A null choice is a read. Only a switch gesture can supply a new startup preference.
internal fun aacEldStartupSetting(service: XposedService, choice: Boolean? = null): Boolean? = runCatching {
    if (service !== XposedServiceHolder.service ||
        service.scope.none { it in NativeGameTransportRules.BLUETOOTH_PACKAGES }) return null
    val prefs = service.getRemotePreferences(NativeGameTransportRules.APP)
    if (choice == null) return prefs.getBoolean(AAC_ELD_HOOK, false)
    // The KTX edit block discards commit's result. A failed remote write can
    // still appear in the local cache, so require both commit and readback.
    val editor = prefs.edit()
    editor.putBoolean(AAC_ELD_HOOK, choice)
    if (service !== XposedServiceHolder.service || !editor.commit()) return null
    prefs.getBoolean(AAC_ELD_HOOK, !choice).takeIf { it == choice && service === XposedServiceHolder.service }
}.getOrNull()

@Composable
internal fun HearingVolumeSetup(modifier: Modifier = Modifier) {
    if (!supportsHearingVolumeSetup(Build.DEVICE, Build.VERSION.SDK_INT)) return
    val status by XposedState.state.collectAsStateWithLifecycle()
    if (!status.available || !status.bluetoothScopeEnabled) return
    val service = XposedServiceHolder.service ?: return
    val scope = rememberCoroutineScope()
    var enabled by remember(service) { mutableStateOf<Boolean?>(null) }
    var busy by remember(service) { mutableStateOf(false) }
    var failed by remember(service) { mutableStateOf(false) }

    fun update(choice: Boolean? = null) {
        if (busy) return
        busy = true
        scope.launch {
            enabled = withContext(Dispatchers.IO) { aacEldStartupSetting(service, choice) }
            failed = enabled == null
            busy = false
        }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { update() }
    if (failed) {
        Text("Couldn’t verify the AAC-ELD setting. Check Bluetooth access in Xposed and reopen this screen.",
            modifier = modifier, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
    }
    val checked = enabled ?: return
    Column(modifier) {
        Row(
            Modifier.fillMaxWidth().toggleable(checked, enabled = !busy, role = Role.Switch,
                onValueChange = { update(it) }).heightIn(min = 56.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Use AAC-ELD for Bluetooth audio", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            Switch(checked, onCheckedChange = null, enabled = !busy)
        }
        Text("Hearing Test needs AAC-ELD. This setting also affects regular Bluetooth playback. " +
            "After changing it, pause audio, turn Bluetooth off and back on, then reconnect your AirPods.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
