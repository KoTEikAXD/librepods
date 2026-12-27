package me.kavishdevar.librepods.core.devices

import kotlinx.coroutines.Deferred
import me.kavishdevar.librepods.core.bluetooth.MacAddress
import me.kavishdevar.librepods.core.bluetooth.findmy.CaseSignalMatch
import me.kavishdevar.librepods.core.bluetooth.aacp.CaseInfoReport
import me.kavishdevar.librepods.core.bluetooth.aacp.packet.AACPPacket
import me.kavishdevar.librepods.core.bluetooth.aacp.packet.RoutingRequest
import me.kavishdevar.librepods.core.bluetooth.aacp.types.AudioSource
import me.kavishdevar.librepods.core.bluetooth.aacp.types.AudioSourceType
import me.kavishdevar.librepods.core.bluetooth.aacp.types.CapabilityEntry
import me.kavishdevar.librepods.core.bluetooth.aacp.types.ConnectedDevice
import me.kavishdevar.librepods.core.bluetooth.aacp.types.ControlCommandIdentifier
import me.kavishdevar.librepods.core.bluetooth.aacp.types.CustomEq
import me.kavishdevar.librepods.core.bluetooth.att.types.withBoost
import me.kavishdevar.librepods.core.bluetooth.aacp.types.MagicKeyType
import me.kavishdevar.librepods.core.data.apple.BatteryHealth
import me.kavishdevar.librepods.core.data.apple.BuddyState
import me.kavishdevar.librepods.core.data.audio.MicrophoneState
import me.kavishdevar.librepods.core.data.heartrate.HeartRateSample
import me.kavishdevar.librepods.core.data.recording.RecordingState
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

private val noAudioSource = AudioSource(MacAddress("00:00:00:00:00:00"), AudioSourceType.NONE)

