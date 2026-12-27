package me.kavishdevar.librepods.services

import android.content.Context
import android.util.Log
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.metadata.Device
import androidx.health.connect.client.records.metadata.Metadata
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withTimeoutOrNull
import me.kavishdevar.librepods.core.data.apple.BuddyState
import me.kavishdevar.librepods.core.devices.AppleState
import java.time.ZoneId
import kotlin.time.toJavaInstant

internal val heartRateWritePermission = HealthPermission.getWritePermission(HeartRateRecord::class)

internal fun healthConnectClient(context: Context): HealthConnectClient? = try {
    if (HealthConnectClient.getSdkStatus(context) == HealthConnectClient.SDK_AVAILABLE)
        HealthConnectClient.getOrCreate(context.applicationContext) else null
} catch (expectedProviderFailure: RuntimeException) {
    // The provider can disappear between checking availability and opening it.
    null
}

internal suspend fun HealthConnectClient.canWriteHeartRate(): Boolean =
    withTimeoutOrNull(3_000) { heartRateWritePermission in permissionController.getGrantedPermissions() } == true

private fun AppleState.stillMonitoring(sampleState: AppleState): Boolean =
    controlSession == sampleState.controlSession && hrmState == BuddyState.ACTIVE &&
        currentHeartRate == sampleState.currentHeartRate

internal suspend fun exportHeartRate(
    states: StateFlow<AppleState>,
    connected: () -> Boolean,
    openClient: () -> HealthConnectClient?,
) {
    var client: HealthConnectClient? = null
    // Skip the initial snapshot and never queue a backlog behind a slow provider.
    var lastTimestamp = states.value.currentHeartRate?.timestamp
    states.collect { state ->
        val sample = state.currentHeartRate ?: return@collect
        if (sample.timestamp == lastTimestamp) return@collect
        lastTimestamp = sample.timestamp
        if (state.controlSession <= 0 || state.hrmState != BuddyState.ACTIVE || !connected()) return@collect
        try {
            val health = client ?: openClient()?.also { client = it } ?: return@collect
            if (!health.canWriteHeartRate()) return@collect
            val current = states.value
            if (!connected() || !current.stillMonitoring(state)) return@collect
            val start = (sample.timestamp - state.heartRateInterval).toJavaInstant()
            val end = sample.timestamp.toJavaInstant()
            val zone = ZoneId.systemDefault().rules
            val record = HeartRateRecord(
                startTime = start, startZoneOffset = zone.getOffset(start),
                endTime = end, endZoneOffset = zone.getOffset(end),
                samples = listOf(HeartRateRecord.Sample(end, sample.bpm.toLong())),
                metadata = Metadata.autoRecorded(
                    device = Device(type = Device.TYPE_HEARABLE),
                    clientRecordId = "hr-$end"
                )
            )
            withTimeoutOrNull(3_000) { health.insertRecords(listOf(record)) }
        } catch (expectedProviderCancellation: CancellationException) {
            // A provider can cancel one query while this device is still connected.
            currentCoroutineContext().ensureActive()
            client = null
        } catch (expectedWriteFailure: Exception) {
            client = null
            Log.w("HeartRateExport", "Health Connect write failed (${expectedWriteFailure.javaClass.simpleName})")
        }
    }
}
