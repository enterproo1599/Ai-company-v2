package com.example.data.files

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class DocxGenerator {

    fun generate(
        title: String,
        author: String = "AI Company",
        sections: List<DocxSection>
    ): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zos ->
            // 1. [Content_Types].xml
            zos.putNextEntry(ZipEntry("[Content_Types].xml"))
            zos.write(buildContentTypesXml().toByteArray(StandardCharsets.UTF_8))
            zos.closeEntry()

            // 2. _rels/.rels
            zos.putNextEntry(ZipEntry("_rels/.rels"))
            zos.write(buildRootRelsXml().toByteArray(StandardCharsets.UTF_8))
            zos.closeEntry()

            // 3. word/_rels/document.xml.rels
            zos.putNextEntry(ZipEntry("word/_rels/document.xml.rels"))
            zos.write(buildWordRelsXml().toByteArray(StandardCharsets.UTF_8))
            zos.closeEntry()

            // 4. word/document.xml
            zos.putNextEntry(ZipEntry("word/document.xml"))
            zos.write(buildDocumentXml(title, author, sections).toByteArray(StandardCharsets.UTF_8))
            zos.closeEntry()
        }
        return out.toByteArray()
    }

    private fun buildContentTypesXml(): String = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
  <Default Extension="xml" ContentType="application/xml"/>
  <Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
