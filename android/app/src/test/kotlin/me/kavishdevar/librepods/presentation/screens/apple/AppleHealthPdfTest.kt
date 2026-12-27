/* SPDX-License-Identifier: GPL-3.0-or-later */
package me.kavishdevar.librepods.presentation.screens.apple

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.DeflaterOutputStream
import kotlin.math.roundToInt

// Synthetic Quartz-style export. The first page has crossing curves, a signed
// fractional point and one noise flag. No personal data or production files.
internal object ChartFixture {
    val left = floatArrayOf(-2.25f, 20f, 5f, 10f, 8f, 20f, -10f, 90f)
    val right = floatArrayOf(0f, 10f, 15f, 3f, 7f, 8f, 14f, 23f)
    private val xs = listOf(120.0, 180.0, 240.0, 300.0, 335.09775, 360.0, 395.09775, 420.0)
    val axes = buildString {
        for (x in 0..480 step 60) append("q 1 0 0 -1 36 600 cm $x 0 m $x 280 l S Q ")
        for (y in 280 downTo 0 step 20) append("q 1 0 0 -1 36 600 cm 0 $y m 480 $y l S Q ")
        append("[ (125) -1 ( Hz) (250 Hz) (500 Hz) (1 kHz) (2 kHz) (4 kHz) (8 kHz) ] TJ ")
        append("(120 dB HL) Tj (11010090807060504030) Tj (20100-10-20dBHL) Tj")
    }

    private fun curve(color: String, side: String, values: FloatArray) = buildString {
        append("2 w 1 J /Cs1 CS $color SC q 1 0 0 -1 -4 640 cm ")
        values.forEachIndexed { index, value ->
            append(xs[index] + 40).append(" ").append(80 + 2 * value)
            append(if (index == 0) " m " else " l ")
        }
        append("S Q ")
        append("$color sc /Gs2 gs q 18 0 0 18 131 506 cm BT 1 0 0 1 0 0 Tm /TT7 1 Tf ($side) Tj ET Q ")
        values.forEachIndexed { index, value ->
            val x = xs[index] + 30
            val y = 540.05f - value * 2
            val rounded = value.roundToInt()
            append("$color sc /Gs2 gs q 10 0 0 10 $x $y cm BT 0.012 Tc 1 0 0 1 0 0 Tm /TT6 1 Tf ($rounded) Tj ET Q ")
            if (index == 0 && side == "L") {
                append("q 10 0 0 10 160 $y cm BT 1 0 0 1 0 0 Tm /TT1 1 Tf (*) Tj ET Q ")
            }
        }
    }

    val chart = "/Fm1 Do " + curve("1 0.1765137 0.333252", "R", right) +
        curve("0 0.5332031 1", "L", left) + "0.5 w /Cs1 CS 0 0 0 sc BT (*) Tj ET"

    fun pdf(page: String = chart, grid: String = axes, trailer: String = ""): ByteArray {
        val offsets = mutableListOf<Int>()
        val out = ByteArrayOutputStream()
        fun emit(s: String) = out.write(s.toByteArray())
        fun obj(dict: String, stream: String? = null) {
            offsets.add(out.size())
            emit(offsets.size.toString() + " 0 obj\n<< $dict ")
            if (stream == null) emit(">>\n") else {
                val data = ByteArrayOutputStream()
                DeflaterOutputStream(data).use { it.write(stream.toByteArray()) }
                emit("/Length " + data.size() + " /Filter /FlateDecode >>\nstream\n")
                data.writeTo(out)
                emit("\nendstream\n")
            }
            emit("endobj\n")
        }
        emit("%PDF-1.3\n")
        obj("/Type /Catalog /Pages 2 0 R")
        obj("/Type /Pages /Kids [ 3 0 R 7 0 R ] /Count 2")
        obj("/Type /Page /Resources 4 0 R /Contents 5 0 R /Rotate 0")
        obj("/XObject << /Fm1 6 0 R >>")
        obj("", page)
        obj("/Type /XObject /Subtype /Form", grid)
        obj("/Type /Page /Resources 4 0 R /Contents 8 0 R /Rotate 0")
        obj("", chart) // A plausible chart on a later page must never rescue an invalid first page.
        val start = out.size()
        emit("xref\n0 9\n0000000000 65535 f \n")
        offsets.forEach { emit(it.toString().padStart(10, '0') + " 00000 n \n") }
        emit("trailer\n<< /Size 9 /Root 1 0 R $trailer >>\nstartxref\n$start\n%%EOF\n")
        return out.toByteArray()
    }
}

