package me.kavishdevar.librepods.services

import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.metadata.Device
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import me.kavishdevar.librepods.core.data.apple.BuddyState
import me.kavishdevar.librepods.core.data.heartrate.HeartRateSample
import me.kavishdevar.librepods.core.devices.AppleState
import org.junit.Assert.*
import org.junit.Test
import org.mockito.ArgumentCaptor
import org.mockito.Mockito.*
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.time.toJavaInstant

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class HeartRateExportTest {
    private val provider = mock(HealthConnectClient::class.java)
    private val permissions = mock(PermissionController::class.java)
    private val time = Instant.parse("2026-10-12T12:30:45Z")
    private val states = MutableStateFlow(AppleState(controlSession = 1, hrmState = BuddyState.ACTIVE,
        currentHeartRate = HeartRateSample(70, time)))
    private var connected = true
    private var available = true

    private fun TestScope.observe(): Job {
        `when`(provider.permissionController).thenReturn(permissions)
        val observer = backgroundScope.launch { exportHeartRate(states, { connected }) { provider.takeIf { available } } }
        runCurrent()
        return observer
    }

    private fun TestScope.sample(second: Int) {
        states.value = states.value.copy(currentHeartRate = HeartRateSample(71, time + second.seconds))
        runCurrent()
    }

    @Test fun onlyNewGrantedSamplesAreExportedOnceAndProviderCanBecomeAvailable() = runTest {
        available = false
        observe()
        sample(1)
        available = true
        `when`(permissions.getGrantedPermissions()).thenReturn(emptySet(), setOf(heartRateWritePermission), emptySet())
        sample(2)
        sample(3)
        states.value = states.value.copy(hrmState = BuddyState.WAITING, currentHeartRate = null)
        runCurrent()
        states.value = states.value.copy(hrmState = BuddyState.ACTIVE)
        sample(3)
        sample(4)
        verify(permissions, times(3)).getGrantedPermissions()
        val records = ArgumentCaptor.captor<List<Record>>()
        verify(provider).insertRecords(records.capture() ?: emptyList())
        val record = records.value.single() as HeartRateRecord
        assertEquals((time + 2.seconds).toJavaInstant(), record.startTime)
        assertEquals((time + 3.seconds).toJavaInstant(), record.endTime)
        assertEquals(record.endTime, record.samples.single().time)
        assertEquals(71L, record.samples.single().beatsPerMinute)
        assertEquals(Device.TYPE_HEARABLE, record.metadata.device?.type)
        assertEquals("hr-${record.endTime}", record.metadata.clientRecordId)
    }

    @Test fun cancelledDeviceJobCannotExportALatePermissionResponse() = runTest {
        val observer = observe()
        `when`(permissions.getGrantedPermissions()).thenAnswer {
            observer.cancel()
            setOf(heartRateWritePermission)
        }
        sample(1)
        verify(provider, never()).insertRecords(anyList())
    }

    @Test fun providerCancellationDoesNotDisableFutureGrantedSamples() = runTest {
        observe()
        `when`(permissions.getGrantedPermissions()).thenThrow(CancellationException())
            .thenReturn(emptySet(), setOf(heartRateWritePermission))
        sample(1)
        sample(2)
        sample(3)
        val records = ArgumentCaptor.captor<List<Record>>()
        verify(provider).insertRecords(records.capture() ?: emptyList())
        assertEquals((time + 3.seconds).toJavaInstant(), (records.value.single() as HeartRateRecord).endTime)
    }

    @Test fun initialSnapshotAndSupersededReadingsAreNeverBackfilled() = runTest {
        observe()
        verifyNoInteractions(permissions)
        val grant = setOf(heartRateWritePermission)
        val latest = HeartRateSample(72, time + 2.seconds)
        `when`(permissions.getGrantedPermissions()).thenAnswer {
            states.value = states.value.copy(currentHeartRate = latest)
            grant
        }.thenReturn(grant)
        sample(1)
        val records = ArgumentCaptor.captor<List<Record>>()
        verify(provider).insertRecords(records.capture() ?: emptyList())
        assertEquals(latest.timestamp.toJavaInstant(), (records.value.single() as HeartRateRecord).endTime)
    }

    @Test fun disconnectStopAndReplacedSessionDuringPermissionQueryCancelTheWrite() = runTest {
        observe()
        val grant = setOf(heartRateWritePermission)
        `when`(permissions.getGrantedPermissions())
            .thenAnswer { connected = false; grant }
            .thenAnswer { states.value = states.value.copy(controlSession = 2); grant }
            .thenAnswer { states.value = states.value.copy(hrmState = BuddyState.INACTIVE); grant }
        sample(1)
        connected = true
        sample(2)
        sample(3)
        sample(4)
        verify(permissions, times(3)).getGrantedPermissions()
        verify(provider, never()).insertRecords(anyList())
    }
}
