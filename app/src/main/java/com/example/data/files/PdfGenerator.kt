package com.example.data.files

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.content.res.ResourcesCompat
import com.example.R
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class PdfDocumentSection(
    val title: String? = null,
    val content: String,
    val isBullet: Boolean = false,
    val isCallout: Boolean = false
)

class PdfGenerator(
    private val context: Context? = null
) {
    companion object {
        const val PAGE_WIDTH = 595 // A4 standard width in points
        const val PAGE_HEIGHT = 842 // A4 standard height in points
        const val MARGIN_X = 40f
        const val MARGIN_TOP = 50f
        const val MARGIN_BOTTOM = 50f
        const val PRINTABLE_WIDTH = PAGE_WIDTH - (MARGIN_X * 2)
    }

    private val cairoTypeface: Typeface by lazy {
        try {
            if (context != null) {
                ResourcesCompat.getFont(context, R.font.cairo)
            } else {
                null
            }
        } catch (_: Exception) {
            null
        } ?: Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
    }

    private val cairoBoldTypeface: Typeface by lazy {
        try {
            Typeface.create(cairoTypeface, Typeface.BOLD)
        } catch (_: Exception) {
            Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
    }

    fun generate(
        docTitle: String,
        author: String = "AI Company",
        sections: List<PdfDocumentSection>,
        language: String = "ar"
    ): ByteArray {
        val pdf = PdfDocument()
        val isArabic = language.startsWith("ar", ignoreCase = true) || hasArabic(docTitle) || sections.any { hasArabic(it.content) }
        val alignment = if (isArabic) Layout.Alignment.ALIGN_OPPOSITE else Layout.Alignment.ALIGN_NORMAL

        val titlePaint = TextPaint().apply {
            color = Color.rgb(30, 58, 138)
            textSize = 20f
            typeface = cairoBoldTypeface
            isAntiAlias = true
        }

        val metaPaint = TextPaint().apply {
            color = Color.rgb(100, 116, 139)
            textSize = 10f
            typeface = cairoTypeface
            isAntiAlias = true
        }

        val headingPaint = TextPaint().apply {
            color = Color.rgb(15, 23, 42)
            textSize = 14f
            typeface = cairoBoldTypeface
            isAntiAlias = true
        }

        val bodyPaint = TextPaint().apply {
            color = Color.rgb(51, 65, 85)
            textSize = 11f
            typeface = cairoTypeface
            isAntiAlias = true
        }

        val linePaint = Paint().apply {
            color = Color.rgb(226, 232, 240)
            strokeWidth = 1f
        }

        val calloutBgPaint = Paint().apply {
            color = Color.rgb(241, 245, 249)
            style = Paint.Style.FILL
        }

        val calloutBarPaint = Paint().apply {
            color = Color.rgb(13, 148, 136)
            strokeWidth = 3f
        }

        var currentPageNum = 1
        var page = pdf.startPage(PdfDocument.PageInfo.Builder(PAGE_WIDTH, PAGE_HEIGHT, currentPageNum).create())
        var canvas = page.canvas
        var currentY = MARGIN_TOP

        fun drawHeaderAndFooter(c: Canvas, pageNum: Int) {
            c.drawText(docTitle.take(50), MARGIN_X, MARGIN_TOP - 20f, metaPaint)
            c.drawLine(MARGIN_X, MARGIN_TOP - 12f, PAGE_WIDTH - MARGIN_X, MARGIN_TOP - 12f, linePaint)

            val dateStr = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date())
            c.drawText("$author • $dateStr", MARGIN_X, PAGE_HEIGHT - MARGIN_BOTTOM + 25f, metaPaint)
            val pageStr = if (isArabic) "صفحة $pageNum" else "Page $pageNum"
            val pageStrWidth = metaPaint.measureText(pageStr)
            c.drawText(pageStr, PAGE_WIDTH - MARGIN_X - pageStrWidth, PAGE_HEIGHT - MARGIN_BOTTOM + 25f, metaPaint)
            c.drawLine(MARGIN_X, PAGE_HEIGHT - MARGIN_BOTTOM + 12f, PAGE_WIDTH - MARGIN_X, PAGE_HEIGHT - MARGIN_BOTTOM + 12f, linePaint)
        }

        drawHeaderAndFooter(canvas, currentPageNum)

        val titleLayout = createStaticLayout(docTitle, titlePaint, PRINTABLE_WIDTH.toInt(), alignment)
        titleLayout.draw(canvas, MARGIN_X, currentY)
        currentY += titleLayout.height + 6f

        val authorText = if (isArabic) "إعداد: $author" else "Prepared by: $author"
        val authorLayout = createStaticLayout(authorText, metaPaint, PRINTABLE_WIDTH.toInt(), alignment)
        authorLayout.draw(canvas, MARGIN_X, currentY)
        currentY += authorLayout.height + 16f
        canvas.drawLine(MARGIN_X, currentY, PAGE_WIDTH - MARGIN_X, currentY, linePaint)
        currentY += 16f

        // Draw sections
        for (sec in sections) {
            val headingLayout = if (sec.title != null) createStaticLayout(sec.title, headingPaint, PRINTABLE_WIDTH.toInt(), alignment) else null
            val prefix = if (sec.isBullet) "• " else ""
            val contentText = "$prefix${sec.content}"
            val contentLayout = createStaticLayout(contentText, bodyPaint, (PRINTABLE_WIDTH - (if (sec.isCallout) 20f else 0f)).toInt(), alignment)

            val headingHeight = headingLayout?.let { it.height + 8f } ?: 0f
            val contentHeight = contentLayout.height + (if (sec.isCallout) 20f else 10f)
            val totalSecHeight = headingHeight + contentHeight

            if (currentY + totalSecHeight > PAGE_HEIGHT - MARGIN_BOTTOM) {
                pdf.finishPage(page)
                currentPageNum++
                page = pdf.startPage(PdfDocument.PageInfo.Builder(PAGE_WIDTH, PAGE_HEIGHT, currentPageNum).create())
                canvas = page.canvas
                drawHeaderAndFooter(canvas, currentPageNum)
                currentY = MARGIN_TOP + 10f
            }

            if (headingLayout != null) {
                headingLayout.draw(canvas, MARGIN_X, currentY)
                currentY += headingHeight
            }

            if (sec.isCallout) {
                val calloutTop = currentY
                val calloutBottom = currentY + contentLayout.height + 14f
                canvas.drawRect(MARGIN_X, calloutTop, PAGE_WIDTH - MARGIN_X, calloutBottom, calloutBgPaint)
                if (isArabic) {
                    canvas.drawLine(PAGE_WIDTH - MARGIN_X, calloutTop, PAGE_WIDTH - MARGIN_X, calloutBottom, calloutBarPaint)
                } else {
                    canvas.drawLine(MARGIN_X, calloutTop, MARGIN_X, calloutBottom, calloutBarPaint)
                }
                contentLayout.draw(canvas, MARGIN_X + 10f, currentY + 7f)
                currentY = calloutBottom + 12f
            } else {
                contentLayout.draw(canvas, MARGIN_X, currentY)
                currentY += contentLayout.height + 10f
            }
        }

        pdf.finishPage(page)

        val out = ByteArrayOutputStream()
        pdf.writeTo(out)
        pdf.close()
        return out.toByteArray()
    }

    private fun hasArabic(text: String): Boolean {
        for (ch in text) {
            val code = ch.code
            if (code in 0x0600..0x06FF || code in 0x0750..0x077F || code in 0xFB50..0xFDFF || code in 0xFE70..0xFEFF) {
                return true
            }
        }
        return false
    }

    @Suppress("DEPRECATION")
    private fun createStaticLayout(
        text: CharSequence,
        paint: TextPaint,
        width: Int,
        alignment: Layout.Alignment
    ): StaticLayout {
        val safeWidth = maxOf(10, width)
        return StaticLayout.Builder.obtain(text, 0, text.length, paint, safeWidth)
            .setAlignment(alignment)
            .setLineSpacing(0f, 1.2f)
            .setIncludePad(false)
            .build()
    }

    private fun StaticLayout.draw(canvas: Canvas, x: Float, y: Float) {
        canvas.save()
        canvas.translate(x, y)
        this.draw(canvas)
        canvas.restore()
    }
}
