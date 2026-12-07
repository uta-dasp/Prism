package com.prism.music.ui.tv

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.LightStyle
import com.prism.music.data.prefs.SurfaceTint
import com.prism.music.data.prefs.ThemeMode
import com.prism.music.ui.theme.LocalContainer
import com.prism.music.ui.theme.PrismTheme

/**
 * Prism's appearance settings with TV-specific defaults. The shared and TV Material themes use the same colors
 * so the artwork, lyrics and remote controls read as part of one screen.
 */
@Composable
fun TvTheme(content: @Composable () -> Unit) {
    val settings by LocalContainer.current.settings.flow.collectAsState()
    TvTheme(settings, content)
}

/** [TvTheme] on given [settings] (the design pages and tests draw TV screens without the app around them). */
@Composable
fun TvTheme(settings: AppSettings, content: @Composable () -> Unit) {
    val dark = remember(settings) { if (settings.themeMode == ThemeMode.DARK) settings else settings.copy(themeMode = ThemeMode.DARK) }
    PrismTheme(dark, artworkColor = null) {
        val base = MaterialTheme.colorScheme
        val type = MaterialTheme.typography
        val colors = remember(base, settings) { tvColors(base, settings) }
        val scheme = remember(colors) { tvScheme(colors) }
        val typography = remember(type) { tvTypography(type) }
        MaterialTheme(colorScheme = colors) {
            CompositionLocalProvider(LocalContentColor provides colors.onBackground) {
                androidx.tv.material3.MaterialTheme(colorScheme = scheme, typography = typography, content = content)
            }
        }
    }
}

private val DefaultTvAppearance = AppSettings()

private fun tvColors(base: ColorScheme, settings: AppSettings): ColorScheme {
    val surfaces = if (settings.surfaceTint == SurfaceTint.AUTO && !settings.pureBlack && settings.lightStyle == LightStyle.SPECTRUM) {
        base.copy(
            background = Color(0xFF0E131C),
            surface = Color(0xFF18212E),
            surfaceVariant = Color(0xFF243143),
            surfaceContainer = Color(0xFF18212E),
            surfaceContainerHigh = Color(0xFF202C3C),
            surfaceContainerHighest = Color(0xFF29394B),
            onBackground = Color(0xFFFAF7F0),
            onSurface = Color(0xFFFAF7F0),
            onSurfaceVariant = Color(0xFFC5CFDB),
        )
    } else base
    return if (settings.colorSource == DefaultTvAppearance.colorSource && settings.accent == DefaultTvAppearance.accent && !settings.accentExact) {
        surfaces.copy(
            primary = Color(0xFFAAE7D6),
            onPrimary = Color(0xFF102D27),
            primaryContainer = Color(0xFF21483F),
            onPrimaryContainer = Color(0xFFC6F6E9),
        )
    } else surfaces
}

/** Material 3's colors in Compose for TV's scheme, including its focus border roles. */
internal fun tvScheme(m: ColorScheme): androidx.tv.material3.ColorScheme = androidx.tv.material3.darkColorScheme(
    primary = m.primary, onPrimary = m.onPrimary, primaryContainer = m.primaryContainer, onPrimaryContainer = m.onPrimaryContainer,
    inversePrimary = m.inversePrimary,
    secondary = m.secondary, onSecondary = m.onSecondary, secondaryContainer = m.secondaryContainer, onSecondaryContainer = m.onSecondaryContainer,
    tertiary = m.tertiary, onTertiary = m.onTertiary, tertiaryContainer = m.tertiaryContainer, onTertiaryContainer = m.onTertiaryContainer,
    background = m.background, onBackground = m.onBackground,
    surface = m.surface, onSurface = m.onSurface, surfaceVariant = m.surfaceVariant, onSurfaceVariant = m.onSurfaceVariant,
    surfaceTint = m.surfaceTint, inverseSurface = m.inverseSurface, inverseOnSurface = m.inverseOnSurface,
    error = m.error, onError = m.onError, errorContainer = m.errorContainer, onErrorContainer = m.onErrorContainer,
    border = m.outline, borderVariant = m.outlineVariant, scrim = m.scrim,
)

/** Prism's type (its font and the listener's text size) in Compose for TV's styles. */
internal fun tvTypography(t: androidx.compose.material3.Typography): androidx.tv.material3.Typography = androidx.tv.material3.Typography(
    displayLarge = t.displayLarge, displayMedium = t.displayMedium, displaySmall = t.displaySmall,
    headlineLarge = t.headlineLarge, headlineMedium = t.headlineMedium, headlineSmall = t.headlineSmall,
    titleLarge = t.titleLarge, titleMedium = t.titleMedium, titleSmall = t.titleSmall,
    bodyLarge = t.bodyLarge, bodyMedium = t.bodyMedium, bodySmall = t.bodySmall,
    labelLarge = t.labelLarge, labelMedium = t.labelMedium, labelSmall = t.labelSmall,
)

/**
 * TV design's overscan-safe margins (plan §3): 48 dp at the sides, 27 dp at the top and bottom. Nothing a listener
 * needs to read or reach is drawn outside them; backgrounds may run to the edges.
 */
val TvSafe = PaddingValues(horizontal = 48.dp, vertical = 27.dp)
