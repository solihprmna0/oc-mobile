package ai.opencode.mobilepro.ui

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

// Professional terminal-inspired color schemes
// Dark: Deep charcoal backgrounds with cyan/teal accents (modern terminal aesthetic)
// Light: Clean slate/white with indigo accents

private val DarkScheme = darkColorScheme(
    primary = Color(0xFF00E5B3),      // Bright teal - main accent
    onPrimary = Color(0xFF001A14),
    primaryContainer = Color(0xFF004D3D),
    onPrimaryContainer = Color(0xFFA8F9E8),
    secondary = Color(0xFF7DD3FC),    // Light cyan - secondary actions
    onSecondary = Color(0xFF001F26),
    secondaryContainer = Color(0xFF003641),
    onSecondaryContainer = Color(0xFFA6EFFF),
    tertiary = Color(0xFFF087BD),     // Pink for warnings/destructive
    onTertiary = Color(0xFF3D001D),
    tertiaryContainer = Color(0xFFFFD8E4),
    onTertiaryContainer = Color(0xFF4D0024),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    background = Color(0xFF0A0E12),   // Near black - true AMOLED
    onBackground = Color(0xFFE8EAED),
    surface = Color(0xFF111820),      // Elevated surface
    onSurface = Color(0xFFE8EAED),
    surfaceVariant = Color(0xFF1E2932),
    onSurfaceVariant = Color(0xFF8E9AA8),
    outline = Color(0xFF3A4A5A),
    outlineVariant = Color(0xFF2A3A4A),
    inverseSurface = Color(0xFFE8EAED),
    inverseOnSurface = Color(0xFF111820),
    inversePrimary = Color(0xFF006E5E),
    surfaceTint = Color(0xFF00E5B3),
)

private val LightScheme = lightColorScheme(
    primary = Color(0xFF006E5E),      // Deep teal
    onPrimary = Color.White,
    primaryContainer = Color(0xFFA8F9E8),
    onPrimaryContainer = Color(0xFF00211A),
    secondary = Color(0xFF0369A1),    // Indigo
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFD2E4FC),
    onSecondaryContainer = Color(0xFF001D33),
    tertiary = Color(0xFFC93A61),     // Rose for warnings
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFD8E4),
    onTertiaryContainer = Color(0xFF4D0024),
    error = Color(0xFFBA1A1A),
    onError = Color.White,
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    background = Color(0xFFF8FAFC),   // Slate 50
    onBackground = Color(0xFF0F172A),
    surface = Color.White,
    onSurface = Color(0xFF0F172A),
    surfaceVariant = Color(0xFFE2E8F0),
    onSurfaceVariant = Color(0xFF475569),
    outline = Color(0xFF7E8CA3),
    outlineVariant = Color(0xFFC5CDD9),
    inverseSurface = Color(0xFF0F172A),
    inverseOnSurface = Color(0xFFF8FAFC),
    inversePrimary = Color(0xFFA8F9E8),
    surfaceTint = Color(0xFF006E5E),
)

// Clean sans typography for the UI (official-app look); monospace is used
// explicitly inside the terminal view and code blocks only.
private val AppTypography = Typography(
    headlineSmall = androidx.compose.ui.text.TextStyle(
        fontFamily = FontFamily.Default, fontWeight = FontWeight.SemiBold,
        fontSize = 22.sp, lineHeight = 28.sp,
    ),
    titleLarge = androidx.compose.ui.text.TextStyle(
        fontFamily = FontFamily.Default, fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp, lineHeight = 26.sp,
    ),
    titleMedium = androidx.compose.ui.text.TextStyle(
        fontFamily = FontFamily.Default, fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp, lineHeight = 22.sp,
    ),
    titleSmall = androidx.compose.ui.text.TextStyle(
        fontFamily = FontFamily.Default, fontWeight = FontWeight.Medium,
        fontSize = 14.sp, lineHeight = 20.sp,
    ),
    bodyLarge = androidx.compose.ui.text.TextStyle(
        fontFamily = FontFamily.Default, fontWeight = FontWeight.Normal,
        fontSize = 15.sp, lineHeight = 22.sp,
    ),
    bodyMedium = androidx.compose.ui.text.TextStyle(
        fontFamily = FontFamily.Default, fontWeight = FontWeight.Normal,
        fontSize = 14.sp, lineHeight = 20.sp, letterSpacing = 0.15.sp,
    ),
    bodySmall = androidx.compose.ui.text.TextStyle(
        fontFamily = FontFamily.Default, fontWeight = FontWeight.Normal,
        fontSize = 12.5.sp, lineHeight = 18.sp, letterSpacing = 0.15.sp,
    ),
    labelLarge = androidx.compose.ui.text.TextStyle(
        fontFamily = FontFamily.Default, fontWeight = FontWeight.Medium,
        fontSize = 13.sp, lineHeight = 18.sp,
    ),
    labelMedium = androidx.compose.ui.text.TextStyle(
        fontFamily = FontFamily.Default, fontWeight = FontWeight.Medium,
        fontSize = 12.sp, lineHeight = 16.sp,
    ),
    labelSmall = androidx.compose.ui.text.TextStyle(
        fontFamily = FontFamily.Default, fontWeight = FontWeight.Medium,
        fontSize = 11.sp, lineHeight = 15.sp,
    ),
)

