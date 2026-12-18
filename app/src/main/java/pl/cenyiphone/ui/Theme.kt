package pl.cenyiphone.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.colorResource
import pl.cenyiphone.R
import pl.cenyiphone.core.DealLevel

/**
 * Stała, neutralna (szara) paleta – bez kolorów z tapety (Material You), żeby kolory progów
 * cenowych były jedynymi kolorowymi akcentami na ekranie.
 */
private val DarkGrey = darkColorScheme(
    primary = Color(0xFFDADADA),
    onPrimary = Color(0xFF1A1A1A),
    primaryContainer = Color(0xFF3A3A3A),
    onPrimaryContainer = Color(0xFFEDEDED),
    secondary = Color(0xFFBDBDBD),
    onSecondary = Color(0xFF1A1A1A),
    secondaryContainer = Color(0xFF353535),
    onSecondaryContainer = Color(0xFFE8E8E8),
    tertiary = Color(0xFFC9C9C9),
    onTertiary = Color(0xFF1A1A1A),
    background = Color(0xFF121212),
    onBackground = Color(0xFFE8E8E8),
    surface = Color(0xFF121212),
    onSurface = Color(0xFFE8E8E8),
    surfaceVariant = Color(0xFF2B2B2B),
    onSurfaceVariant = Color(0xFFA8A8A8),
    surfaceContainerLowest = Color(0xFF0D0D0D),
    surfaceContainerLow = Color(0xFF191919),
    surfaceContainer = Color(0xFF1E1E1E),
    surfaceContainerHigh = Color(0xFF252525),
    surfaceContainerHighest = Color(0xFF2C2C2C),
    surfaceBright = Color(0xFF383838),
    surfaceDim = Color(0xFF121212),
    outline = Color(0xFF5C5C5C),
    outlineVariant = Color(0xFF3A3A3A),
    errorContainer = Color(0xFF5A1D1D),
    onErrorContainer = Color(0xFFFFDAD6),
)

private val LightGrey = lightColorScheme(
    primary = Color(0xFF2F2F2F),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFDDDDDD),
    onPrimaryContainer = Color(0xFF1A1A1A),
    secondary = Color(0xFF555555),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFE3E3E3),
    onSecondaryContainer = Color(0xFF1C1C1C),
    tertiary = Color(0xFF4A4A4A),
    background = Color(0xFFF1F1F1),
    onBackground = Color(0xFF1A1A1A),
    surface = Color(0xFFF1F1F1),
    onSurface = Color(0xFF1A1A1A),
    surfaceVariant = Color(0xFFE2E2E2),
    onSurfaceVariant = Color(0xFF5E5E5E),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFAFAFA),
    surfaceContainer = Color(0xFFFFFFFF),
    surfaceContainerHigh = Color(0xFFF7F7F7),
    surfaceContainerHighest = Color(0xFFEDEDED),
    outline = Color(0xFF8A8A8A),
    outlineVariant = Color(0xFFD0D0D0),
)

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) DarkGrey else LightGrey, content = content)
}

/** Te same kolory progów co w widżecie (zasoby z wariantem nocnym). */
@Composable
fun dealColor(level: DealLevel?): Color = when (level) {
    null -> MaterialTheme.colorScheme.onSurfaceVariant
    DealLevel.NONE -> MaterialTheme.colorScheme.onSurface
    DealLevel.GOOD -> colorResource(R.color.deal_good)
    DealLevel.VERY_GOOD -> colorResource(R.color.deal_very_good)
    DealLevel.EXCELLENT -> colorResource(R.color.deal_excellent)
}

@Composable
fun trendDownColor(): Color = colorResource(R.color.trend_down)

@Composable
fun trendUpColor(): Color = colorResource(R.color.trend_up)
