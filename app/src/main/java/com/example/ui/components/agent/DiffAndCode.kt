package com.example.ui.components.agent

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.LocalSemanticColors

const val MAX_INLINE_OUTPUT_LINES = 200
const val DEFAULT_COLLAPSED_OUTPUT_LINES = 40

/**
 * Generates a lightweight unified diff between [before] and [after] snapshots.
 * Always renders inside LTR code containers even when the app locale is Arabic RTL.
 */
fun buildUnifiedDiff(before: String, after: String, filePath: String = "file"): String {
    if (before == after) return "--- a/$filePath\n+++ b/$filePath\n(no changes)"
    val oldLines = before.split('\n')
    val newLines = after.split('\n')
    val out = StringBuilder()
    out.appendLine("--- a/$filePath")
    out.appendLine("+++ b/$filePath")
    out.appendLine("@@ -1,${oldLines.size} +1,${newLines.size} @@")
    var i = 0
    var j = 0
    while (i < oldLines.size || j < newLines.size) {
        val oldLine = oldLines.getOrNull(i)
        val newLine = newLines.getOrNull(j)
        when {
            oldLine != null && newLine != null && oldLine == newLine -> {
                out.appendLine(" $oldLine")
                i++; j++
            }
            oldLine != null && newLine != null -> {
                out.appendLine("-$oldLine")
                out.appendLine("+$newLine")
                i++; j++
            }
            oldLine != null -> {
                out.appendLine("-$oldLine")
                i++
            }
            else -> {
                out.appendLine("+$newLine")
                j++
            }
        }
    }
    return out.toString().trimEnd()
}

private data class DiffRow(val lineNo: Int, val kind: Char, val text: String)

/**
 * Horizontally scrollable monospace code block forced to LTR for Arabic/RTL safety.
 */
@Composable
fun LtrCodeBlock(
    text: String,
    modifier: Modifier = Modifier,
    maxLinesInline: Int = MAX_INLINE_OUTPUT_LINES
) {
    val lines = remember(text, maxLinesInline) {
        val all = text.split('\n')
        if (all.size <= maxLinesInline) all else all.take(maxLinesInline)
    }
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = MaterialTheme.shapes.small,
            modifier = modifier
                .fillMaxWidth()
                .testTag("ltr_code_block")
        ) {
            Column(
                modifier = Modifier
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 10.dp, vertical = 8.dp)
            ) {
                lines.forEach { line ->
                    Text(
                        text = line,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.5.sp,
                        lineHeight = 16.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        softWrap = false
                    )
                }
            }
        }
    }
}

/**
 * Unified diff viewer (Phase H2) with line numbers, semantic +/- tinting, horizontal scroll,
 * and strict LTR forcing so diffs stay readable in Arabic RTL mode.
 */
@Composable
fun DiffViewer(
    unifiedDiff: String,
    modifier: Modifier = Modifier,
    maxLinesInline: Int = MAX_INLINE_OUTPUT_LINES
) {
    val semantic = LocalSemanticColors.current
    val rows = remember(unifiedDiff, maxLinesInline) {
        var lineNumber = 1
        unifiedDiff.split('\n').take(maxLinesInline).map { raw ->
            val kind = when {
                raw.startsWith("+++") || raw.startsWith("---") || raw.startsWith("@@") -> '@'
                raw.startsWith('+') -> '+'
                raw.startsWith('-') -> '-'
                else -> ' '
            }
            val currentNo = if (kind == '@') 0 else lineNumber++
            DiffRow(currentNo, kind, raw)
        }
    }

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = MaterialTheme.shapes.small,
            modifier = modifier
                .fillMaxWidth()
                .testTag("diff_viewer")
        ) {
            Column(
                modifier = Modifier
                    .horizontalScroll(rememberScrollState())
                    .padding(vertical = 6.dp)
            ) {
                rows.forEach { row ->
                    val bg = when (row.kind) {
                        '+' -> semantic.healthy.copy(alpha = 0.14f)
                        '-' -> semantic.danger.copy(alpha = 0.14f)
                        '@' -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                        else -> MaterialTheme.colorScheme.surfaceVariant
                    }
                    val fg = when (row.kind) {
                        '+' -> semantic.healthy
                        '-' -> semantic.danger
                        '@' -> MaterialTheme.colorScheme.onPrimaryContainer
                        else -> MaterialTheme.colorScheme.onSurface
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(bg)
                            .padding(horizontal = 8.dp, vertical = 1.dp)
                    ) {
                        Text(
                            text = if (row.lineNo == 0) "   " else row.lineNo.toString().padStart(3),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                            softWrap = false
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = row.text,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.5.sp,
                            lineHeight = 16.sp,
                            color = fg,
                            softWrap = false
                        )
                    }
                }
            }
        }
    }
}
