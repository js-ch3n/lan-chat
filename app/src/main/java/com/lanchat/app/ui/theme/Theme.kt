package com.lanchat.app.ui.theme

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

private val Blue = Color(0xFF0B57D0)
private val BlueContainer = Color(0xFFD3E3FD)
private val DarkBlue = Color(0xFFA8C7FA)
private val DarkBlueContainer = Color(0xFF0842A0)

private val LightColors = lightColorScheme(
    primary = Blue,
    onPrimary = Color.White,
    primaryContainer = BlueContainer,
    onPrimaryContainer = Color(0xFF041E49),
    secondary = Color(0xFF565E71),
    secondaryContainer = Color(0xFFDAE2F9),
    surface = Color(0xFFF9F9FF),
    surfaceVariant = Color(0xFFE1E2EC),
    background = Color(0xFFFBFDFB),
)

private val DarkColors = darkColorScheme(
    primary = DarkBlue,
    onPrimary = Color(0xFF062E6F),
    primaryContainer = DarkBlueContainer,
    onPrimaryContainer = BlueContainer,
    secondary = Color(0xFFBEC6DC),
    secondaryContainer = Color(0xFF3E4759),
    surface = Color(0xFF121318),
    surfaceVariant = Color(0xFF44464F),
    background = Color(0xFF121318),
)

@Composable
fun LanChatTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit,
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> DarkColors
        else -> LightColors
    }
    MaterialTheme(colorScheme = colorScheme, content = content)
}