</Types>""".trimIndent()

    private fun buildRootRelsXml(): String = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>
</Relationships>""".trimIndent()

    private fun buildWordRelsXml(): String = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"/>""".trimIndent()

    private fun buildDocumentXml(title: String, author: String, sections: List<DocxSection>): String {
        val sb = StringBuilder()
        sb.append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
  <w:body>
""")
        // Document Title
        val titleIsAr = hasArabic(title)
        sb.append("""    <w:p>
      <w:pPr>
        <w:jc w:val="${if (titleIsAr) "right" else "left"}"/>
        ${if (titleIsAr) "<w:bidi/>" else ""}
      </w:pPr>
      <w:r>
        <w:rPr>
          <w:b/>
          <w:sz w:val="36"/>
          <w:color w:val="1E3A8A"/>
          ${if (titleIsAr) "<w:rtl/>" else ""}
        </w:rPr>
        <w:t xml:space="preserve">${escapeXml(title)}</w:t>
      </w:r>
    </w:p>
""")
        // Subtitle / Author
        val metaText = "$author • AI Company"
        sb.append("""    <w:p>
      <w:pPr>
        <w:jc w:val="${if (titleIsAr) "right" else "left"}"/>
        ${if (titleIsAr) "<w:bidi/>" else ""}
      </w:pPr>
      <w:r>
        <w:rPr>
          <w:i/>
          <w:sz w:val="20"/>
          <w:color w:val="64748B"/>
          ${if (titleIsAr) "<w:rtl/>" else ""}
        </w:rPr>
        <w:t xml:space="preserve">${escapeXml(metaText)}</w:t>
      </w:r>
    </w:p>
""")

        // Sections
        for (sec in sections) {
            val isAr = hasArabic(sec.heading ?: "") || hasArabic(sec.text)
            if (sec.heading != null) {
                sb.append("""    <w:p>
      <w:pPr>
        <w:jc w:val="${if (isAr) "right" else "left"}"/>
        ${if (isAr) "<w:bidi/>" else ""}
        <w:spacing w:before="240" w:after="120"/>
      </w:pPr>
      <w:r>
        <w:rPr>
          <w:b/>
          <w:sz w:val="28"/>
          <w:color w:val="0F172A"/>
          ${if (isAr) "<w:rtl/>" else ""}
        </w:rPr>
        <w:t xml:space="preserve">${escapeXml(sec.heading)}</w:t>
      </w:r>
    </w:p>
""")
            }

            for (paragraph in sec.text.lines()) {
                val line = paragraph.trim()
                if (line.isEmpty()) continue
                val lineAr = hasArabic(line)
                sb.append("""    <w:p>
      <w:pPr>
        <w:jc w:val="${if (lineAr) "right" else "left"}"/>
        ${if (lineAr) "<w:bidi/>" else ""}
        <w:spacing w:after="120" w:line="276" w:lineRule="auto"/>
      </w:pPr>
      <w:r>
        <w:rPr>
          <w:sz w:val="22"/>
          <w:color w:val="334155"/>
          ${if (lineAr) "<w:rtl/>" else ""}
        </w:rPr>
        <w:t xml:space="preserve">${escapeXml(line)}</w:t>
      </w:r>
    </w:p>
""")
            }
        }

        sb.append("""  </w:body>
</w:document>""")
        return sb.toString()
    }

    private fun escapeXml(text: String): String = text
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")

    private fun hasArabic(text: String): Boolean {
        for (ch in text) {
            val code = ch.code
            if (code in 0x0600..0x06FF || code in 0x0750..0x077F || code in 0xFB50..0xFDFF || code in 0xFE70..0xFEFF) {
                return true
            }
        }
        return false
    }
}

data class DocxSection(
    val heading: String?,
    val text: String
)

class XlsxGenerator {

    fun generate(
        sheetTitle: String = "Sheet1",
        headers: List<String>,
        rows: List<List<Any>>
    ): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zos ->
            // 1. [Content_Types].xml
            zos.putNextEntry(ZipEntry("[Content_Types].xml"))
            zos.write(buildContentTypesXml().toByteArray(StandardCharsets.UTF_8))
            zos.closeEntry()

            // 2. _rels/.rels
            zos.putNextEntry(ZipEntry("_rels/.rels"))
            zos.write(buildRootRelsXml().toByteArray(StandardCharsets.UTF_8))
            zos.closeEntry()

            // 3. xl/_rels/workbook.xml.rels
            zos.putNextEntry(ZipEntry("xl/_rels/workbook.xml.rels"))
            zos.write(buildWorkbookRelsXml().toByteArray(StandardCharsets.UTF_8))
            zos.closeEntry()

            // 4. xl/workbook.xml
            zos.putNextEntry(ZipEntry("xl/workbook.xml"))
            zos.write(buildWorkbookXml(sheetTitle).toByteArray(StandardCharsets.UTF_8))
            zos.closeEntry()

            // 5. xl/worksheets/sheet1.xml
            zos.putNextEntry(ZipEntry("xl/worksheets/sheet1.xml"))
            zos.write(buildWorksheetXml(headers, rows).toByteArray(StandardCharsets.UTF_8))
            zos.closeEntry()
        }
        return out.toByteArray()
    }

    private fun buildContentTypesXml(): String = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
  <Default Extension="xml" ContentType="application/xml"/>
  <Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>
  <Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>
</Types>""".trimIndent()

    private fun buildRootRelsXml(): String = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
</Relationships>""".trimIndent()

    private fun buildWorkbookRelsXml(): String = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
</Relationships>""".trimIndent()

    private fun buildWorkbookXml(sheetTitle: String): String = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
  <sheets>
    <sheet name="${escapeXml(sheetTitle.take(31))}" sheetId="1" r:id="rId1"/>
  </sheets>
</workbook>""".trimIndent()

    private fun buildWorksheetXml(headers: List<String>, rows: List<List<Any>>): String {
        val sb = StringBuilder()
        sb.append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
  <sheetData>
""")
        var rowNum = 1
        // Header Row
        if (headers.isNotEmpty()) {
            sb.append("    <row r=\"$rowNum\">\n")
            headers.forEachIndexed { colIdx, h ->
                val colRef = getColumnRef(colIdx) + rowNum
                sb.append("      <c r=\"$colRef\" t=\"inlineStr\"><is><t>${escapeXml(h)}</t></is></c>\n")
            }
            sb.append("    </row>\n")
            rowNum++
        }

        // Data Rows
        for (r in rows) {
            sb.append("    <row r=\"$rowNum\">\n")
            r.forEachIndexed { colIdx, cellValue ->
                val colRef = getColumnRef(colIdx) + rowNum
                when (cellValue) {
                    is Number -> {
                        sb.append("      <c r=\"$colRef\"><v>$cellValue</v></c>\n")
                    }
                    else -> {
                        val s = cellValue.toString()
                        sb.append("      <c r=\"$colRef\" t=\"inlineStr\"><is><t>${escapeXml(s)}</t></is></c>\n")
                    }
                }
            }
            sb.append("    </row>\n")
            rowNum++
        }

        sb.append("""  </sheetData>
</worksheet>""")
        return sb.toString()
    }

    private fun getColumnRef(colIdx: Int): String {
        var n = colIdx
        var ref = ""
        while (n >= 0) {
            ref = ('A'.code + (n % 26)).toChar() + ref
            n = (n / 26) - 1
        }
        return ref
    }

    private fun escapeXml(text: String): String = text
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")
}
