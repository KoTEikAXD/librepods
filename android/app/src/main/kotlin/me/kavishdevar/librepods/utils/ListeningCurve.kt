/* SPDX-License-Identifier: GPL-3.0-or-later */
package me.kavishdevar.librepods.utils

// Put model zero on the original experiment's -66 dBFS 1 kHz search anchor.
// This is a relative coordinate. No listener data or absolute pressure estimate.
internal const val LISTENING_SHIFT = 94.25 - 66.0

// 24A446 B788 standard source offset. The intermediate table entries are all
// on these linear-Hz segments, including the bends at 750 and 1500 Hz.
private val knots = intArrayOf(250, 500, 750, 1000, 1500, 2000, 3000, 4000, 6000, 8000)
private val db = doubleArrayOf(-83.5, -91.5, -95.0, -94.25, -91.25, -91.5, -92.25, -93.0, -96.75, -94.75)

internal fun listeningOffset(hz: Double): Double {
    require(hz in 250.0..8000.0)
    val upper = knots.indexOfFirst { it >= hz }
    if (knots[upper].toDouble() == hz) return db[upper] + LISTENING_SHIFT
    val lower = upper - 1
    val fraction = (hz - knots[lower]) / (knots[upper] - knots[lower])
    return db[lower] + (db[upper] - db[lower]) * fraction + LISTENING_SHIFT
}
