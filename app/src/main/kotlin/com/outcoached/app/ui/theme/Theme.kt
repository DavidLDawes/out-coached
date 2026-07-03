package com.outcoached.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.isSystemInDarkTheme

private val FieldGreen = Color(0xFF1B4332)
private val Gold = Color(0xFFF2A900)

private val LightColors = lightColorScheme(primary = FieldGreen, secondary = Gold)
private val DarkColors = darkColorScheme(primary = Gold, secondary = FieldGreen)

@Composable
fun OutCoachedTheme(content: @Composable () -> Unit) {
    val colors = if (isSystemInDarkTheme()) DarkColors else LightColors
    MaterialTheme(colorScheme = colors, content = content)
}
