/* SPDX-License-Identifier: GPL-3.0-or-later */
package me.kavishdevar.librepods.core.bluetooth.aacp

/** One SPL0 report at Bluetooth read completion (Android elapsed realtime).
 * Auditory is the wire value. Zero and -128 are ambiguous or disabled, never proof of quiet. */
data class ListeningNoise(
    val elapsedMs: Long,
    val auditory: Float,
    val instant: Float,
    val stationary: Float,
)

/** Held under the sensor monitor for one guided listening session. */
internal class ListeningNoiseHistory {
    private class RoomReading(val at: Long, val level: RoomLevel?) {
        val quiet get() = level == RoomLevel.LOW || level == RoomLevel.MODERATE
        fun covers(time: Long) = quiet && time - at in 0L..500L
    }

    private val rooms = ArrayDeque<RoomReading>()
    private val frames = ArrayDeque<ListeningNoise>()

    fun clear() {
        rooms.clear()
        frames.clear()
    }

    fun add(frame: ListeningNoise, room: RoomLevel?) {
        if (rooms.size == LIMIT) rooms.removeFirst()
        rooms.addLast(RoomReading(frame.elapsedMs, room))
        // A missing auditory estimate invalidates masking history only.
        if (!frame.auditory.isFinite()) return frames.clear()
        if (frames.size == LIMIT) frames.removeFirst()
        frames.addLast(frame)
    }

    // Bluetooth reads can batch several classifications or finish parsing after the last player poll.
    fun roomValid(fromMs: Long, throughMs: Long, nowMs: Long): Boolean {
        if (fromMs > throughMs || throughMs > nowMs) return false
        val latest = rooms.lastOrNull() ?: return false
        if (latest.level == null || nowMs - latest.at !in 0L..500L) return false
        // Keep a predecessor so eviction cannot hide a High report sharing the start timestamp.
        var previous = rooms.first()
        if (previous.at >= fromMs) return false
        for (reading in rooms) {
            if (reading.at > throughMs) break
            if (reading.at >= fromMs && !reading.quiet) return false
            if (reading.at > fromMs && !previous.covers(reading.at)) return false
            previous = reading
        }
        return previous.covers(throughMs)
    }

    fun snapshot(sinceMs: Long, nowMs: Long): List<ListeningNoise> {
        val latest = frames.lastOrNull() ?: return emptyList()
        if (nowMs - latest.elapsedMs !in 0L..500L) return emptyList()
        return frames.filter { it.elapsedMs >= sinceMs }
    }

    private companion object {
        const val LIMIT = 128
    }
}
