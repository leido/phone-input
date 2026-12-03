// SPDX-License-Identifier: GPL-3.0-or-later
//
// The fallback palette is NectarLink's "Honey" seed (© Bee / thtbee,
// GPL-3.0-or-later; android/.../ui/theme/Tokens.kt), used on Android 8–11
// where Material You dynamic colour isn't available.
package dev.phoneinput.ui.theme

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

private val HoneyLight = lightColorScheme(
    primary = Color(0xFF8A5100),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFFFDDB8),
    onPrimaryContainer = Color(0xFF2C1600),
    secondaryContainer = Color(0xFFF3E0CB),
    onSecondaryContainer = Color(0xFF261A0C),
    surface = Color(0xFFFFF8F3),
    surfaceContainerLow = Color(0xFFFBF2EB),
    surfaceContainer = Color(0xFFF5ECE4),
    surfaceContainerHigh = Color(0xFFEFE6DE),
    surfaceContainerHighest = Color(0xFFE9E1D9),
    onSurface = Color(0xFF1F1B16),
    onSurfaceVariant = Color(0xFF51453A),
    outline = Color(0xFF837468),
    outlineVariant = Color(0xFFD5C3B5),
    error = Color(0xFFBA1A1A),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
)

private val HoneyDark = darkColorScheme(
    primary = Color(0xFFFFB95F),
    onPrimary = Color(0xFF4A2800),
    primaryContainer = Color(0xFF693C00),
    onPrimaryContainer = Color(0xFFFFDDB8),
    secondaryContainer = Color(0xFF574330),
    onSecondaryContainer = Color(0xFFF3E0CB),
    surface = Color(0xFF17130E),
    surfaceContainerLow = Color(0xFF120E0A),
    surfaceContainer = Color(0xFF241F1A),
    surfaceContainerHigh = Color(0xFF2E2924),
    surfaceContainerHighest = Color(0xFF39342E),
    onSurface = Color(0xFFEBE1D9),
    onSurfaceVariant = Color(0xFFD5C3B5),
    outline = Color(0xFF9E8E81),
    outlineVariant = Color(0xFF51453A),
    error = Color(0xFFFFB4AB),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
)

/** Material 3: the wallpaper's colours on Android 12+, the Honey seed before. */
@Composable
fun PhoneInputTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val colorScheme = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> HoneyDark
        else -> HoneyLight
    }
    MaterialTheme(colorScheme = colorScheme, content = content)
}
