/* SPDX-License-Identifier: GPL-3.0-or-later */
package me.kavishdevar.librepods.presentation.screens.apple

import java.util.zip.Inflater

/**
 * Only the original Quartz export layout is supported. Follow the first page
 * through its classic cross-reference table, never search arbitrary object data
 * for a chart. Later pages can contain a different, historical audiogram.
 */
internal class QuartzAudiogramPdf(private val bytes: ByteArray) {
    // ISO-8859-1 keeps byte offsets intact, including inside compressed streams.
    private val source = bytes.toString(Charsets.ISO_8859_1)
    private val xref: Int
    private val entries: Int
    private val size: Int
    val chart: String
    val grid: String

    init {
        val footerAt = source.lastIndexOf("startxref")
        require(footerAt in 1 until source.length)
        val footer = Regex("""startxref\s+(\d{1,7})\s+%%EOF\s*""")
            .matchEntire(source.substring(footerAt)) ?: error("Missing PDF footer")
        xref = footer.groupValues[1].toInt()
        val table = Regex("""xref\r?\n0 (\d{1,4})\r?\n""").matchAt(source, xref)
            ?: error("Unsupported PDF table")
        entries = table.range.last + 1
        size = table.groupValues[1].toInt()
        val rawTrailer = source.substring(entries + size * 20, footerAt)
        require(rawTrailer.startsWith("trailer") && rawTrailer.length < 4096)
        val trailer = normalize(rawTrailer)
        require(listOf("/Encrypt", "/Prev", "/XRefStm").none { it in trailer })

        val catalog = dictionary(reference(trailer, "Root"))
        require("/Type /Catalog " in catalog)
        val pages = dictionary(reference(catalog, "Pages"))
        require("/Type /Pages " in pages)
        val first = dictionary(reference(pages, """Kids\s*\["""))
        require("/Type /Page " in first && "/Rotate 0 " in first)
        val resources = dictionary(reference(first, "Resources"))
        val page = stream(reference(first, "Contents"))
        val form = Regex("""/(Fm\d+) Do """).findAll(page).single()
        chart = page.substring(form.range.last + 1)
        val gridId = reference(resources, form.groupValues[1])
        require("/Subtype /Form " in dictionary(gridId))
        grid = stream(gridId)
    }

    private fun reference(dict: String, key: String) =
        Regex("""/$key\s+(\d{1,4}) 0 R\b""").findAll(dict).single().groupValues[1].toInt()

    private fun offset(id: Int): Int {
        require(id in 1 until size)
        val entry = entries + id * 20
        require(source.startsWith(" 00000 n", entry + 10))
        val start = source.substring(entry, entry + 10).toInt()
        require(start in 1 until xref && source.startsWith("$id 0 obj", start))
        return start
    }

    private fun dictionary(id: Int): String {
        val start = offset(id)
        val end = source.indexOf("endobj", start)
        require(end in start until xref)
        val marker = source.indexOf("\nstream\n", start)
        val limit = if (marker in start until end) marker else end
        require(limit - start <= 8192)
        return normalize(source.substring(start, limit).substringAfter("obj")).trim()
            .also { require(it.startsWith("<<") && it.endsWith(">>")) }
    }

    private fun stream(id: Int): String {
        val dict = dictionary(id)
        require("/Filter /FlateDecode " in dict && "/DecodeParms" !in dict)
        val length = Regex("""/Length (\d{1,7}) (?=[/>])""").findAll(dict).single().groupValues[1].toInt()
        val objectStart = offset(id)
        val marker = source.indexOf("\nstream\n", objectStart)
        require(marker in objectStart..objectStart + 8192)
        val start = marker + "\nstream\n".length
        require(start + length < xref && source.startsWith("\nendstream\nendobj", start + length))
        // Bound both the page text and grid, even for highly compressed files.
        val inflater = Inflater()
        try {
            inflater.setInput(bytes, start, length)
            val output = ByteArray(96 * 1024)
            val count = inflater.inflate(output)
            require(inflater.finished() && inflater.remaining == 0)
            return normalize(String(output, 0, count, Charsets.ISO_8859_1))
        } finally {
            inflater.end()
        }
    }

    // Remove comments before folding whitespace. Otherwise a commented-out
    // page reference or curve can supply points the PDF viewer never draws.
    private fun normalize(text: String): String = buildString {
        var depth = 0
        var i = 0
        while (i < text.length) {
            val c = text[i++]
            if (c == '%' && depth == 0) {
                while (i < text.length && text[i] != '\r' && text[i] != '\n') i++
                continue
            }
            append(c)
            // Percent signs inside PDF literal strings are ordinary text.
            when (c) {
                '(' -> depth++
                ')' -> {
                    require(depth > 0)
                    depth--
                }
                '\\' -> if (depth > 0 && i < text.length) append(text[i++])
            }
        }
        require(depth == 0)
    }.replace(whitespace, " ")

    private companion object {
        val whitespace = Regex("""\s+""")
    }
}
