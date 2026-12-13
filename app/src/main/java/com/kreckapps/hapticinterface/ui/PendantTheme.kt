package com.kreckapps.hapticinterface.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/**
 * Shared application palette. The dark palette uses layered charcoal surfaces
 * and a restrained blue accent for a workshop-friendly, low-glare display.
 */
object PendantColors {
    val primary = Color(0xFF1976D2)
    val onPrimary = Color(0xFFFFFFFF)
    val primaryContainer = Color(0xFFD6E8FF)
    val onPrimaryContainer = Color(0xFF102A43)
    val jogButton = Color(0xFFE0E4E8)
    val onJogButton = Color(0xFF53616D)
    val jogButtonActive = Color(0xFFD6E8FF)
    val onJogButtonActive = Color(0xFF102A43)
    val actionPrimaryContainer = Color(0xFFD6E8FF)
    val onActionPrimaryContainer = Color(0xFF102A43)
    val actionSecondaryContainer = Color(0xFFDCE8F2)
    val onActionSecondaryContainer = Color(0xFF172B3A)
    val actionNeutralContainer = Color(0xFFE0E4E8)
    val onActionNeutralContainer = Color(0xFF53616D)
    val actionDangerContainer = Color(0xFFFCE8E6)
    val onActionDangerContainer = Color(0xFF8C1D18)
    val secondary = Color(0xFF386A9B)
    val onSecondary = Color(0xFFFFFFFF)
    val secondaryContainer = Color(0xFFDCE3E9)
    val onSecondaryContainer = Color(0xFF172B3A)
    val background = Color(0xFFE9ECEF)
    val surface = Color(0xFFF2F4F6)
    val surfaceVariant = Color(0xFFE0E4E8)
    val onBackground = Color(0xFF202830)
    val onSurface = Color(0xFF202830)
    val onSurfaceVariant = Color(0xFF53616D)
    val outline = Color(0xFF87939E)
    val outlineVariant = Color(0xFFC6CDD4)
    val tertiary = Color(0xFF557C69)
    val onTertiary = Color(0xFFFFFFFF)
    val error = Color(0xFFBA1A1A)
    val errorContainer = Color(0xFFFCE8E6)
    val onErrorContainer = Color(0xFF8C1D18)
    val onError = Color(0xFFFFFFFF)
}

private val LightPendantScheme = lightColorScheme(
    primary = Color(0xFF2878C8),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD9E9FA),
    onPrimaryContainer = Color(0xFF102A43),
    secondary = Color(0xFF536D85),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE0E8EF),
    onSecondaryContainer = Color(0xFF1D2B38),
    tertiary = Color(0xFF557C69),
    background = Color(0xFFE9ECEF),
    surface = Color(0xFFF2F4F6),
    surfaceVariant = Color(0xFFE0E4E8),
    onBackground = Color(0xFF202830),
    onSurface = Color(0xFF202830),
    onSurfaceVariant = Color(0xFF596571),
    outline = Color(0xFF87939E),
    outlineVariant = Color(0xFFC6CDD4),
    error = Color(0xFFBA1A1A),
    errorContainer = Color(0xFFFCE8E6),
    onErrorContainer = Color(0xFF8C1D18)
)

private val DarkPendantScheme = darkColorScheme(
    primary = Color(0xFF83B9F2),
    onPrimary = Color(0xFF082744),
    primaryContainer = Color(0xFF244563),
    onPrimaryContainer = Color(0xFFD7E9FC),
    secondary = Color(0xFFAABBCB),
    onSecondary = Color(0xFF23313D),
    secondaryContainer = Color(0xFF354451),
    onSecondaryContainer = Color(0xFFDCE6EF),
    tertiary = Color(0xFF9CCBB0),
    onTertiary = Color(0xFF183528),
    background = Color(0xFF171B20),
    surface = Color(0xFF20262D),
    surfaceVariant = Color(0xFF2B333C),
    onBackground = Color(0xFFE6EBF0),
    onSurface = Color(0xFFE6EBF0),
    onSurfaceVariant = Color(0xFFB1BBC5),
    outline = Color(0xFF687582),
    outlineVariant = Color(0xFF3C4651),
    error = Color(0xFFFFB4AB),
    errorContainer = Color(0xFF5C2525),
    onErrorContainer = Color(0xFFFFDAD6)
)

@Composable
fun PendantTheme(
    darkTheme: Boolean = false,
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkPendantScheme else LightPendantScheme,
        content = content
    )
}
