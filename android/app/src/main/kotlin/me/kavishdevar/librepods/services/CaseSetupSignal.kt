/* SPDX-License-Identifier: GPL-3.0-or-later */
package me.kavishdevar.librepods.services

import android.bluetooth.BluetoothDevice
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanRecord
import android.os.ParcelUuid

internal const val SIGNAL_LIFETIME_NANOS = 15_000_000_000L
private const val METER_INTERVAL_NANOS = 200_000_000L

// Pro 3 case firmware 9B47, NERF 0x3a94c and 0x3cdb0. This is a setup
// advertisement, not an authenticated report from a particular pair.
internal object Pro3SetupAdvertisement {
    private val service = ParcelUuid.fromString("0000fd44-0000-1000-8000-00805f9b34fb")
    private val prefix = byteArrayOf(0x4c, 0, 0, 0, 0x29, 0x20)
    fun filter(): ScanFilter = ScanFilter.Builder().setServiceData(service, prefix).build()

    fun matches(record: ScanRecord): Boolean {
        val data = record.getServiceData(service) ?: return false
        return data.size == 21 && prefix.indices.all { data[it] == prefix[it] }
    }
}

/** One Find session only. Distinguish simultaneous cases without exposing or saving addresses. */
internal class CaseSetupWindow(private val opened: Long) {
    private var latest: BluetoothDevice? = null
    private var latestSignal: NearbySignal? = null
    private var otherTime = Long.MIN_VALUE
    private var lastShown: NearbySignal? = null

    fun observe(source: BluetoothDevice, signal: NearbySignal, now: Long, identified: Boolean = false): NearbySignal? {
        val time = signal.observedNanos
        if (time < opened || time > now || now - time >= SIGNAL_LIFETIME_NANOS) return null
        val prior = latestSignal
        val newest = if (prior != null && time < prior.observedNanos) {
            if (source == latest || identified) return null
            otherTime = maxOf(otherTime, time)
            prior // A delayed conflict must not replace the newer case's signal strength.
        } else {
            if (source != latest && prior != null) otherTime = prior.observedNanos
            latest = source
            latestSignal = signal
            signal
        }
        val kind = when {
            identified -> SignalKind.IDENTIFIED_CASE
            otherTime > now - SIGNAL_LIFETIME_NANOS -> SignalKind.MULTIPLE_CASES
            else -> SignalKind.SETUP_CASE
        }
        if (!shouldPublish(newest, kind)) return null
        return newest.copy(kind = kind, otherCaseNanos = otherTime.takeIf { kind == SignalKind.MULTIPLE_CASES })
            .also { lastShown = it }
    }

    // A setup case can send 25 reports per second. Publish a new conflict immediately.
    private fun shouldPublish(newest: NearbySignal, kind: SignalKind): Boolean {
        val previous = lastShown ?: return true
        return previous.kind != kind || newest.observedNanos - previous.observedNanos >= METER_INTERVAL_NANOS ||
            otherTime - (previous.otherCaseNanos ?: otherTime) >= METER_INTERVAL_NANOS
    }
}
