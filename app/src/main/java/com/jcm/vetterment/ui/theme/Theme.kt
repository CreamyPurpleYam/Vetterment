package com.jcm.vetterment.ui.theme

import android.app.Activity
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

// Dark mode: the brand green is too dark to read as text on a dark background,
// so dark mode uses the lighter green for text/icons and keeps the brand green
// for filled containers.
private val DarkColorScheme = darkColorScheme(
    primary = ButtonGreen,
    onPrimary = Color(0xFF00382A),
    primaryContainer = DarkGreen,
    onPrimaryContainer = Color(0xFFC8F5E3),
    secondary = ButtonGreen,
    onSecondary = Black,
    tertiary = ButtonGreen,
    onTertiary = Color(0xFF00382A),
    tertiaryContainer = Color(0xFF1F4D41),
    onTertiaryContainer = Color(0xFFC8F5E3)
)

private val LightColorScheme = lightColorScheme(
    primary = PrimaryGreen,
    onPrimary = White,
    primaryContainer = PrimaryGreen,
    onPrimaryContainer = White,
    secondary = ButtonGreen,
    onSecondary = Black,
    tertiary = PrimaryGreen,
    tertiaryContainer = Color(0xFFD3F2E6),
    onTertiaryContainer = Color(0xFF00382A)
)

@Composable
fun VettermentTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    // Dynamic color is available on Android 12+
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> DarkColorScheme
        else -> LightColorScheme
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        content = content
    )
}

@Composable
fun vettermentTextFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedTextColor = MaterialTheme.colorScheme.onSurface,
    unfocusedTextColor = MaterialTheme.colorScheme.onSurface,
    focusedBorderColor = MaterialTheme.colorScheme.primary,
    unfocusedBorderColor = strongGreenText(),
    focusedLabelColor = MaterialTheme.colorScheme.primary,
    unfocusedLabelColor = strongGreenText(),
    cursorColor = MaterialTheme.colorScheme.primary,
    focusedTrailingIconColor = strongGreenText(),
    unfocusedTrailingIconColor = strongGreenText(),
    focusedPlaceholderColor = MaterialTheme.colorScheme.onSurfaceVariant,
    unfocusedPlaceholderColor = MaterialTheme.colorScheme.onSurfaceVariant
)

// Brand text colors that stay readable in dark mode (the light-mode greens are
// too dark on a dark background).
@Composable
fun strongGreenText(): Color = if (isSystemInDarkTheme()) ButtonGreen else DarkGreen

@Composable
fun bodyGreenText(): Color = if (isSystemInDarkTheme()) Color(0xFFA6D9C6) else MediumGreen

@Composable
fun secondaryGreenText(): Color = if (isSystemInDarkTheme()) Color(0xFF8FB3A5) else Color(0xFF5F7F73)

@Composable
fun vettermentButtonColors() = ButtonDefaults.buttonColors(
    containerColor = PrimaryGreen,
    contentColor = White
)
