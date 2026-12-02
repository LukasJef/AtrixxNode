package org.atrixx.node.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val Brand = Color(0xFF3DDC84)

private val Dark = darkColorScheme(
    primary = Brand,
    onPrimary = Color(0xFF00391C),
    primaryContainer = Color(0xFF0B3D27),
    onPrimaryContainer = Color(0xFFA6F5C6),
    secondary = Color(0xFF8FD3FF),
    background = Color(0xFF0E1116),
    surface = Color(0xFF0E1116),
    surfaceVariant = Color(0xFF1B2028),
    surfaceContainer = Color(0xFF151A21),
    surfaceContainerHigh = Color(0xFF1B2028),
    surfaceContainerHighest = Color(0xFF222833),
    error = Color(0xFFFF6B6B),
)

private val Light = lightColorScheme(
    primary = Color(0xFF1B8A4F),
    primaryContainer = Color(0xFFB7F2CF),
    secondary = Color(0xFF1C6FA3),
)

val ConsoleBg = Color(0xFF07090C)
val ConsoleText = Color(0xFFD7E0EA)

@Composable
fun AtrixxTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) Dark else Light, content = content)
}
