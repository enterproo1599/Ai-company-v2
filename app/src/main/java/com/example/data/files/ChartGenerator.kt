package com.example.data.files

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import java.io.ByteArrayOutputStream
import kotlin.math.cos
import kotlin.math.sin

enum class ChartType {
    BAR,
    DONUT,
    LINE
}

data class ChartDataItem(
    val label: String,
    val value: Double,
    val color: Int? = null
)

class ChartGenerator {

    private val defaultPalette = listOf(
        Color.rgb(30, 58, 138),   // Deep Navy (#1E3A8A)
        Color.rgb(13, 148, 136),  // Teal (#0D9488)
        Color.rgb(217, 119, 6),   // Amber (#D97706)
        Color.rgb(124, 58, 237),  // Purple (#7C3AED)
        Color.rgb(225, 29, 72),   // Rose (#E11D48)
        Color.rgb(2, 132, 199),   // Sky (#0284C7)
        Color.rgb(22, 163, 74)    // Emerald (#16A34A)
    )

    fun generate(
        title: String,
        type: ChartType,
        items: List<ChartDataItem>,
        width: Int = 800,
        height: Int = 500
    ): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        // Background
        canvas.drawColor(Color.WHITE)

        val titlePaint = Paint().apply {
            color = Color.rgb(15, 23, 42) // Slate 900
            textSize = 24f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            isAntiAlias = true
        }

        val labelPaint = Paint().apply {
            color = Color.rgb(71, 85, 105) // Slate 600
            textSize = 14f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            isAntiAlias = true
        }

        val gridPaint = Paint().apply {
            color = Color.rgb(241, 245, 249) // Slate 100
            strokeWidth = 1.5f
            isAntiAlias = true
        }

        // Draw title
        canvas.drawText(title, 40f, 50f, titlePaint)

