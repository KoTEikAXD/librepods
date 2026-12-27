/* SPDX-License-Identifier: GPL-3.0-or-later */
package me.kavishdevar.librepods.presentation.screens.apple

import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import me.kavishdevar.librepods.BuildConfig

@Composable
internal fun QuietModeSetup() {
    if (!BuildConfig.HEARING_BENCH || Build.VERSION.SDK_INT < 36) return
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(NotificationManager::class.java) }
    var allowed by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        allowed = manager?.isNotificationPolicyAccessGranted == true
    }
    val message = when {
        allowed -> "Do Not Disturb turns on during testing. Calls and alerts are silenced. Alarms can still sound."
        failed -> "Turn on Do Not Disturb in Quick Settings before testing. Keep media sounds on."
        else -> "Allow Do Not Disturb to silence calls, vibrations and pop-ups during testing. Alarms can still sound."
    }
    Text(message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (!allowed && !failed) {
        TextButton(onClick = {
            try {
                context.startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
            } catch (expected: ActivityNotFoundException) {
                failed = true
            } catch (expected: SecurityException) {
                failed = true
            }
        }) { Text("Set up Do Not Disturb") }
    }
}

@Composable
internal fun QuietModeWarning(dismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("Couldn’t start Do Not Disturb") },
        text = { Text("Check that LibrePods hearing checks is enabled in Android’s Modes settings, then try again.") },
        confirmButton = { TextButton(onClick = dismiss) { Text("OK") } },
    )
}