class AppleHealthPdfTest {
    @Test fun readsBothSignedCurvesAndSeparatesNoiseFlagsFromEstimates() {
        val draft = readAudiogram(ChartFixture.pdf().inputStream())
        audiogramHz.forEachIndexed { i, hz ->
            assertEquals(ChartFixture.left[i], draft.left[hz], .0001f)
            assertEquals(ChartFixture.right[i], draft.right[hz], .0001f)
            assertFalse(draft.left.estimated(hz) || draft.right.estimated(hz))
        }
        assertEquals(setOf(250), draft.left.noiseLimited)
        assertTrue(draft.right.noiseLimited.isEmpty())
        val original = ChartFixture.left.copyOf()
        original[1] += .00002f
        assertEquals(0, draft.left.differences(original))
        assertEquals(1, AudiogramEar(audiogramHz.zip(ChartFixture.left.toList()).toMap()).differences(original))
        original[1] += .1f
        assertEquals(1, draft.left.differences(original))
        assertEquals("-0.1 dB", draft.left.difference(500, original[1]))
    }

    @Test fun neverGuessFromPartialLabelsDifferentScalesOrLaterPages() = with(ChartFixture) {
        for (bad in listOf(
            "", chart + chart.substringAfter("/Fm1 Do "),
            chart.replace("(L)", "(R)"), chart.replace("(-2)", "(+2)"),
            chart.replace("(L) Tj ET Q", "(L) Tj ET Q 0 0.5332031 1 sc /Gs2 gs q 18 0 0 18 131 506 cm BT 1 0 0 1 0 0 Tm /TT7 1 Tf (R) Tj ET Q"),
            chart.replace("(-2) Tj ET Q", "(-2) Tj ET Q BT (<) Tj ET Q"),
            chart.replace("160 544.55 cm", "160 520 cm"),
            chart.replace("160 544.55 cm", "260 544.55 cm"),
            chart.replace("(-2)", "(-3)"), chart.replace("(-2)", "(<2)"),
            chart.replace("75.5 m", "75.5 l"), chart.replace("375.09775", "370.0"),
            chart.replace("260.0 l", "260.2 l"), chart.replace("60.0 l ", "59.9 l ")
        )) {
            assertNotEquals(chart, bad)
            assertThrows(Exception::class.java) { readAudiogram(pdf(bad).inputStream()) }
        }
        for (invalidGrid in listOf(axes.replace("dB HL", "dB SPL"), axes.replace("0 280 m", "0 279 m"))) {
            assertThrows(Exception::class.java) { readAudiogram(pdf(grid = invalidGrid).inputStream()) }
        }
    }

    @Test fun rejectsEncryptedAppendedTruncatedAndOversizedInput() = with(ChartFixture) {
        val bytes = pdf()
        for (bad in listOf(
            pdf(trailer = "/Encrypt 9 0 R"), pdf(trailer = "/Prev 42"),
            bytes.copyOf(bytes.size - 40), bytes + "junk".toByteArray(),
            pdf(page = chart + " ".repeat(100_000)), bytes.copyOf(1024 * 1024 + 1)
        )) {
            assertThrows(Exception::class.java) { readAudiogram(bad.inputStream()) }
        }
    }

    @Test fun ignoresCommentedOperatorsWithoutDiscardingLiteralPercentSigns() = with(ChartFixture) {
        for (invalid in listOf(
            pdf(page = "%$chart"),
            pdf(page = chart.replace("/Fm1 Do ", "/Fm1 Do %")),
            pdf(grid = "%$axes")
        )) {
            assertThrows(Exception::class.java) { readAudiogram(invalid.inputStream()) }
        }
        val page = "% /Fm2 Do \r\nBT (50% \\(example\\)) Tj ET $chart"
        val draft = readAudiogram(pdf(page = page).inputStream())
        assertEquals(left[0], draft.left[250], .0001f)
        assertEquals(right[0], draft.right[250], .0001f)
    }

    @Test fun commentedReferenceCannotImportTheHistoricalPage() {
        // Keep byte offsets intact. The first page is blank and the only
        // reference to the second page's chart is inside a comment.
        val blank = ChartFixture.pdf(page = "").toString(Charsets.ISO_8859_1)
        val commented = blank.replaceFirst(" /Contents 5 0 R ", "%/Contents 8 0 R\n")
        assertNotEquals(blank, commented)
        assertEquals(blank.length, commented.length)
        assertThrows(Exception::class.java) {
            readAudiogram(commented.byteInputStream(Charsets.ISO_8859_1))
        }
    }
}