        when (type) {
            ChartType.BAR -> drawBarChart(canvas, items, width, height, labelPaint, gridPaint)
            ChartType.DONUT -> drawDonutChart(canvas, items, width, height, labelPaint)
            ChartType.LINE -> drawLineChart(canvas, items, width, height, labelPaint, gridPaint)
        }

        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        bitmap.recycle()
        return out.toByteArray()
    }

    private fun drawBarChart(
        canvas: Canvas,
        items: List<ChartDataItem>,
        width: Int,
        height: Int,
        labelPaint: Paint,
        gridPaint: Paint
    ) {
        if (items.isEmpty()) return
        val plotLeft = 80f
        val plotRight = width - 40f
        val plotTop = 90f
        val plotBottom = height - 80f
        val plotHeight = plotBottom - plotTop
        val plotWidth = plotRight - plotLeft

        val maxValue = items.maxOfOrNull { it.value }?.takeIf { it > 0.0 } ?: 1.0

        // Grid lines (4 horizontal steps)
        for (i in 0..4) {
            val stepY = plotBottom - (plotHeight * (i / 4.0)).toFloat()
            canvas.drawLine(plotLeft, stepY, plotRight, stepY, gridPaint)
            val stepVal = (maxValue * (i / 4.0))
            val valStr = if (stepVal >= 100) "%.0f".format(stepVal) else "%.1f".format(stepVal)
            canvas.drawText(valStr, 20f, stepY + 5f, labelPaint)
        }

        val barCount = items.size
        val totalSlotWidth = plotWidth / barCount
        val barWidth = minOf(60f, totalSlotWidth * 0.65f)

        val barPaint = Paint().apply {
            style = Paint.Style.FILL
            isAntiAlias = true
        }

        items.forEachIndexed { idx, item ->
            val color = item.color ?: defaultPalette[idx % defaultPalette.size]
            barPaint.color = color

            val centerX = plotLeft + (idx * totalSlotWidth) + (totalSlotWidth / 2f)
            val barLeft = centerX - (barWidth / 2f)
            val barRight = centerX + (barWidth / 2f)

            val barHeight = (plotHeight * (item.value / maxValue)).toFloat().coerceIn(0f, plotHeight)
            val barTop = plotBottom - barHeight

            val rect = RectF(barLeft, barTop, barRight, plotBottom)
            canvas.drawRoundRect(rect, 6f, 6f, barPaint)

            // Value label above bar
            val valText = if (item.value % 1.0 == 0.0) item.value.toLong().toString() else "%.1f".format(item.value)
            val valWidth = labelPaint.measureText(valText)
            canvas.drawText(valText, centerX - (valWidth / 2f), maxOf(plotTop + 15f, barTop - 8f), labelPaint)

            // Category label below axis
            val catText = item.label.take(12)
            val catWidth = labelPaint.measureText(catText)
            canvas.drawText(catText, centerX - (catWidth / 2f), plotBottom + 25f, labelPaint)
        }
    }

    private fun drawDonutChart(
        canvas: Canvas,
        items: List<ChartDataItem>,
        width: Int,
        height: Int,
        labelPaint: Paint
    ) {
        if (items.isEmpty()) return
        val total = items.sumOf { it.value }.takeIf { it > 0.0 } ?: 1.0

        val centerX = width * 0.38f
        val centerY = height * 0.52f
        val outerRadius = minOf(width * 0.28f, height * 0.35f)
        val innerRadius = outerRadius * 0.55f

        val outerOval = RectF(centerX - outerRadius, centerY - outerRadius, centerX + outerRadius, centerY + outerRadius)
        val arcPaint = Paint().apply {
            style = Paint.Style.FILL
            isAntiAlias = true
        }

        var startAngle = -90f
        items.forEachIndexed { idx, item ->
            val sweepAngle = ((item.value / total) * 360.0).toFloat()
            arcPaint.color = item.color ?: defaultPalette[idx % defaultPalette.size]
            canvas.drawArc(outerOval, startAngle, sweepAngle, true, arcPaint)
            startAngle += sweepAngle
        }

        // Center cutout for donut
        val holePaint = Paint().apply {
            color = Color.WHITE
            style = Paint.Style.FILL
            isAntiAlias = true
        }
        canvas.drawCircle(centerX, centerY, innerRadius, holePaint)

        // Draw Legend on the right side
        val legendLeft = width * 0.70f
        var legendY = height * 0.25f

        val legendSquarePaint = Paint().apply {
            style = Paint.Style.FILL
            isAntiAlias = true
        }

        items.forEachIndexed { idx, item ->
            val color = item.color ?: defaultPalette[idx % defaultPalette.size]
            legendSquarePaint.color = color
            canvas.drawRect(legendLeft, legendY - 12f, legendLeft + 14f, legendY + 2f, legendSquarePaint)

            val pct = ((item.value / total) * 100).toInt()
            val legendText = "${item.label.take(14)}: $pct%"
            canvas.drawText(legendText, legendLeft + 22f, legendY, labelPaint)
            legendY += 28f
        }
    }

    private fun drawLineChart(
        canvas: Canvas,
        items: List<ChartDataItem>,
        width: Int,
        height: Int,
        labelPaint: Paint,
        gridPaint: Paint
    ) {
        if (items.isEmpty()) return
        val plotLeft = 80f
        val plotRight = width - 40f
        val plotTop = 90f
        val plotBottom = height - 80f
        val plotHeight = plotBottom - plotTop
        val plotWidth = plotRight - plotLeft

        val maxValue = items.maxOfOrNull { it.value }?.takeIf { it > 0.0 } ?: 1.0

        for (i in 0..4) {
            val stepY = plotBottom - (plotHeight * (i / 4.0)).toFloat()
            canvas.drawLine(plotLeft, stepY, plotRight, stepY, gridPaint)
            val stepVal = (maxValue * (i / 4.0))
            val valStr = if (stepVal >= 100) "%.0f".format(stepVal) else "%.1f".format(stepVal)
            canvas.drawText(valStr, 20f, stepY + 5f, labelPaint)
        }

        val count = items.size
        val stepX = if (count > 1) plotWidth / (count - 1) else plotWidth

        val linePath = Path()
        val fillPath = Path()
        val points = mutableListOf<Pair<Float, Float>>()

        items.forEachIndexed { idx, item ->
            val x = plotLeft + (idx * stepX)
            val y = plotBottom - ((item.value / maxValue) * plotHeight).toFloat()
            points.add(x to y)
            if (idx == 0) {
                linePath.moveTo(x, y)
                fillPath.moveTo(x, plotBottom)
                fillPath.lineTo(x, y)
            } else {
                linePath.lineTo(x, y)
                fillPath.lineTo(x, y)
            }
        }
        if (points.isNotEmpty()) {
            fillPath.lineTo(points.last().first, plotBottom)
            fillPath.close()
        }

        // Fill area under line
        val fillPaint = Paint().apply {
            color = Color.argb(40, 13, 148, 136) // Teal translucent
            style = Paint.Style.FILL
            isAntiAlias = true
        }
        canvas.drawPath(fillPath, fillPaint)

        // Line stroke
        val strokePaint = Paint().apply {
            color = Color.rgb(13, 148, 136) // Teal
            style = Paint.Style.STROKE
            strokeWidth = 3.5f
            isAntiAlias = true
        }
        canvas.drawPath(linePath, strokePaint)

        // Points & Labels
        val dotPaint = Paint().apply {
            color = Color.rgb(30, 58, 138) // Deep Navy
            style = Paint.Style.FILL
            isAntiAlias = true
        }
        points.forEachIndexed { idx, (x, y) ->
            canvas.drawCircle(x, y, 5f, dotPaint)
            val valStr = items[idx].value.toInt().toString()
            canvas.drawText(valStr, x - 10f, y - 10f, labelPaint)

            val catStr = items[idx].label.take(8)
            val catW = labelPaint.measureText(catStr)
            canvas.drawText(catStr, x - (catW / 2f), plotBottom + 25f, labelPaint)
        }
    }
}