@Composable
fun OpenCodeMobileProTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        darkTheme -> DarkScheme
        else -> LightScheme
    }
    MaterialTheme(
        colorScheme = colorScheme,
        typography = AppTypography,
        content = content
    )
}

/**
 * Mode-aware entry point used by AppRoot: [themeMode] is
 * "system" | "light" | "dark" (from AppSettings). Dynamic color is
 * disabled here so the app keeps its own clean terminal palette on
 * every device instead of wallpaper-derived colors.
 */
@Composable
fun OpenCodeMobileProTheme(
    themeMode: String,
    content: @Composable () -> Unit
) {
    val systemDark = isSystemInDarkTheme()
    val dark = when (themeMode.lowercase()) {
        "dark" -> true
        "light" -> false
        else -> systemDark
    }
    MaterialTheme(
        colorScheme = if (dark) DarkScheme else LightScheme,
        typography = AppTypography,
        content = content
    )
}

// Helper for terminal-specific colors
@Composable
fun TerminalColors(
    themeName: String = "catppuccin"
): Map<String, Long> {
    return mapOf(
        "catppuccin" to mapOf(
            "bg" to 0xFF1E1E2EL,
            "fg" to 0xFFCDD6F4L,
            "accent" to 0xFF89B4FAL,
            "cursor" to 0xFFF5E0DCL,
            "selection" to 0xFF585B70L,
        ),
        "dracula" to mapOf(
            "bg" to 0xFF282A36L,
            "fg" to 0xFFF8F8F2L,
            "accent" to 0xFFBD93F9L,
            "cursor" to 0xFFF8F8F2L,
            "selection" to 0xFF44475AL,
        ),
        "tokyonight" to mapOf(
            "bg" to 0xFF1A1B26L,
            "fg" to 0xFFC0CAF5L,
            "accent" to 0xFF7AA2F7L,
            "cursor" to 0xFF7AA2F7L,
            "selection" to 0xFF3B4261L,
        ),
        "gruvbox" to mapOf(
            "bg" to 0xFF1D2021L,
            "fg" to 0xFFEBDBB2L,
            "accent" to 0xFFFABD2FL,
            "cursor" to 0xFFEBDBB2L,
            "selection" to 0xFF3C3836L,
        ),
        "solarized-dark" to mapOf(
            "bg" to 0xFF002B36L,
            "fg" to 0xFF839496L,
            "accent" to 0xFF268BD2L,
            "cursor" to 0xFF839496L,
            "selection" to 0xFF073642L,
        ),
        "nord" to mapOf(
            "bg" to 0xFF2E3440L,
            "fg" to 0xFFD8DEE9L,
            "accent" to 0xFF88C0D0L,
            "cursor" to 0xFF88C0D0L,
            "selection" to 0xFF3B4252L,
        ),
        "one-dark" to mapOf(
            "bg" to 0xFF282C34L,
            "fg" to 0xFFABB2BFL,
            "accent" to 0xFF61AFEF,
            "cursor" to 0xFF528BFF,
            "selection" to 0xFF3E4451L,
        ),
    )[themeName.lowercase()] ?: mapOf(
        "bg" to 0xFF1E1E2EL,
        "fg" to 0xFFCDD6F4L,
        "accent" to 0xFF89B4FAL,
        "cursor" to 0xFFF5E0DCL,
        "selection" to 0xFF585B70L,
    )
}