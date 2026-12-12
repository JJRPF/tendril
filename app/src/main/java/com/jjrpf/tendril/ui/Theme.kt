package com.jjrpf.tendril.ui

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

private val Light = lightColorScheme(
    primary = Color(0xFF2E5E3A),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFB8E08C),
    onPrimaryContainer = Color(0xFF0F2414),
    background = Color(0xFFF7F9F2),
    surface = Color(0xFFF7F9F2),
)

private val Dark = darkColorScheme(
    primary = Color(0xFFA6D57E),
    onPrimary = Color(0xFF12351C),
    primaryContainer = Color(0xFF2E5E3A),
    onPrimaryContainer = Color(0xFFD4F2B5),
)

@Composable
fun TendrilTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val context = LocalContext.current
    val colors = when {
        Build.VERSION.SDK_INT >= 31 -> if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> Dark
        else -> Light
    }
    MaterialTheme(colorScheme = colors, content = content)
}
