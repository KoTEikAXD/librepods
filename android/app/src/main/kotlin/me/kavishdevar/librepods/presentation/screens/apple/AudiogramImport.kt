/* SPDX-License-Identifier: GPL-3.0-or-later */
package me.kavishdevar.librepods.presentation.screens.apple

import android.util.JsonReader
import android.util.JsonToken
import me.kavishdevar.librepods.core.bluetooth.att.types.hearingAidThresholdRange
import java.io.InputStream
import java.io.StringReader
import java.math.RoundingMode
import kotlin.math.abs

internal val audiogramHz = listOf(250, 500, 1000, 2000, 3000, 4000, 6000, 8000)
internal fun optionalFrequency(hz: Int) = hz == 3000 || hz == 6000

// A missing optional point stays distinguishable from a supplied zero throughout the preview.
internal class AudiogramEar(
    private val supplied: Map<Int, Float>,
    val fromPdf: Boolean = false,
    val noiseLimited: Set<Int> = emptySet()
) {
    fun estimated(hz: Int) = hz !in supplied
    operator fun get(hz: Int): Float = supplied[hz] ?: when (hz) {
        3000 -> (supplied.getValue(2000) + supplied.getValue(4000)) * .5f
        6000 -> (supplied.getValue(4000) + supplied.getValue(8000)) * .5f
        else -> error("Missing required frequency")
    }

    fun display(db: Float): String = if (fromPdf) {
        db.toBigDecimal().setScale(3, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
    } else db.toString().removeSuffix(".0")

    // Quartz writes coordinates to a few decimal places. Don't count plotting error
    // as a changed fitting. Manual and JSON imports retain exact comparison.
    private fun matches(hz: Int, current: Float) =
        if (fromPdf) abs(this[hz] - current) <= PDF_PLOT_TOLERANCE else this[hz] == current

    fun differences(current: FloatArray): Int {
        require(current.size == audiogramHz.size)
        return audiogramHz.indices.count { !matches(audiogramHz[it], current[it]) }
    }

    // Keep the original Float32 for every point the review showed as unchanged.
    fun thresholds(current: FloatArray): FloatArray = FloatArray(audiogramHz.size) { i ->
        val hz = audiogramHz[i]
        if (matches(hz, current[i])) current[i] else this[hz]
    }

    fun difference(hz: Int, current: Float): String? {
        val value = this[hz]
        if (!fromPdf) return thresholdDifference(value, current)
        if (matches(hz, current)) return null
        val delta = value - current
        val size = if (abs(delta) < .001f) {
            abs(delta).toBigDecimal().setScale(4, RoundingMode.HALF_UP).toPlainString()
        } else display(abs(delta))
        return (if (delta > 0) "+" else "-") + size + " dB"
    }
}

// Keep the received and interpolated values separate from the fitted record. Never build a write here.
internal class AudiogramDraft(val left: AudiogramEar, val right: AudiogramEar) {
    val noiseLimited get() = left.noiseLimited.isNotEmpty() || right.noiseLimited.isNotEmpty()
    val interpolated get() = audiogramHz.any { left.estimated(it) || right.estimated(it) }
}

internal fun thresholdDifference(value: Float, current: Float): String? {
    if (value == current) return null
    // Subtract the same decimal representations that appear in the table.
    val delta = value.toBigDecimal() - current.toBigDecimal()
    return (if (value > current) "+" else "") + delta.stripTrailingZeros().toPlainString() + " dB"
}

private val manualNumber = Regex("""-?(?:\d+(?:[.,]\d+)?|[.,]\d+)""")
// Android's JsonReader and BigDecimal both accept an empty fraction, e.g. 1.e1.
private val jsonNumber = Regex("""-?(?:0|[1-9]\d*)(?:\.\d+)?(?:[eE][+-]?\d+)?""")
private val minThreshold = hearingAidThresholdRange.start.toBigDecimal()
private val maxThreshold = hearingAidThresholdRange.endInclusive.toBigDecimal()

private fun parseThreshold(token: String): Float? {
    if (token.length > 40) return null
    val value = token.toBigDecimalOrNull() ?: return null
    if (value < minThreshold || value > maxThreshold) return null
    return value.toFloat().takeIf { it.isFinite() && (it != 0f || value.signum() == 0) }
}

internal fun manualThreshold(text: String): Float? =
    text.trim().replace('−', '-').takeIf { manualNumber.matches(it) }?.let { parseThreshold(it.replace(',', '.')) }

internal fun manualEar(fields: Map<Int, String>): AudiogramEar? {
    val supplied = mutableMapOf<Int, Float>()
    for (hz in audiogramHz) {
        val token = fields[hz].orEmpty()
        if (token.isBlank() && optionalFrequency(hz)) continue
        supplied[hz] = manualThreshold(token) ?: return null
    }
    return AudiogramEar(supplied)
}

private fun JsonReader.readEar(): AudiogramEar {
    val values = mutableMapOf<Int, Float>()
    beginObject()
    while (hasNext()) {
        val key = nextName()
        val hz = audiogramHz.single { it.toString() == key }
        require(hz !in values && peek() == JsonToken.NUMBER)
        val token = nextString()
        require(jsonNumber.matches(token))
        values[hz] = requireNotNull(parseThreshold(token))
    }
    endObject()
    require(audiogramHz.all { optionalFrequency(it) || it in values })
    return AudiogramEar(values)
}

// Check the content, not a document provider's MIME type or filename. The caller
// owns the stream. Never log the document, URI or parse exceptions.
internal fun readAudiogram(input: InputStream): AudiogramDraft {
    val header = input.readNBytes(5)
    val pdf = header.contentEquals("%PDF-".toByteArray())
    val limit = if (pdf) 1024 * 1024 else 64 * 1024
    val bytes = header + input.readNBytes(limit + 1 - header.size)
    require(bytes.size <= limit)
    if (pdf) return readAppleHealthPdf(bytes)
    val json = bytes.decodeToString(throwOnInvalidSequence = true).removePrefix("\uFEFF")
    JsonReader(StringReader(json)).use { reader ->
        var left: AudiogramEar? = null
        var right: AudiogramEar? = null
        var units = false
        reader.beginObject()
        while (reader.hasNext()) {
            when (reader.nextName()) {
                "unit" -> {
                    require(!units && reader.nextString() == "dB HL")
                    units = true
                }
                "left" -> { require(left == null); left = reader.readEar() }
                "right" -> { require(right == null); right = reader.readEar() }
                else -> error("Unexpected audiogram field")
            }
        }
        reader.endObject()
        require(units && reader.peek() == JsonToken.END_DOCUMENT)
        return AudiogramDraft(requireNotNull(left), requireNotNull(right))
    }
}

internal const val EXAMPLE_AUDIOGRAM = """{
  "unit": "dB HL",
  "left": {"250": -5, "500": 5, "1000": 10, "2000": 15, "4000": 30, "8000": 25},
  "right": {"250": 10, "500": 15, "1000": 15, "2000": 20, "3000": 25, "4000": 35, "8000": 45}
}"""
