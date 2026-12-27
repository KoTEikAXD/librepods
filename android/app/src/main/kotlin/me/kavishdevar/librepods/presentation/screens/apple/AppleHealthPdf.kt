/* SPDX-License-Identifier: GPL-3.0-or-later */
package me.kavishdevar.librepods.presentation.screens.apple

import me.kavishdevar.librepods.core.bluetooth.att.types.hearingAidThresholdRange
import kotlin.math.abs
import kotlin.math.log2

internal const val PDF_PLOT_TOLERANCE = .0001f

private const val NUMBER = """-?\d{1,4}(?:\.\d{1,10})?"""
private const val BLUE = "0 0.5332031 1"
private const val RED = "1 0.1765137 0.333252"
private const val AXES = "125Hz250Hz500Hz1kHz2kHz4kHz8kHz120dBHL1101009080706050403020100-10-20dBHL"
private val gridLine = Regex("""q 1 0 0 -1 ($NUMBER) ($NUMBER) cm ($NUMBER) ($NUMBER) m ($NUMBER) ($NUMBER) l S Q""")
private val stroke = Regex("""2 w 1 J /Cs\d+ CS ($NUMBER $NUMBER $NUMBER) SC q 1 0 0 -1 ($NUMBER) ($NUMBER) cm """ +
    """($NUMBER $NUMBER m(?: $NUMBER $NUMBER l){7}) S Q""")
private val label = Regex("""($NUMBER $NUMBER $NUMBER) sc /Gs\d+ gs q 10 0 0 10 ($NUMBER) ($NUMBER) cm BT """ +
    """(?:$NUMBER Tc )?1 0 0 1 0 0 Tm /TT\d+ 1 Tf \((-?\d{1,2})\) Tj ET Q""")
private val star = Regex(""" q 10 0 0 10 ($NUMBER) ($NUMBER) cm BT 1 0 0 1 0 0 Tm /TT\d+ 1 Tf \(\*\) Tj ET Q""")

private data class ChartGrid(val left: Double, val top: Double, val width: Double, val height: Double) {
    // The seven labelled frequency ticks are between two outer grid lines.
    fun x(hz: Int) = left + width * (2 + log2(hz / 250.0)) / 8
    fun threshold(y: Double) = (top - y) * 140 / height - 20
}

private fun readGrid(form: String): ChartGrid {
    // Quartz splits text across runs for kerning. Verify units, scale and direction.
    val text = Regex("""\(([^()]{0,20})\)""").findAll(form).joinToString("") { it.groupValues[1] }
    require(text.replace(" ", "") == AXES)
    val lines = gridLine.findAll(form).take(25).map { it.groupValues.drop(1).map(String::toDouble) }.toList()
    require(lines.size == 24)
    val (left, top) = lines.first()
    val width = lines[8][2]
    val height = lines.first()[5]
    require(width in 200.0..800.0 && height in 140.0..700.0)
    lines.forEachIndexed { index, line ->
        require(line[0] == left && line[1] == top)
        if (index < 9) {
            require(abs(line[2] - index * width / 8) < .001 && line[3] == 0.0 &&
                line[4] == line[2] && line[5] == height)
        } else {
            require(abs(line[3] - (23 - index) * height / 14) < .001 && line[2] == 0.0 &&
                line[4] == width && line[5] == line[3])
        }
    }
    return ChartGrid(left, top, width, height)
}

/**
 * The plotted lines preserve sub-dB thresholds. Cross-check all 16 vertices
 * against the independently positioned, whole-dB labels before showing either ear.
 */
internal fun readAppleHealthPdf(bytes: ByteArray): AudiogramDraft {
    val pdf = QuartzAudiogramPdf(bytes)
    val grid = readGrid(pdf.grid)
    val chart = pdf.chart
    val curves = stroke.findAll(chart).take(3).toList()
    val labels = label.findAll(chart).take(17).toList()
    require(curves.size == 2 && labels.size == 16)
    // The thin border ends the plot. Its footnote also contains an asterisk.
    // Every text run inside the plot must be accounted for, including any
    // extra bound qualifier or contradictory ear tag beside a valid number.
    val plot = chart.substringBefore(" 0.5 w /Cs")
    val stars = star.findAll(plot).take(17).associateBy { it.range.first }.toMutableMap()
    require(Regex("""\bBT\b""").findAll(plot).count() == labels.size + stars.size + 2)

    fun ear(color: String, side: String): AudiogramEar {
        val tag = Regex(Regex.escape(color) + """ sc /Gs\d+ gs q 18 0 0 18 $NUMBER $NUMBER cm BT [^()]{1,80}\($side\) Tj ET Q""")
        require(tag.findAll(plot).count() == 1)
        val curve = curves.single { it.groupValues[1] == color }.groupValues
        val originX = curve[2].toDouble()
        val originY = curve[3].toDouble()
        val points = curve[4].split(" ")
        val flags = mutableSetOf<Int>()
        val values = mutableMapOf<Int, Float>()
        audiogramHz.forEachIndexed { i, hz ->
            val x = originX + points[3 * i].toDouble()
            val y = originY - points[3 * i + 1].toDouble()
            require(abs(grid.x(hz) - x) < .01)
            val db = grid.threshold(y).toFloat()
            val printed = labels.single {
                it.groupValues[1] == color && x - it.groupValues[2].toDouble() in 0.0..12.0
            }
            val offset = y - printed.groupValues[3].toDouble()
            require(abs(offset - 19.95) < .1 || abs(offset + 11.95) < .1)
            require(abs(db - printed.groupValues[4].toInt()) <= .5f + PDF_PLOT_TOLERANCE)
            stars.remove(printed.range.last + 1)?.let { marker ->
                require(marker.groupValues[2].toDouble() == printed.groupValues[3].toDouble())
                require(marker.groupValues[1].toDouble() - printed.groupValues[2].toDouble() in 4.0..18.0)
                flags.add(hz)
            }

            // Allow rounding at the two endpoints only. Never clip a different fitting.
            val supported = db.coerceIn(hearingAidThresholdRange)
            require(abs(supported - db) <= PDF_PLOT_TOLERANCE)
            values[hz] = supported
        }
        return AudiogramEar(values, fromPdf = true, noiseLimited = flags)
    }

    val draft = AudiogramDraft(ear(BLUE, "L"), ear(RED, "R"))
    require(stars.isEmpty())
    return draft
}