data class AppleState(
    val isLocallyConnected: Boolean = false,

    val owns: Boolean = true,

    val componentState: Set<DeviceComponentState> = emptySet(),

    val conversationAwarenessState: Int = 0,
    // Live transport markers survive StateFlow conflation without being cached as device settings.
    val conversationAwarenessSequence: Long = 0,
    val lastListeningModeRequest: ByteArray? = null,
    val quietListeningModeReport: QuietListeningModeReport? = null,

    val capabilities: Set<CapabilityEntry> = emptySet(),

    val battery: Set<Battery> = emptySet(),
    val batteryHealth: BatteryHealth = BatteryHealth(),
    val caseSignal: CaseSignalMatch? = null,
    val controlStates: Map<ControlCommandIdentifier, ByteArray> = emptyMap(),
    val requestedControls: Map<ControlCommandIdentifier, ByteArray> = emptyMap(),
    val liveControlReports: Set<ControlCommandIdentifier> = emptySet(),

    val magicKeys: Map<MagicKeyType, ByteArray> = emptyMap(),

    val headTrackingState: BuddyState = BuddyState.INACTIVE,
    val sensorStreamingConfig: Int? = null,

    val loudSoundReductionEnabled: Boolean = false,
    val loudSoundReductionReadStatus: SettingsReadStatus = SettingsReadStatus.WAITING,
    val transparencyData: ByteArray = byteArrayOf(),
    val hearingAidData: ByteArray = byteArrayOf(),
    val transparencyReadStatus: SettingsReadStatus = SettingsReadStatus.WAITING,
    val hearingAidReadStatus: SettingsReadStatus = SettingsReadStatus.WAITING,

    val customEq: CustomEq = CustomEq(1, 50, 50, 50),
    val requestedCustomEq: CustomEq? = null,
    val customEqReported: Boolean = false,

    val microphoneState: MicrophoneState = MicrophoneState(),
    val recordingState: RecordingState = RecordingState(),

    val audioSource: AudioSource = noAudioSource,
    internal val remoteMediaSender: MacAddress? = null,
    val remoteMediaGeneration: Long = 0,
    // Index in this session's two-host list. No adapter address in saved device state.
    internal val stemPeerIndex: Int? = null,
    internal val stemPeerSelected: Boolean = false,
    internal val peerMediaGeneration: Long = 0,
    internal val stemRouteGeneration: Long = 0,
    val stemOwnerGeneration: Long = 0,
    val stemPrimaryGeneration: Long = 0,
    val stemPrimarySwitching: Boolean = false,
    var connectedDevices: List<ConnectedDevice> = emptyList(),

    val leftIsPrimary: Boolean = true,
    val budRoleRaw: List<Int> = emptyList(),
    val caseInfo: CaseInfoReport? = null,

    val hearingModes: HearingModes = HearingModes(),
    val controlSession: Long = 0,
    val liveWearReport: Boolean = false,
    val guidedWearGeneration: Long = 0,
    val hearingRestoreUnconfirmed: Boolean = false,
    internal val sentGainSwipe: Boolean? = null,
    internal val staleGainSwipe: Boolean? = null,
    internal val sentBoost: Boolean? = null,
    val liveFirmwareMetadata: AppleMetadata? = null,
    val accommodationsRequest: AccommodationsRequestState = AccommodationsRequestState(),
    val accommodationsAudiogramSource: AccommodationsAudiogram? = null,

    val currentHeartRate: HeartRateSample? = null,
    val hrmState: BuddyState = BuddyState.INACTIVE,
    val heartRateInterval: Duration = 1.seconds,

    val aacpPackets: List<AACPPacket> = emptyList(),
): DeviceState {
    val gainSwipeUnconfirmed: Boolean get() = sentGainSwipe != null
    val boostUnconfirmed: Boolean get() = sentBoost != null
    // Keep an unacknowledged switch selection out of the reported fitting and backups.
    val hearingEditorData: ByteArray get() = sentBoost?.takeIf { hearingAidData.size == 104 }
        ?.let { hearingAidData.withBoost(it) } ?: hearingAidData
    val remoteMediaActive: Boolean get() = controlSession > 0 &&
        audioSource.type == AudioSourceType.MEDIA && audioSource.mac == remoteMediaSender

    // Paused media and an unrecognized MEDIA source do not prove another host took control.
    // A composite activity report can name the last speaker while the other host is still active.
    val localControlPermitted: Boolean get() = !remoteMediaActive &&
        (audioSource.type == AudioSourceType.NONE || audioSource.type == AudioSourceType.MEDIA) &&
        (owns || ControlCommandIdentifier.OWNS_CONNECTION !in liveControlReports)

    val canStartHeartRate: Boolean get() =
        controlSession > 0 && localControlPermitted && !componentState.bothBudsInCase()

    // A known peer can start playing without a new routing request. A primary bud
    // swap or rearming the local stem mask alone must keep an owned phone pause.
    val wearMediaGeneration: Long? get() =
        if (localControlPermitted && !stemPeerSelected) stemOwnerGeneration + peerMediaGeneration else null

    // A bud swap or a change of stem destination retires queued gestures without
    // inventing a host handoff for audio recovery, volume or speech ducking.
    val stemActionGeneration: Long get() = stemOwnerGeneration + stemPrimaryGeneration + stemRouteGeneration
    val stemControlPermitted: Boolean get() = localControlPermitted && !stemPrimarySwitching && !stemPeerSelected
    val unresolvedStemPair: Boolean get() = controlSession > 0 && connectedDevices.size == 2 &&
        stemPeerIndex == null && remoteMediaSender == null

    internal fun canRearmStemsAfter(start: AppleState): Boolean {
        if (!start.unresolvedStemPair || !start.stemControlPermitted) return false
        if (!unresolvedStemPair || !stemControlPermitted) return false
        if (controlSession != start.controlSession || stemActionGeneration != start.stemActionGeneration) return false
        if (audioSource.type != AudioSourceType.MEDIA || connectedDevices.none { it.macAddress == audioSource.mac }) return false
        return connectedDevices.all { host -> start.connectedDevices.any { it.macAddress == host.macAddress } }
    }

    internal fun stemGenerationAfter(previous: AppleState): Long =
        if (previous.controlSession == controlSession && previous.localControlPermitted && !localControlPermitted)
            previous.stemOwnerGeneration + 1 else stemOwnerGeneration
}

// An earbud can take over without replacing the control connection. Never join
// declaration pages or display results across that boundary.
data class FindMyServiceTarget internal constructor(
    val session: Long,
    val primaryGeneration: Long,
    val info: AppleMetadata,
)

val AppleState.findMyServiceTarget: FindMyServiceTarget?
    get() {
        val info = liveFirmwareMetadata ?: return null
        if (controlSession <= 0 || stemPrimarySwitching) return null
        if (info.model != AirPodsModel.AIRPODS_PRO_1 && info.model != AirPodsModel.AIRPODS_PRO_3) return null
        if (info.modelNumber !in AirPodsSpecs.getSpec(info.model).modelNumbers) return null
        return FindMyServiceTarget(controlSession, stemPrimaryGeneration, info)
    }

