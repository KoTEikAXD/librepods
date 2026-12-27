package me.kavishdevar.librepods.presentation.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.platform.LocalContext
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavEntry
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import me.kavishdevar.librepods.LibrePodsApplication
import me.kavishdevar.librepods.core.bluetooth.MacAddress
import me.kavishdevar.librepods.core.devices.AppleDevice
import me.kavishdevar.librepods.core.devices.ConnectionState
import me.kavishdevar.librepods.core.devices.Device
import me.kavishdevar.librepods.bluetooth.DeviceSettingsRefreshResult
import me.kavishdevar.librepods.presentation.screens.apple.RefreshStemDiscovery

@Composable
fun AppNavGraph(
    backStack: NavBackStack<Screen>,
    devicesState: State<Map<MacAddress, Device<*, *, *>>>,
    showReleaseNotes: Boolean = false,
    updatesShown: () -> Unit = {},
    onboardingComplete: () -> Unit = {},
    refreshDeviceSettings: suspend (AppleDevice) -> DeviceSettingsRefreshResult,
    refreshStemDiscovery: RefreshStemDiscovery? = null,
    findSelection: MutableState<AppleDevice?>? = null,
) {
    val application = LocalContext.current.applicationContext as LibrePodsApplication
    val appDataRepository = application.appDataRepository
    // Let NavDisplay own stack changes within one device. The connection observer only
    // needs to change when we switch to another device or leave its settings.
    val currentDevice by remember(backStack, devicesState) {
        derivedStateOf(structuralEqualityPolicy()) {
            (backStack.lastOrNull() as? DeviceScreen)?.let { devicesState.value[it.macAddress] as? AppleDevice }
        }
    }

    LaunchedEffect(currentDevice) {
        val device = currentDevice ?: return@LaunchedEffect

        var wasConnected = false

        device.connectionState.collect { state ->
            when (state) {
                ConnectionState.CONNECTED -> {
                    wasConnected = true
                }

                ConnectionState.DISCONNECTED -> {
                    if (!wasConnected || devicesState.value[device.macAddress] !== device) return@collect

                    // Update the stack once. Navigation3 animates the whole pop and owns the
                    // outgoing content until it finishes; no scene receiver must acknowledge it.
                    while (backStack.size > 1 &&
                        (backStack.lastOrNull() as? DeviceScreen)?.macAddress == device.macAddress
                    ) {
                        backStack.removeAt(backStack.lastIndex)
                    }
                }

                else -> Unit
            }
        }
    }

    val swipeEnabled by remember(appDataRepository) {
        appDataRepository.settings.map { it.swipeAnywhereForBack }.distinctUntilChanged()
    }.collectAsState(initial = remember(appDataRepository) {
        appDataRepository.settings.value.swipeAnywhereForBack
    })

    SwipeBackNavDisplay(
        backStack = backStack,
        swipeEnabled = swipeEnabled,
        // SwipeBackNavDisplay checks the entire originating stack before dispatching.
        onBack = { if (backStack.size > 1) backStack.removeAt(backStack.lastIndex) },
        entryProvider = { screen ->
            NavEntry(screen) {
                RenderScreenContent(
                    screen = screen,
                    backStack = backStack,
                    devices = devicesState.value,
                    appDataRepository = appDataRepository,
                    recordingRepository = application.recordingRepository,
                    heartRateRepository = application.heartRateRepository,
                    showReleaseNotes = showReleaseNotes,
                    updatesShown = updatesShown,
                    onboardingComplete = onboardingComplete,
                    refreshDeviceSettings = refreshDeviceSettings,
                    refreshStemDiscovery = refreshStemDiscovery,
                    findSelection = findSelection,
                )
            }
        },
    )
}
