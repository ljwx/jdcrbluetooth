package com.jdcr.jdcrblecommon.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val LightColors = lightColorScheme(
    primary = Color(0xFF006B59),
    onPrimary = Color.White,
    secondaryContainer = Color(0xFFD8EAE4),
    onSecondaryContainer = Color(0xFF143E34),
    background = Color(0xFFFAFAFA),
    surface = Color(0xFFFAFAFA),
    surfaceVariant = Color(0xFFE8EBE9),
    onSurface = Color(0xFF202422),
    onSurfaceVariant = Color(0xFF59635F),
    outline = Color(0xFF7A8580),
    outlineVariant = Color(0xFFD4DAD6),
    error = Color(0xFFB3261E)
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF78D8BC),
    onPrimary = Color(0xFF00382B),
    secondaryContainer = Color(0xFF254D40),
    onSecondaryContainer = Color(0xFFCEECE0),
    background = Color(0xFF171A18),
    surface = Color(0xFF171A18),
    surfaceVariant = Color(0xFF333C37),
    onSurface = Color(0xFFE6EBE7),
    onSurfaceVariant = Color(0xFFB9C7BD),
    outline = Color(0xFF82948A),
    outlineVariant = Color(0xFF414E46),
    error = Color(0xFFFFB4AB)
)

@Composable
fun JdcrBleCommonTheme(darkTheme: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        typography = Typography,
        shapes = Shapes(small = RoundedCornerShape(6.dp), medium = RoundedCornerShape(8.dp)),
        content = content
    )
}
