package com.example.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

object ContextMeterColorThresholds {
    const val AMBER_START = 55
    const val RED_START = 85

    fun tierName(percent: Int): String = when {
        percent >= RED_START -> "critical"
        percent >= AMBER_START -> "warning"
        else -> "healthy"
    }
}

/**
 * Compact header ring showing real context usage %: green (<55%), amber (55-85%), red (>85%).
 */
@Composable
fun ContextMeterRing(
    percent: Int,
    modifier: Modifier = Modifier,
    ringSize: Dp = 24.dp,
    warningUnknownWindow: Boolean = false,
    onClick: (() -> Unit)? = null
) {
    val clamped = percent.coerceIn(0, 100)
    val sweep = (clamped / 100f) * 360f
    val color = when {
        clamped >= ContextMeterColorThresholds.RED_START -> MaterialTheme.colorScheme.error
        clamped >= ContextMeterColorThresholds.AMBER_START -> Color(0xFFD97706)
        else -> Color(0xFF16A34A)
    }
    val trackColor = MaterialTheme.colorScheme.surfaceVariant
    val label = if (warningUnknownWindow) "$clamped% (~32k)" else "$clamped%"

    val baseMod = modifier
        .testTag("context_meter_ring")
        .semantics { contentDescription = "Context usage $label (${ContextMeterColorThresholds.tierName(clamped)})" }
    val clickableMod = if (onClick != null) {
        baseMod
            .minimumInteractiveComponentSize()
            .clickable(onClick = onClick)
    } else baseMod

    Row(
        modifier = clickableMod.padding(horizontal = 6.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(modifier = Modifier.size(ringSize), contentAlignment = Alignment.Center) {
            Canvas(modifier = Modifier.size(ringSize)) {
                val stroke = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round)
                drawArc(
                    color = trackColor,
                    startAngle = 0f,
                    sweepAngle = 360f,
                    useCenter = false,
                    style = stroke
                )
                drawArc(
                    color = color,
                    startAngle = -90f,
                    sweepAngle = sweep,
                    useCenter = false,
                    style = stroke
                )
            }
        }
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = color
        )
    }
}
