package pl.cenyiphone.ui

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.colorResource
import pl.cenyiphone.R
import pl.cenyiphone.core.DealLevel

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val context = LocalContext.current
    val scheme = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> darkColorScheme()
        else -> lightColorScheme()
    }
    MaterialTheme(colorScheme = scheme, content = content)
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
