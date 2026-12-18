package com.example.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.domain.models.EmployeeStatus
import com.example.ui.theme.LocalSemanticColors
import kotlinx.serialization.json.Json
import kotlin.math.abs

private val jsonParser = Json { ignoreUnknownKeys = true }

fun parseStringListJson(raw: String): List<String> =
    runCatching { jsonParser.decodeFromString<List<String>>(raw) }.getOrDefault(emptyList())

@Composable
fun SpecialistAvatar(
    name: String,
    avatarSeed: String,
    status: EmployeeStatus,
    size: Dp = 44.dp
) {
    val hash = abs(avatarSeed.hashCode())
    val palette = listOf(
        Color(0xFF1D4ED8) to Color(0xFF0EA5E9),
        Color(0xFF0F766E) to Color(0xFF14B8A6),
        Color(0xFF4338CA) to Color(0xFF6366F1),
        Color(0xFFB45309) to Color(0xFFF59E0B),
        Color(0xFF9333EA) to Color(0xFFC084FC),
        Color(0xFF0369A1) to Color(0xFF38BDF8)
    )
    val (c1, c2) = palette[hash % palette.size]
    val initials = name.trim()
        .split(Regex("\\s+"))
        .filter { it.isNotBlank() && !it.startsWith("Dr.") }
        .take(2)
        .joinToString("") { it.first().uppercaseChar().toString() }
        .ifBlank { "AI" }

    val semantic = LocalSemanticColors.current
    val statusColor = when (status) {
        EmployeeStatus.ACTIVE -> semantic.healthy
        EmployeeStatus.DORMANT -> semantic.warning
        EmployeeStatus.FIRED -> semantic.danger
    }

    Box(modifier = Modifier.size(size)) {
        Canvas(
            modifier = Modifier
                .matchParentSize()
                .clip(CircleShape)
        ) {
            drawRect(
                brush = Brush.linearGradient(
                    colors = listOf(c1, c2),
                    start = Offset.Zero,
                    end = Offset(this.size.width, this.size.height)
                )
            )
            // Subtle geometric accent arc
            drawCircle(
                color = Color.White.copy(alpha = 0.16f),
                radius = this.size.minDimension * 0.42f,
                center = Offset(this.size.width * 0.8f, this.size.height * 0.2f)
            )
        }
        Text(
            text = initials,
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
            color = Color.White,
            modifier = Modifier.align(Alignment.Center)
        )
        Box(
            modifier = Modifier
                .size(12.dp)
                .align(Alignment.BottomEnd)
                .clip(CircleShape)
                .background(statusColor)
                .border(2.dp, MaterialTheme.colorScheme.surface, CircleShape)
        )
    }
}

@Composable
fun EmployeeStatusBadge(status: EmployeeStatus) {
    val semantic = LocalSemanticColors.current
    val (color, label) = when (status) {
        EmployeeStatus.ACTIVE -> semantic.healthy to "ACTIVE"
        EmployeeStatus.DORMANT -> semantic.warning to "DORMANT"
        EmployeeStatus.FIRED -> semantic.danger to "FIRED"
    }
    Surface(
        color = color.copy(alpha = 0.15f),
        shape = MaterialTheme.shapes.small
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
        )
    }
}
