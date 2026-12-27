package me.kavishdevar.librepods.presentation.utils

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.health.connect.client.PermissionController
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import me.kavishdevar.librepods.services.canWriteHeartRate
import me.kavishdevar.librepods.services.healthConnectClient
import me.kavishdevar.librepods.services.heartRateWritePermission

internal class HeartRatePermission(val granted: Boolean?, val request: () -> Unit)

@Composable
internal fun rememberHeartRatePermission(onResult: () -> Unit = {}): HeartRatePermission? {
    val context = LocalContext.current
    var resume by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { resume++ }
    val client = remember(context, resume) { healthConnectClient(context) }
    var granted by remember(client) { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(client, resume) {
        if (client == null) return@LaunchedEffect
        // A provider can cancel its query independently. Propagate cancellation of this effect via ensureActive.
        @Suppress("SuspendFunSwallowedCancellation")
        val canWrite = try {
            withContext(Dispatchers.IO) { client.canWriteHeartRate() }
        } catch (expectedProviderFailure: Exception) {
            currentCoroutineContext().ensureActive()
            false
        }
        granted = canWrite
    }
    val launcher = rememberLauncherForActivityResult(
        PermissionController.createRequestPermissionResultContract()
    ) { permissions ->
        granted = heartRateWritePermission in permissions
        onResult()
    }
    if (client == null) return null
    return HeartRatePermission(granted) { launcher.launch(setOf(heartRateWritePermission)) }
}
