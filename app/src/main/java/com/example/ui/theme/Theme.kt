package com.example.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.example.domain.models.AppLanguage
import com.example.domain.models.AppThemeMode

@Immutable
data class SemanticColors(
    val healthy: Color = StatusHealthy,
    val warning: Color = StatusWarning,
    val danger: Color = StatusDanger,
    val neutral: Color = StatusNeutral
)

val LocalSemanticColors = staticCompositionLocalOf { SemanticColors() }

private val DarkColorScheme = darkColorScheme(
    primary = IndigoCyanPrimary,
    onPrimary = IndigoCyanOnPrimary,
    primaryContainer = IndigoCyanContainer,
    onPrimaryContainer = IndigoCyanOnContainer,
    secondary = TealAccentSecondary,
    onSecondary = TealAccentOnSecondary,
    secondaryContainer = TealAccentContainer,
    onSecondaryContainer = TealAccentOnContainer,
    tertiary = AmberGoldTertiary,
    onTertiary = AmberGoldOnTertiary,
    tertiaryContainer = AmberGoldContainer,
    onTertiaryContainer = AmberGoldOnContainer,
    background = ObsidianBackground,
    onBackground = Color(0xFFF1F5F9),
    surface = ObsidianSurface,
    onSurface = Color(0xFFF1F5F9),
    surfaceVariant = ObsidianSurfaceVariant,
    onSurfaceVariant = Color(0xFF94A3B8),
    outline = ObsidianOutline,
    error = StatusDanger,
    onError = Color.White
)

private val LightColorScheme = lightColorScheme(
    primary = CobaltPrimaryLight,
    onPrimary = CobaltOnPrimaryLight,
    primaryContainer = CobaltContainerLight,
    onPrimaryContainer = CobaltOnContainerLight,
    secondary = EmeraldSecondaryLight,
    onSecondary = EmeraldOnSecondaryLight,
    secondaryContainer = EmeraldContainerLight,
    onSecondaryContainer = EmeraldOnContainerLight,
    tertiary = GoldTertiaryLight,
    onTertiary = GoldOnTertiaryLight,
    tertiaryContainer = GoldContainerLight,
    onTertiaryContainer = GoldOnContainerLight,
    background = IvoryBackground,
    onBackground = Color(0xFF0F172A),
    surface = IvorySurface,
    onSurface = Color(0xFF0F172A),
    surfaceVariant = IvorySurfaceVariant,
    onSurfaceVariant = Color(0xFF475569),
    outline = IvoryOutline,
    error = StatusDanger,
    onError = Color.White
)

val AiCompanyShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp)
)

@Composable
fun AiCompanyTheme(
    themeMode: AppThemeMode = AppThemeMode.DARK,
    language: AppLanguage = AppLanguage.AR,
    content: @Composable () -> Unit
) {
    val useDark = when (themeMode) {
        AppThemeMode.DARK -> true
        AppThemeMode.LIGHT -> false
        AppThemeMode.SYSTEM -> isSystemInDarkTheme()
    }
    val colorScheme = if (useDark) DarkColorScheme else LightColorScheme
    val layoutDirection = if (language == AppLanguage.AR) LayoutDirection.Rtl else LayoutDirection.Ltr

    CompositionLocalProvider(
        LocalLayoutDirection provides layoutDirection,
        LocalSemanticColors provides SemanticColors()
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = AiCompanyTypography,
            shapes = AiCompanyShapes,
            content = content
        )
    }
}
