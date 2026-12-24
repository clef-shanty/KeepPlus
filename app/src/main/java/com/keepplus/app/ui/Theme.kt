package com.keepplus.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import com.keepplus.app.data.NoteColor

private val Light = lightColorScheme(
    primary = Color(0xFF2B3A67),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFFFD166),
    onPrimaryContainer = Color(0xFF2A2000),
    secondaryContainer = Color(0xFFFFE9B5),
    onSecondaryContainer = Color(0xFF2A2000),
    background = Color(0xFFFDFBF5),
    onBackground = Color(0xFF1C1C1E),
    surface = Color(0xFFFDFBF5),
    onSurface = Color(0xFF1C1C1E),
    onSurfaceVariant = Color(0xFF4A4A50),
    surfaceContainerLow = Color(0xFFF8F5EC),
    surfaceContainer = Color(0xFFF3EFE4),
    surfaceContainerHigh = Color(0xFFEEEADF),
    surfaceContainerHighest = Color(0xFFE8E4D8),
    outline = Color(0xFF7A7870),
    outlineVariant = Color(0xFFD9D5C8),
)

private val Dark = darkColorScheme(
    primary = Color(0xFFB7C6FF),
    onPrimary = Color(0xFF17254F),
    primaryContainer = Color(0xFFFFD166),
    onPrimaryContainer = Color(0xFF2A2000),
    secondaryContainer = Color(0xFF4B3E17),
    onSecondaryContainer = Color(0xFFFFE9B5),
    background = Color(0xFF17181C),
    onBackground = Color(0xFFE7E6E3),
    surface = Color(0xFF17181C),
    onSurface = Color(0xFFE7E6E3),
    onSurfaceVariant = Color(0xFFC6C5C1),
    surfaceContainerLow = Color(0xFF1E1F24),
    surfaceContainer = Color(0xFF23252A),
    surfaceContainerHigh = Color(0xFF2B2D33),
    surfaceContainerHighest = Color(0xFF35373E),
    outline = Color(0xFF8F8E8A),
    outlineVariant = Color(0xFF45474E),
)

@Composable
fun KeepPlusTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) Dark else Light, content = content)
}

/** Readable on every note colour. */
val linkColor: Color
    @Composable @ReadOnlyComposable
    get() = if (isSystemInDarkTheme()) Color(0xFFB7C6FF) else Color(0xFF283593)

@Composable
@ReadOnlyComposable
fun NoteColor.background(): Color {
    val dark = isSystemInDarkTheme()
    return when (this) {
        NoteColor.Default -> MaterialTheme.colorScheme.background
        NoteColor.Coral -> Color(if (dark) 0xFF77172E else 0xFFFAAFA8)
        NoteColor.Peach -> Color(if (dark) 0xFF692B17 else 0xFFF6B08C)
        NoteColor.Sand -> Color(if (dark) 0xFF6B4204 else 0xFFFFF8B8)
        NoteColor.Mint -> Color(if (dark) 0xFF264D3B else 0xFFE2F6D3)
        NoteColor.Sage -> Color(if (dark) 0xFF0C5550 else 0xFFB4DDD3)
        NoteColor.Fog -> Color(if (dark) 0xFF20566A else 0xFFD4E4ED)
        NoteColor.Storm -> Color(if (dark) 0xFF284255 else 0xFFAECCDC)
        NoteColor.Dusk -> Color(if (dark) 0xFF472E5B else 0xFFD3BFDB)
        NoteColor.Blossom -> Color(if (dark) 0xFF6C394F else 0xFFF6E2DD)
        NoteColor.Clay -> Color(if (dark) 0xFF4B443A else 0xFFE9E3D4)
        NoteColor.Chalk -> Color(if (dark) 0xFF2E3035 else 0xFFEFEFF1)
    }
}