internal fun AppleState.scopeAudioRoute(previousSession: Long?) =
    if (controlSession == previousSession) this
    else copy(liveWearReport = false, guidedWearGeneration = 0, hearingRestoreUnconfirmed = false, sentGainSwipe = null, staleGainSwipe = null, sentBoost = null,
        hearingModes = if (hearingModes.sentAid == null) hearingModes else HearingModes.empty(),
        liveControlReports = liveControlReports - ControlCommandIdentifier.OWNS_CONNECTION - ControlCommandIdentifier.HPS_GAIN_SWIPE,
        audioSource = noAudioSource, connectedDevices = emptyList(), remoteMediaSender = null,
        stemPeerIndex = null, stemPeerSelected = false, peerMediaGeneration = 0, stemRouteGeneration = 0,
        remoteMediaGeneration = 0, stemOwnerGeneration = 0, stemPrimaryGeneration = 0,
        stemPrimarySwitching = false, sensorStreamingConfig = null)

// Neither host-list position nor a single listed host identifies this phone.
// Rebind by address on reorder, and forget the inference if either host changes.
private fun AppleState.stemPeerAfter(hosts: List<ConnectedDevice>, localHost: MacAddress?,
                                    confirmedPeer: MacAddress?): Int? {
    if (controlSession <= 0 || hosts.size != 2) return null
    // An unlisted adapter address cannot identify this phone. Keep relay evidence in that case.
    val local = hosts.indexOfFirst { it.macAddress == localHost }
    if (local >= 0) return 1 - local
    val previous = stemPeerIndex?.let { connectedDevices.getOrNull(it)?.macAddress }?.takeIf {
        connectedDevices.size == 2 && connectedDevices.all { old -> hosts.any { it.macAddress == old.macAddress } }
    }
    val peer = confirmedPeer ?: previous ?: return null
    return hosts.indexOfFirst { it.macAddress == peer }.takeIf { it >= 0 }
}

private fun AppleState.sourceAfter(source: AudioSource?, hosts: List<ConnectedDevice>): AudioSource = when {
    controlSession <= 0 -> noAudioSource
    source != null -> source
    hosts !== connectedDevices && hosts.none { it.macAddress == audioSource.mac } &&
        connectedDevices.any { it.macAddress == audioSource.mac } -> noAudioSource
    else -> audioSource
}

// Keep Play on the most recent listed MEDIA host through pauses and calls.
private fun AppleState.peerHasStems(peer: Int?, hosts: List<ConnectedDevice>, reported: AudioSource): Boolean {
    val other = hosts[peer ?: return false].macAddress
    if (reported.type == AudioSourceType.MEDIA && hosts.any { it.macAddress == reported.mac })
        return other == reported.mac
    return stemPeerSelected && stemPeerIndex?.let { connectedDevices.getOrNull(it)?.macAddress } == other
}

private fun AudioSource.isMediaFrom(host: MacAddress): Boolean = type == AudioSourceType.MEDIA && mac == host

// The routing request and the media report can arrive in either order. A banner alone is not a request.
internal fun AppleState.withAudioRoute(source: AudioSource? = null, request: RoutingRequest? = null,
    hosts: List<ConnectedDevice> = connectedDevices, localHost: MacAddress? = null): AppleState {
    if (request != null && hosts.none { it.macAddress == request.sender }) return this
    val reported = sourceAfter(source, hosts)
    val sender = (request?.sender ?: remoteMediaSender)?.takeIf { candidate ->
        controlSession > 0 && hosts.any { it.macAddress == candidate } &&
            (source == null || source.isMediaFrom(candidate))
    }
    val confirmed = sender?.takeIf(reported::isMediaFrom)
    val takeover = confirmed != null && !remoteMediaActive
    val peer = stemPeerAfter(hosts, localHost, confirmed)
    val selected = peerHasStems(peer, hosts, reported)
    // A confirmed handoff already advances stemOwnerGeneration in updateState.
    val stemOnlyLoss = stemControlPermitted && selected && !takeover
    // Keep the edge after release so a fast handoff survives StateFlow conflation.
    return copy(audioSource = reported, connectedDevices = hosts, remoteMediaSender = sender,
        stemPeerIndex = peer, stemPeerSelected = selected,
        peerMediaGeneration = if (selected && !stemPeerSelected) peerMediaGeneration + 1 else peerMediaGeneration,
        stemRouteGeneration = if (stemOnlyLoss) stemRouteGeneration + 1 else stemRouteGeneration,
        remoteMediaGeneration = if (takeover) remoteMediaGeneration + 1 else remoteMediaGeneration)
}

enum class SettingsReadStatus { WAITING, READING, AVAILABLE, UNAVAILABLE }

/** The exact received report and write result survive conflated UI request/echo emissions. */
data class QuietListeningModeReport(val value: ByteArray, val written: Deferred<Boolean>)
