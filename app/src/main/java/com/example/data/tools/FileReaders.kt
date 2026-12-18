package com.example.data.tools

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.Base64
import android.util.Xml
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.zip.Inflater
import java.util.zip.ZipInputStream

data class ReadFileResult(
    val text: String,
    val mime: String,
    val imageBase64Previews: List<String> = emptyList(),
    val note: String? = null
)

/**
 * Multi-format file readers per Section 8:
 * - PDF: pure-Kotlin PDF text stream extractor + PdfRenderer bitmap fallback for vision-capable models
 * - DOCX / XLSX: ZipInputStream + XmlPullParser (no Apache POI)
 * - CSV, TXT, MD, JSON, XML, ZIP, KML/KMZ, and Images
 */
class FileReaders(
    private val maxChars: Int = 16_000
) {
    private val prettyJson = Json { ignoreUnknownKeys = true; prettyPrint = true }

    suspend fun readBytes(
        fileName: String,
        mime: String?,
        bytes: ByteArray,
        tempCacheDir: File? = null
    ): Result<ReadFileResult> = withContext(Dispatchers.IO) {
        runCatching {
            val ext = fileName.substringAfterLast('.', "").lowercase()
            val normalizedMime = mime?.lowercase().orEmpty()

            when {
                ext == "pdf" || normalizedMime == "application/pdf" ->
                    readPdf(bytes, tempCacheDir)
                ext == "docx" || normalizedMime == "application/vnd.openxmlformats-officedocument.wordprocessingml.document" ->
                    ReadFileResult(readDocx(bytes), "application/vnd.openxmlformats-officedocument.wordprocessingml.document")
                ext == "xlsx" || normalizedMime == "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" ->
                    ReadFileResult(readXlsx(bytes), "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
                ext == "kmz" || normalizedMime == "application/vnd.google-earth.kmz" ->
                    ReadFileResult(readKmz(bytes), "application/vnd.google-earth.kmz")
                ext == "kml" || normalizedMime == "application/vnd.google-earth.kml+xml" ->
                    ReadFileResult(readKml(ByteArrayInputStream(bytes)), "application/vnd.google-earth.kml+xml")
                ext == "zip" || normalizedMime == "application/zip" ->
                    ReadFileResult(readZipSummary(bytes), "application/zip")
                ext == "csv" || normalizedMime == "text/csv" ->
                    ReadFileResult(summarizeCsv(bytes.toString(StandardCharsets.UTF_8)), "text/csv")
                ext == "json" || normalizedMime == "application/json" -> {
                    val raw = bytes.toString(StandardCharsets.UTF_8)
                    val formatted = runCatching {
                        prettyJson.encodeToString(kotlinx.serialization.json.JsonElement.serializer(), Json.parseToJsonElement(raw))
                    }.getOrDefault(raw)
                    ReadFileResult(formatted.take(maxChars), "application/json")
                }
                ext == "xml" || normalizedMime.endsWith("/xml") || normalizedMime == "text/xml" ->
                    ReadFileResult(readGenericXml(ByteArrayInputStream(bytes)), "text/xml")
                normalizedMime.startsWith("image/") || ext in listOf("png", "jpg", "jpeg", "webp") ->
                    readImage(ext, normalizedMime, bytes)
                else ->
                    ReadFileResult(bytes.toString(StandardCharsets.UTF_8).take(maxChars), normalizedMime.ifBlank { "text/plain" })
            }
        }
    }

    fun readDocx(bytes: ByteArray): String {
        val sb = StringBuilder()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory && entry.name.equals("word/document.xml", ignoreCase = true)) {
                    val parser = newPullParser(zis)
                    var event = parser.eventType
                    while (event != XmlPullParser.END_DOCUMENT) {
                        when (event) {
                            XmlPullParser.START_TAG -> {
                                when (parser.name.substringAfter(':')) {
                                    "t" -> sb.append(parser.nextText())
                                    "tab" -> sb.append('\t')
                                    "br" -> sb.append('\n')
                                }
                            }
                            XmlPullParser.END_TAG -> {
                                if (parser.name.substringAfter(':') == "p") {
                                    sb.append('\n')
                                }
                            }
                        }
                        event = parser.next()
                    }
                    break
                }
                entry = zis.nextEntry
            }
        }
        val out = sb.toString().trim()
        require(out.isNotEmpty() || hasZipEntry(bytes, "word/document.xml")) {
            "Invalid DOCX: word/document.xml missing or unreadable."
        }
        return out.take(maxChars)
    }

    fun readXlsx(bytes: ByteArray): String {
        val sharedStrings = mutableListOf<String>()
        val sheetEntries = linkedMapOf<String, ByteArray>()

        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    val name = entry.name
                    if (name.equals("xl/sharedStrings.xml", ignoreCase = true)) {
                        sharedStrings.addAll(parseSharedStrings(zis.readBytesNoClose()))
                    } else if (name.startsWith("xl/worksheets/sheet", ignoreCase = true) && name.endsWith(".xml")) {
                        sheetEntries[name] = zis.readBytesNoClose()
                    }
                }
                entry = zis.nextEntry
            }
        }

        require(sheetEntries.isNotEmpty()) {
            "Invalid XLSX: no worksheet XML files found."
        }

        val out = StringBuilder()
        sheetEntries.entries.sortedBy { it.key }.forEach { (sheetName, sheetBytes) ->
            out.appendLine("=== Sheet: ${sheetName.substringAfterLast('/')} ===")
            val rows = parseSheetXml(sheetBytes, sharedStrings)
            rows.forEach { row ->
                out.appendLine(row.joinToString(", ") { cell ->
                    if (cell.contains(',') || cell.contains('"')) "\"${cell.replace("\"", "\"\"")}\"" else cell
                })
            }
            out.appendLine()
        }
        return out.toString().trim().take(maxChars)
    }

    private fun parseSharedStrings(xmlBytes: ByteArray): List<String> {
        val result = mutableListOf<String>()
        val parser = newPullParser(ByteArrayInputStream(xmlBytes))
        var inSi = false
        val current = StringBuilder()
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    val tag = parser.name.substringAfter(':')
                    if (tag == "si") {
                        inSi = true
                        current.setLength(0)
                    } else if (inSi && tag == "t") {
                        current.append(parser.nextText())
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (parser.name.substringAfter(':') == "si") {
                        result.add(current.toString())
                        inSi = false
                    }
                }
            }
            event = parser.next()
        }
        return result
    }

    private fun parseSheetXml(xmlBytes: ByteArray, sharedStrings: List<String>): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        var currentRow = mutableListOf<String>()
        var currentType: String? = null
        var currentVal = StringBuilder()
        var readingV = false
        var readingT = false

        val parser = newPullParser(ByteArrayInputStream(xmlBytes))
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    when (parser.name.substringAfter(':')) {
                        "row" -> currentRow = mutableListOf()
                        "c" -> {
                            currentType = parser.getAttributeValue(null, "t")
                            currentVal.setLength(0)
                        }
                        "v" -> readingV = true
                        "t" -> readingT = true
                    }
                }
                XmlPullParser.TEXT -> {
                    if (readingV || readingT) {
                        currentVal.append(parser.text.orEmpty())
                    }
                }
                XmlPullParser.END_TAG -> {
                    when (parser.name.substringAfter(':')) {
                        "v" -> readingV = false
                        "t" -> readingT = false
                        "c" -> {
                            val raw = currentVal.toString().trim()
                            val resolved = when (currentType) {
                                "s" -> raw.toIntOrNull()?.let { sharedStrings.getOrNull(it) } ?: raw
                                "b" -> if (raw == "1") "TRUE" else "FALSE"
                                else -> raw
                            }
                            currentRow.add(resolved)
                            currentType = null
                        }
                        "row" -> {
                            if (currentRow.isNotEmpty()) {
                                rows.add(currentRow)
                            }
                        }
                    }
                }
            }
            event = parser.next()
        }
        return rows
    }

    fun readKml(input: InputStream): String {
        val parser = newPullParser(input)
        val out = StringBuilder()
        var inPlacemark = false
        var activeTag: String? = null
        var name = ""
        var desc = ""
        var coords = ""

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    val tag = parser.name.substringAfter(':')
                    if (tag == "Placemark") {
                        inPlacemark = true
                        name = ""
                        desc = ""
                        coords = ""
                    } else if (inPlacemark && tag in setOf("name", "description", "coordinates")) {
                        activeTag = tag
                    }
                }
                XmlPullParser.TEXT -> {
                    if (inPlacemark && activeTag != null) {
                        val txt = parser.text.orEmpty().trim()
                        when (activeTag) {
                            "name" -> name += txt
                            "description" -> desc += txt
                            "coordinates" -> coords += txt
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    val tag = parser.name.substringAfter(':')
                    if (tag == activeTag) activeTag = null
                    if (tag == "Placemark") {
                        inPlacemark = false
                        out.appendLine("Placemark: ${name.ifBlank { "Unnamed" }}")
                        if (coords.isNotBlank()) out.appendLine("  Coordinates: $coords")
                        if (desc.isNotBlank()) out.appendLine("  Description: ${desc.take(300)}")
                    }
                }
            }
            event = parser.next()
        }
        return out.toString().trim().ifBlank { "KML parsed with 0 placemarks." }.take(maxChars)
    }

    fun readKmz(bytes: ByteArray): String {
        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory && entry.name.endsWith(".kml", ignoreCase = true)) {
                    return readKml(ByteArrayInputStream(zis.readBytesNoClose()))
                }
                entry = zis.nextEntry
            }
        }
        throw IllegalArgumentException("Invalid KMZ archive: no .kml entry found.")
    }

    fun readZipSummary(bytes: ByteArray): String {
        val out = StringBuilder()
        var entryCount = 0
        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                entryCount++
                out.appendLine("- ${entry.name} (${entry.size} bytes)")
                if (!entry.isDirectory && out.length < maxChars - 1000) {
                    val lower = entry.name.lowercase()
                    if (lower.endsWith(".txt") || lower.endsWith(".md") || lower.endsWith(".csv") || lower.endsWith(".json")) {
                        val preview = zis.readBytesNoClose().toString(StandardCharsets.UTF_8).take(1200)
                        out.appendLine("  Preview: $preview")
                    }
                }
                entry = zis.nextEntry
            }
        }
        require(entryCount > 0) { "ZIP archive is empty or corrupted." }
        return "ZIP Archive ($entryCount entries):\n${out.toString().trim()}".take(maxChars)
    }

    private fun summarizeCsv(raw: String): String {
        val lines = raw.lines().filter { it.isNotBlank() }
        val header = lines.firstOrNull().orEmpty()
        return buildString {
            appendLine("CSV Rows: ${lines.size}")
            if (header.isNotBlank()) appendLine("Header: $header")
            append(lines.joinToString("\n"))
        }.take(maxChars)
    }

    private fun readGenericXml(input: InputStream): String {
        val parser = newPullParser(input)
        val out = StringBuilder()
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT && out.length < maxChars) {
            when (event) {
                XmlPullParser.START_TAG -> out.append("<${parser.name}> ")
                XmlPullParser.TEXT -> {
                    val t = parser.text?.trim().orEmpty()
                    if (t.isNotEmpty()) out.append(t).append(' ')
                }
            }
            event = parser.next()
        }
        return out.toString().trim().take(maxChars)
    }

    private fun readPdf(bytes: ByteArray, tempCacheDir: File?): ReadFileResult {
        val header = bytes.take(5).toByteArray().toString(StandardCharsets.ISO_8859_1)
        require(header.startsWith("%PDF-")) { "Invalid PDF header." }

        val extractedText = extractTextFromPdfBytes(bytes).trim()
        if (extractedText.isNotBlank()) {
            return ReadFileResult(
                text = extractedText.take(maxChars),
                mime = "application/pdf",
                note = "Extracted text via built-in PDF stream parser."
            )
        }

        // Fallback: render up to 3 pages via PdfRenderer for vision-capable models
        val cacheBase = tempCacheDir ?: File(System.getProperty("java.io.tmpdir") ?: "/tmp")
        val tmpPdf = File.createTempFile("pdf_render_", ".pdf", cacheBase)
        try {
            tmpPdf.writeBytes(bytes)
            val previews = renderPdfPagesToBase64(tmpPdf, maxPages = 3)
            if (previews.isNotEmpty()) {
                return ReadFileResult(
                    text = "[Scanned or image-only PDF: extracted 0 text characters; rendered ${previews.size} page image(s) for a vision-capable model.]",
                    mime = "application/pdf",
                    imageBase64Previews = previews,
                    note = "Vision fallback images attached."
                )
            }
        } catch (ex: Throwable) {
            throw IllegalStateException("PDF contains no extractable text and PdfRenderer fallback failed: ${ex.message}", ex)
        } finally {
            tmpPdf.delete()
        }

        throw IllegalStateException("PDF contains no extractable text and no pages could be rendered.")
    }

    private fun renderPdfPagesToBase64(pdfFile: File, maxPages: Int): List<String> {
        val pfd = ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY)
        val previews = mutableListOf<String>()
        pfd.use { descriptor ->
            PdfRenderer(descriptor).use { renderer ->
                val count = renderer.pageCount.coerceAtMost(maxPages)
                for (i in 0 until count) {
                    renderer.openPage(i).use { page ->
                        val bitmap = Bitmap.createBitmap(
                            page.width.coerceAtLeast(1),
                            page.height.coerceAtLeast(1),
                            Bitmap.Config.ARGB_8888
                        )
                        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        val baos = ByteArrayOutputStream()
                        bitmap.compress(Bitmap.CompressFormat.PNG, 85, baos)
                        bitmap.recycle()
                        previews.add(Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP))
                    }
                }
            }
        }
        return previews
    }

    private fun readImage(ext: String, mime: String, bytes: ByteArray): ReadFileResult {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        val resolvedMime = mime.ifBlank { if (ext == "png") "image/png" else "image/jpeg" }
        val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
        val info = "Image file (${resolvedMime}, ${opts.outWidth}x${opts.outHeight}, ${bytes.size} bytes). Use vision capability to inspect."
        return ReadFileResult(
            text = info,
            mime = resolvedMime,
            imageBase64Previews = listOf(b64)
        )
    }

    private fun hasZipEntry(bytes: ByteArray, entryName: String): Boolean {
        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            var e = zis.nextEntry
            while (e != null) {
                if (e.name.equals(entryName, ignoreCase = true)) return true
                e = zis.nextEntry
            }
        }
        return false
    }

    private fun newPullParser(input: InputStream): XmlPullParser {
        return Xml.newPullParser().apply {
            setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            setInput(input, "UTF-8")
        }
    }

    private fun ZipInputStream.readBytesNoClose(): ByteArray {
        val buffer = ByteArrayOutputStream()
        val chunk = ByteArray(4096)
        var n: Int
        while (read(chunk).also { n = it } != -1) {
            buffer.write(chunk, 0, n)
        }
        return buffer.toByteArray()
    }

    companion object {
        /**
         * Pure-Kotlin PDF text stream extractor supporting uncompressed and FlateDecode streams,
         * handling `(...) Tj`, `[...] TJ`, and `<hex> Tj` operators.
         */
        fun extractTextFromPdfBytes(pdfBytes: ByteArray): String {
            val latin = pdfBytes.toString(StandardCharsets.ISO_8859_1)
            val collected = StringBuilder()
            var searchFrom = 0
            while (true) {
                val streamIdx = latin.indexOf("stream", searchFrom)
                if (streamIdx < 0) break
                val afterKeyword = streamIdx + "stream".length
                val contentStart = when {
                    latin.startsWith("\r\n", afterKeyword) -> afterKeyword + 2
                    latin.startsWith("\n", afterKeyword) -> afterKeyword + 1
                    else -> {
                        searchFrom = afterKeyword
                        continue
                    }
                }
                val endIdx = latin.indexOf("endstream", contentStart)
                if (endIdx < 0) break

                val headerWindow = latin.substring((streamIdx - 250).coerceAtLeast(0), streamIdx)
                val rawChunk = pdfBytes.copyOfRange(contentStart, endIdx)
                val decodedChunk = if (headerWindow.contains("/FlateDecode")) {
                    inflateZlib(rawChunk) ?: rawChunk
                } else {
                    rawChunk
                }
                val streamText = decodedChunk.toString(StandardCharsets.ISO_8859_1)
                extractPdfOperators(streamText, collected)
                searchFrom = endIdx + "endstream".length
            }
            // Fallback for simple literal streams not caught above
            if (collected.isBlank()) {
                extractPdfOperators(latin, collected)
            }
            return collected.toString().replace(Regex("[ \t]+"), " ").trim()
        }

        private fun inflateZlib(data: ByteArray): ByteArray? = runCatching {
            val inflater = Inflater()
            try {
                inflater.setInput(data)
                val out = ByteArrayOutputStream()
                val buf = ByteArray(4096)
                while (!inflater.finished()) {
                    val count = inflater.inflate(buf)
                    if (count == 0 && inflater.needsInput()) break
                    if (count > 0) out.write(buf, 0, count)
                }
                out.toByteArray()
            } finally {
                inflater.end()
            }
        }.getOrNull()

        private fun extractPdfOperators(content: String, out: StringBuilder) {
            val tjRegex = Regex("""\(([^()\\]*(?:\\.[^()\\]*)*)\)\s*Tj""")
            val tjArrayRegex = Regex("""\[(.*?)]\s*TJ""", RegexOption.DOT_MATCHES_ALL)
            val innerParenRegex = Regex("""\(([^()\\]*(?:\\.[^()\\]*)*)\)""")

            tjRegex.findAll(content).forEach { match ->
                val text = unescapePdfLiteral(match.groupValues[1])
                if (text.isNotBlank()) out.append(text).append(' ')
            }
            tjArrayRegex.findAll(content).forEach { match ->
                innerParenRegex.findAll(match.groupValues[1]).forEach { inner ->
                    val text = unescapePdfLiteral(inner.groupValues[1])
                    if (text.isNotBlank()) out.append(text)
                }
                out.append(' ')
            }
        }

        private fun unescapePdfLiteral(raw: String): String {
            val sb = StringBuilder()
            var i = 0
            while (i < raw.length) {
                val c = raw[i]
                if (c == '\\' && i + 1 < raw.length) {
                    val next = raw[i + 1]
                    when (next) {
                        'n' -> { sb.append('\n'); i += 2 }
                        'r' -> { sb.append('\r'); i += 2 }
                        't' -> { sb.append('\t'); i += 2 }
                        '(', ')', '\\' -> { sb.append(next); i += 2 }
                        else -> { sb.append(next); i += 2 }
                    }
                } else {
                    sb.append(c)
                    i++
                }
            }
            return sb.toString()
        }
    }
}
