package me.kavishdevar.librepods.core.devices

import java.nio.ByteBuffer
import java.nio.ByteOrder

enum class HearingMode { HEARING_AID, MEDIA_ASSIST }

/** Use the same restore and accommodations checks in both editors and at dispatch. */
fun AppleState.hearingModeRequestAllowed(enabled: Boolean): Boolean {
    val edit = accommodationsRequest
    if (hearingRestoreUnconfirmed || edit.pending) return false
    if (!enabled) return true
    return edit.requested == null && (edit.result != AccommodationsResult.UNCONFIRMED ||
        edit.editable(hearingModes.accommodationsReport(controlSession)))
}

/** The two controls report independently. A completed send is never a received report. */
internal data class SentHearingAid(
    val enabled: Boolean,
    val gate: Boolean,
    val voice: Boolean,
    val media: Boolean,
    val hearingBefore: Long?,
    val gateBefore: Long?,
)

/** A completed switch can drive its own display, but never counts as a new report. */
data class HearingModes internal constructor(
    internal val hearingReport: ByteArray? = null,
    internal val assistReport: ByteArray? = null,
    internal val pmeReport: ByteArray? = null,
    internal val hearingRevision: Long = 0,
    internal val assistRevision: Long = 0,
    internal val pmeRevision: Long = 0,
    val pending: HearingMode? = null,
    val uncertain: HearingMode? = null,
    internal val sentAid: SentHearingAid? = null,
) {
    companion object { fun empty(): HearingModes = HearingModes() }
    fun withRequestState(pending: HearingMode?, uncertain: HearingMode?, hearingAidRequested: Boolean? = null): HearingModes {
        val modes = if (hearingAidRequested == null) this else {
            val plan = requireNotNull(togglePlan(HearingMode.HEARING_AID, hearingAidRequested))
            afterHearingAidSend(plan, hearingRevision, assistRevision)
        }
        return modes.copy(pending = pending, uncertain = uncertain)
    }
    private val reportedHearing: Boolean? get() = hearingReport?.let {
        if (it[7] == 2.toByte() && it[8] == 0.toByte()) false
        else if (it[7] !in byteArrayOf(1, 2) || (it[7] == 2.toByte() && it[8] == 1.toByte())) null
        else flag(it[8])
    }
    private val reportedVoice: Boolean? get() = pmeReport?.let { flag(it[10]) }
    private val reportedMedia: Boolean? get() = pmeReport?.let { flag(it[11]) }
    private val reportedGate: Boolean? get() = assistReport?.let { flag(it[7]) }
    val enrolled: Boolean? get() = hearingReport?.let { flag(it[7]) }
    private val waitingHearing get() = sentAid?.hearingBefore == hearingRevision
    private val waitingGate get() = sentAid?.gateBefore == assistRevision
    val hearingAidRequested: Boolean? get() = sentAid?.enabled?.takeIf { uncertain == null }
    val hearingAidSelected: Boolean? get() = hearingAidRequested ?: hearingAidEnabled
    // Both destinations stay off regardless of the shared gate. Keep the row visible
    // during a silent Hearing Aid toggle without letting it authorize a Media Assist edit.
    val mediaAssistSelected: Boolean? get() =
        if (hearingAidRequested != null && reportedVoice == false && reportedMedia == false) false else mediaAssistEnabled
    private val hasHearingReports get() = reportedHearing != null && reportedGate != null
    val clinicalReportsKnown: Boolean get() = sentAid == null && hasHearingReports
    // Adjustments do not depend on which mode is active. A silent switch keeps the
    // original enrollment and reports, while a failed or incomplete send blocks edits.
    val canAdjustHearingAid: Boolean get() =
        enrolled == true && hasHearingReports && pending == null && uncertain == null
    val hearingAidEnabled: Boolean? get() = if (uncertain != null || waitingHearing) null else
        reportedHearing?.let { enabled -> if (!enabled) false else true.takeIf { !waitingGate && reportedGate == true } }
    val mediaAssistEnabled: Boolean? get() = if (uncertain != null || waitingGate) null else
        reportedVoice?.let { voice -> reportedMedia?.let { media ->
            if (!voice && !media) false else reportedGate
        } }
    val customTransparencyAllowed: Boolean get() = pending == null && uncertain == null && sentAid == null && reportedGate == false &&
        hearingAidEnabled == false && (mediaAssistEnabled == false || pmeReport?.let(::validLegacyAccommodationsPacket) == true)

    // The original Pro supports Custom Transparency without reporting clinical hearing modes.
    fun canEnableCustomTransparency(model: AirPodsModel): Boolean {
        if (model == AirPodsModel.UNKNOWN) return false
        val capabilities = AirPodsSpecs.getSpec(model).baseCapabilities
        return BaseCapability.LISTENING_MODE in capabilities &&
            (BaseCapability.HEARING_AID !in capabilities || customTransparencyAllowed)
    }

    fun accommodationsReport(session: Long): AccommodationsReport? =
        if (pending != null || uncertain != null || sentAid != null) null else pmeReport?.let {
            AccommodationsReport.parse(it, session, pmeRevision, reportedHearing, reportedGate)
        }

    val hasReceivedPme: Boolean get() = pmeRevision > 0

    fun receivedAccommodations(session: Long, source: AccommodationsAudiogram? = null): ReceivedAccommodations? = pmeReport?.let {
        ReceivedAccommodations.parse(it, session, pmeRevision, source)
    }

    fun canChange(mode: HearingMode, enabled: Boolean): Boolean = pending == null && togglePlan(mode, enabled) != null

    internal fun afterHearingAidSend(plan: HearingModePlan, hearingBefore: Long, gateBefore: Long): HearingModes {
        val sent = SentHearingAid(plan.hearing, plan.gate, plan.voice, plan.media,
            hearingBefore.takeIf { plan.packets.any { packet -> packet[6] == 0x2c.toByte() } },
            gateBefore.takeIf { plan.packets.any { packet -> packet[6] == 0x33.toByte() } })
        return copy(sentAid = sent, pending = null, uncertain = null).reconcileHearingAid()
    }

    private fun contradicts(sent: SentHearingAid): Boolean {
        if (enrolled != true || reportedVoice != sent.voice || reportedMedia != sent.media) return true
        if (!waitingHearing && reportedHearing != sent.enabled) return true
        return !waitingGate && reportedGate != sent.gate
    }

    internal fun reconcileHearingAid(): HearingModes {
        val sent = sentAid ?: return this
        if (contradicts(sent)) {
            // A contradictory or malformed reply wins. Don't revive a pre-write
            // value for the other control while it is still silent.
            return copy(sentAid = null, hearingReport = hearingReport.takeUnless { waitingHearing },
                assistReport = assistReport.takeUnless { waitingGate })
        }
        return if (waitingHearing || waitingGate) this else copy(sentAid = null)
    }

    fun withReport(packet: ByteArray): HearingModes {
        val next = observe(packet)
        // A reply may be synchronous with either write of the next toggle.
        return if (pending == HearingMode.HEARING_AID) next else next.reconcileHearingAid()
    }

    private fun observeControl(packet: ByteArray): HearingModes {
        if (packet.size == 11 && packet.sliceArray(9..10).all { it == 0.toByte() }) {
            if (packet[6] == 0x2c.toByte() && (packet[7].toInt() and 255) in 0..2 &&
                (packet[8].toInt() and 255) in 0..2)
                return copy(hearingReport = packet.copyOf(), hearingRevision = hearingRevision + 1)
            if (packet[6] == 0x33.toByte() && (packet[7].toInt() and 255) in 0..2 && packet[8] == 0.toByte())
                return copy(assistReport = packet.copyOf(), assistRevision = assistRevision + 1)
        }
        if (packet.getOrNull(6) == 0x2c.toByte()) return copy(hearingReport = null, hearingRevision = hearingRevision + 1)
        if (packet.getOrNull(6) == 0x33.toByte()) return copy(assistReport = null, assistRevision = assistRevision + 1)
        return this
    }

    private fun observe(packet: ByteArray): HearingModes {
        if (packet.take(6) == listOf<Byte>(4, 0, 4, 0, 9, 0)) return observeControl(packet)
        if (packet.size == 140 && packet.take(9) == listOf<Byte>(4, 0, 4, 0, 0x53, 0, 0x84.toByte(), 0, 2) &&
            packet.sliceArray(9..11).all { (it.toInt() and 255) in 0..2 } &&
            ByteBuffer.wrap(packet).order(ByteOrder.LITTLE_ENDIAN).let { values ->
                (12 until 140 step 4).all { values.getFloat(it).isFinite() }
            })
            return copy(pmeReport = packet.copyOf(), pmeRevision = pmeRevision + 1)
        if (packet.size >= 9 && packet.take(6) == listOf<Byte>(4, 0, 4, 0, 0x53, 0) &&
            !(packet.size == 10 && packet.sliceArray(6..8).contentEquals(byteArrayOf(2, 0, 1)) && packet[9] in byteArrayOf(1, 2)))
            return copy(pmeReport = null, pmeRevision = pmeRevision + 1)
        return this
    }

    fun plan(mode: HearingMode, enabled: Boolean): HearingModePlan? =
        if (sentAid != null) null else buildPlan(mode, enabled)

    internal fun togglePlan(mode: HearingMode, enabled: Boolean): HearingModePlan? =
        if (mode == HearingMode.HEARING_AID) buildPlan(mode, enabled) else plan(mode, enabled)

    private data class Destinations(val hearing: Boolean, val voice: Boolean, val media: Boolean) {
        val gate: Boolean get() = hearing || voice || media
    }

    private fun buildPlan(mode: HearingMode, enabled: Boolean): HearingModePlan? {
        if (uncertain != null && (enabled || mode != uncertain)) return null
        val hearing = hearingAidRequested ?: reportedHearing ?: return null
        val voice = reportedVoice ?: return null
        val media = reportedMedia ?: return null
        val gate = sentAid?.gate ?: reportedGate ?: return null
        val current = Destinations(hearing, voice, media)
        if (enabled && (enrolled != true || gate != current.gate)) return null
        return planChanges(mode, enabled, current, gate)
    }

    private fun planChanges(mode: HearingMode, enabled: Boolean, current: Destinations, gate: Boolean): HearingModePlan {
        val desired = when (mode) {
            HearingMode.HEARING_AID -> current.copy(hearing = enabled)
            HearingMode.MEDIA_ASSIST -> current.copy(voice = enabled, media = enabled)
        }
        val writeMode = desired != current || uncertain == mode
        val packets = buildList {
            if (gate != desired.gate || uncertain != null) add(assistReport!!.copyOf().also { it[7] = wireFlag(desired.gate) })
            if (mode == HearingMode.HEARING_AID && writeMode) {
                add(hearingReport!!.copyOf().also { it[8] = wireFlag(enabled) })
                if (enabled) add(byteArrayOf(4, 0, 4, 0, 9, 0, 0x0d, 3, 0, 0, 0))
            }
            if (mode == HearingMode.MEDIA_ASSIST && writeMode)
                add(pmeReport!!.copyOf().also { it[10] = wireFlag(enabled); it[11] = wireFlag(enabled) })
        }
        return HearingModePlan(this, desired.hearing, desired.voice, desired.media, desired.gate, packets, mode)
    }

    fun confirms(plan: HearingModePlan, gateBefore: Long = plan.original.assistRevision,
        pmeBefore: Long = plan.original.pmeRevision): Boolean =
        (!plan.packets.any { it[6] == 0x2c.toByte() } || hearingRevision > plan.original.hearingRevision) &&
            (!plan.packets.any { it[6] == 0x33.toByte() } || assistRevision > gateBefore) &&
            (!plan.packets.any { it[4] == 0x53.toByte() } || pmeRevision > pmeBefore) && matches(plan)

    internal fun confirmsFreshSession(plan: HearingModePlan): Boolean =
        hearingRevision > 0 && assistRevision > 0 && pmeRevision > 0 && matches(plan)

    internal fun sameConfiguration(other: HearingModes): Boolean =
        sentAid == other.sentAid && (sentAid == null ||
            (hearingRevision == other.hearingRevision && assistRevision == other.assistRevision)) &&
            hearingReport.contentEquals(other.hearingReport) && assistReport.contentEquals(other.assistReport) &&
            pmeReport.contentEquals(other.pmeReport)

    internal fun sameClinicalGuards(other: HearingModes): Boolean =
        sentAid == other.sentAid && hearingReport.contentEquals(other.hearingReport) && assistReport.contentEquals(other.assistReport)

    internal fun matches(plan: HearingModePlan): Boolean =
        reportedHearing == plan.hearing && reportedGate == plan.gate && preservesFittingControls(plan)

    internal fun preservesFittingControls(plan: HearingModePlan): Boolean =
        reportedVoice == plan.voice && reportedMedia == plan.media &&
            hearingReport?.get(7) == plan.original.hearingReport?.get(7) &&
            pmeReport?.copyOfRange(8, 10).contentEquals(plan.original.pmeReport?.copyOfRange(8, 10)) &&
            (pmeReport?.copyOfRange(12, 140).contentEquals(plan.original.pmeReport?.copyOfRange(12, 140)) ||
                // Hearing Aid can clear/restore inactive legacy curves; the clinical fitting is checked separately.
                plan.mode == HearingMode.HEARING_AID && !plan.voice && !plan.media &&
                    (pmeReport?.copyOfRange(12, 140)?.all { it == 0.toByte() } == true ||
                        plan.original.pmeReport?.copyOfRange(12, 140)?.all { it == 0.toByte() } == true))
}

data class HearingModePlan(val original: HearingModes, val hearing: Boolean, val voice: Boolean,
    val media: Boolean, val gate: Boolean, val packets: List<ByteArray>, val mode: HearingMode)

private fun flag(value: Byte): Boolean? = when (value.toInt()) { 1 -> true; 2 -> false; else -> null }
private fun wireFlag(value: Boolean): Byte = if (value) 1 else 2
