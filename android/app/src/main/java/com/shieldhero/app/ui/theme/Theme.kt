package com.shieldhero.app.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.googlefonts.Font
import androidx.compose.ui.text.googlefonts.GoogleFont
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shieldhero.app.R
import com.shieldhero.app.domain.model.AccentPreset
import com.shieldhero.app.domain.model.ThemeMode

// ---- Fonts -----------------------------------------------------------------------------------
// Downloadable Google Fonts (fetched once by Play services, no bundled files).

private val provider = GoogleFont.Provider(
    providerAuthority = "com.google.android.gms.fonts",
    providerPackage = "com.google.android.gms",
    certificates = R.array.com_google_android_gms_fonts_certs,
)

private fun googleFamily(name: String, vararg weights: FontWeight) =
    FontFamily(weights.map { Font(googleFont = GoogleFont(name), fontProvider = provider, weight = it) })

/** Bold geometric display face for headings and big numbers. */
val Lexend = googleFamily("Lexend", FontWeight.Medium, FontWeight.SemiBold, FontWeight.Bold, FontWeight.ExtraBold)
val JakartaSans = googleFamily("Plus Jakarta Sans", FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold, FontWeight.Bold, FontWeight.ExtraBold)
val JetBrainsMono = googleFamily("JetBrains Mono", FontWeight.Normal, FontWeight.Medium, FontWeight.Bold)

private val base = Typography()
private fun display(size: Int, weight: FontWeight = FontWeight.Bold, tracking: Double = -0.02) =
    base.displayLarge.copy(fontFamily = Lexend, fontWeight = weight, fontSize = size.sp, lineHeight = (size * 1.12).sp, letterSpacing = (size * tracking).sp)

val ShieldTypography = Typography(
    displayLarge = display(52),
    displayMedium = display(42),
    displaySmall = display(34),
    headlineLarge = display(30),
    headlineMedium = display(26),
    headlineSmall = display(22, FontWeight.SemiBold),
    titleLarge = display(20, FontWeight.SemiBold, -0.01),
    titleMedium = base.titleMedium.copy(fontFamily = Lexend, fontWeight = FontWeight.SemiBold),
    titleSmall = base.titleSmall.copy(fontFamily = Lexend, fontWeight = FontWeight.SemiBold),
    bodyLarge = base.bodyLarge.copy(fontFamily = JakartaSans),
    bodyMedium = base.bodyMedium.copy(fontFamily = JakartaSans),
    bodySmall = base.bodySmall.copy(fontFamily = JakartaSans),
    labelLarge = base.labelLarge.copy(fontFamily = JakartaSans, fontWeight = FontWeight.SemiBold),
    labelMedium = base.labelMedium.copy(fontFamily = JakartaSans, fontWeight = FontWeight.SemiBold),
    labelSmall = base.labelSmall.copy(fontFamily = JakartaSans, fontWeight = FontWeight.Medium),
)

val ShieldShapes = Shapes(
    extraSmall = RoundedCornerShape(10.dp),
    small = RoundedCornerShape(14.dp),
    medium = RoundedCornerShape(20.dp),
    large = RoundedCornerShape(26.dp),
    extraLarge = RoundedCornerShape(30.dp),
)

// ---- Colours ---------------------------------------------------------------------------------

private data class Tone(val primary: Long, val onPrimary: Long, val container: Long, val onContainer: Long)
private data class AccentTones(val light: Tone, val dark: Tone)

private val accents = mapOf(
    AccentPreset.VIOLET to AccentTones(Tone(0xFF6D4DF2, 0xFFFFFFFF, 0xFFE7E0FF, 0xFF22126B), Tone(0xFFB9A6F7, 0xFF1D1240, 0xFF3A2C86, 0xFFE7E0FF)),
    AccentPreset.SUNNY to AccentTones(Tone(0xFFF9B921, 0xFF1C1B1A, 0xFFFFE7A8, 0xFF4A3500), Tone(0xFFFFC94A, 0xFF2E2200, 0xFF5C4300, 0xFFFFE7A8)),
    AccentPreset.EMERALD to AccentTones(Tone(0xFF059669, 0xFFFFFFFF, 0xFFD1FAE5, 0xFF064E3B), Tone(0xFF34D399, 0xFF003826, 0xFF065F46, 0xFFA7F3D0)),
    AccentPreset.INDIGO to AccentTones(Tone(0xFF4F46E5, 0xFFFFFFFF, 0xFFE0E7FF, 0xFF312E81), Tone(0xFFA5B4FC, 0xFF1E1B4B, 0xFF3730A3, 0xFFE0E7FF)),
    AccentPreset.SKY to AccentTones(Tone(0xFF0284C7, 0xFFFFFFFF, 0xFFE0F2FE, 0xFF0C4A6E), Tone(0xFF7DD3FC, 0xFF082F49, 0xFF075985, 0xFFE0F2FE)),
    AccentPreset.AMBER to AccentTones(Tone(0xFFB45309, 0xFFFFFFFF, 0xFFFEF3C7, 0xFF78350F), Tone(0xFFFCD34D, 0xFF451A03, 0xFF92400E, 0xFFFEF3C7)),
    AccentPreset.CORAL to AccentTones(Tone(0xFFE11D48, 0xFFFFFFFF, 0xFFFFE4E6, 0xFF881337), Tone(0xFFFDA4AF, 0xFF4C0519, 0xFF9F1239, 0xFFFFE4E6)),
)

private fun c(v: Long) = Color(v)

private val Ink = c(0xFF111114)

/** Dark-mode text: a calm lavender-white, easier on the eyes than pure white on near-black. */
private val SoftText = c(0xFFE6E3F0)

/** One background for the whole app (light / dark). */
private val AppBoardLight = c(0xFFECEBE8)
private val AppBoardDark = c(0xFF0A0A0C)

fun shieldColorScheme(dark: Boolean, amoled: Boolean, accent: AccentPreset): ColorScheme {
    val tones = accents.getValue(accent)
    return if (dark) {
        val t = tones.dark
        val bg = if (amoled) c(0xFF000000) else AppBoardDark
        darkColorScheme(
            primary = c(t.primary), onPrimary = c(t.onPrimary), primaryContainer = c(t.container), onPrimaryContainer = c(t.onContainer),
            secondary = c(0xFFA9B3FA), onSecondary = c(0xFF151C5C), secondaryContainer = c(0xFF2B3480), onSecondaryContainer = c(0xFFE0E4FF),
            tertiary = c(0xFF8FE0AE), onTertiary = c(0xFF00391B), tertiaryContainer = c(0xFF1C5233), onTertiaryContainer = c(0xFFC8F5D7),
            error = c(0xFFFF7A66), onError = c(0xFF4A0A05), errorContainer = c(0xFF7A2A22), onErrorContainer = c(0xFFFFDAD5),
            background = bg, onBackground = SoftText, surface = bg, onSurface = SoftText,
            surfaceVariant = c(0xFF24232A), onSurfaceVariant = c(0xFFA8A6B3),
            surfaceContainerLowest = bg,
            surfaceContainerLow = c(if (amoled) 0xFF0E0E11 else 0xFF141418),
            surfaceContainer = c(if (amoled) 0xFF141418 else 0xFF1A1A1F),
            surfaceContainerHigh = c(if (amoled) 0xFF1B1B20 else 0xFF222228),
            surfaceContainerHighest = c(if (amoled) 0xFF24242A else 0xFF2B2B32),
            inverseSurface = c(0xFFF7F6FA), inverseOnSurface = Ink,
            outline = c(0xFF55535E), outlineVariant = c(0xFF2E2D35),
        )
    } else {
        val t = tones.light
        lightColorScheme(
            primary = c(t.primary), onPrimary = c(t.onPrimary), primaryContainer = c(t.container), onPrimaryContainer = c(t.onContainer),
            secondary = c(0xFF4655D4), onSecondary = c(0xFFFFFFFF), secondaryContainer = c(0xFFE0E4FF), onSecondaryContainer = c(0xFF151C5C),
            tertiary = c(0xFF1F8A4C), onTertiary = c(0xFFFFFFFF), tertiaryContainer = c(0xFFC8F5D7), onTertiaryContainer = c(0xFF00391B),
            error = c(0xFFD93A1F), onError = c(0xFFFFFFFF), errorContainer = c(0xFFFFDAD3), onErrorContainer = c(0xFF5C1408),
            background = AppBoardLight, onBackground = Ink, surface = AppBoardLight, onSurface = Ink,
            surfaceVariant = c(0xFFEFEDF5), onSurfaceVariant = c(0xFF6B6878),
            surfaceContainerLowest = c(0xFFFFFFFF), surfaceContainerLow = c(0xFFF8F7FB), surfaceContainer = c(0xFFF3F1F8),
            surfaceContainerHigh = c(0xFFECEAF3), surfaceContainerHighest = c(0xFFE4E2EC),
            inverseSurface = Ink, inverseOnSurface = c(0xFFFFFFFF),
            outline = c(0xFFC9C6D3), outlineVariant = c(0xFFE7E5EE),
        )
    }
}

/** Fixed semantic colours. */
@Immutable
data class StatusColors(val success: Color, val warning: Color, val danger: Color, val focus: Color)

/** Vivid card colour with matching text and tag colours. */
@Immutable
data class Pastel(val container: Color, val content: Color, val tag: Color)

@Immutable
data class PastelPalette(
    /** Orange card (the "Yoga Group" card of the home screen). */
    val yellow: Pastel,
    val pink: Pastel,
    val lavender: Pastel,
    /** Neutral card, used for "off" states. */
    val sand: Pastel,
    val olive: Pastel,
    /** Periwinkle blue card. */
    val blue: Pastel,
    /** Card surface used for plain "bento" cards. */
    val card: Color,
    /** Bar chart colours, in order. */
    val chart: List<Color>,
    val dark: Boolean,
)

// The vivid cards look the same in light and dark mode (as in the reference), with dark text.
private val Orange = Pastel(c(0xFFFDB45C), Ink, c(0xFF9A4A00))
private val Pink = Pastel(c(0xFFF57BCD), Ink, c(0xFF8A1162))
private val Lavender = Pastel(c(0xFFB9A6F7), Ink, c(0xFF4B2FB8))
private val Blue = Pastel(c(0xFF8E9CF4), Ink, c(0xFF22309E))
private val Mint = Pastel(c(0xFFA6E7BD), Ink, c(0xFF1C6B3B))
private val Chart = listOf(c(0xFF8E9CF4), c(0xFFFDB45C), c(0xFFF57BCD), c(0xFFB9A6F7), c(0xFF6FD39A), c(0xFFFF8A65))

private val LightPastels = PastelPalette(
    yellow = Orange, pink = Pink, lavender = Lavender, blue = Blue, olive = Mint,
    sand = Pastel(c(0xFFFFFFFF), Ink, c(0xFF6B6878)),
    card = c(0xFFFFFFFF),
    chart = Chart,
    dark = false,
)

private fun darkPastels(amoled: Boolean) = PastelPalette(
    yellow = Orange, pink = Pink, lavender = Lavender, blue = Blue, olive = Mint,
    sand = Pastel(c(0xFF26252C), c(0xFFEDECF2), c(0xFFA8A6B3)),
    card = c(0xFF1C1C21),
    chart = Chart,
    dark = true,
)

val LocalPastels = staticCompositionLocalOf { LightPastels }

/** "Task card" colours (lime, yellow, stone, coral) used by the Blocklist cards; same in light and dark. */
object TaskCards {
    val Lime = c(0xFFD3E38A)
    val Yellow = c(0xFFFFD25E)
    val Stone = c(0xFFDDDCD5)
    val Coral = c(0xFFF4654F)
    val Ink = c(0xFF111114)
    val all = listOf(Lime, Yellow, Stone, Coral)
    fun at(i: Int) = all[((i % all.size) + all.size) % all.size]
}

val LocalStatusColors = staticCompositionLocalOf {
    StatusColors(Color(0xFF1F8A4C), Color(0xFFE08A00), Color(0xFFD93A1F), Color(0xFF6D4DF2))
}

// ---- Widget style (Settings, Blocklist) ------------------------------------------------------

/**
 * Colours of the "widget board" look used by Settings and Blocklist: a soft grey board with
 * white tiles and black "ink" tiles, and one hot red-orange accent.
 */
@Immutable
data class WidgetColors(
    val board: Color,
    val tile: Color,
    val onTile: Color,
    val ink: Color,
    val onInk: Color,
    val accent: Color,
    val onAccent: Color,
    val muted: Color,
    val dark: Boolean,
)

private val LightWidgets = WidgetColors(
    board = AppBoardLight, tile = c(0xFFFFFFFF), onTile = Ink, ink = c(0xFF0E0E10), onInk = c(0xFFFFFFFF),
    accent = c(0xFFF2401D), onAccent = c(0xFFFFFFFF), muted = c(0xFF77757F), dark = false,
)

private fun darkWidgets(amoled: Boolean) = WidgetColors(
    board = if (amoled) c(0xFF000000) else AppBoardDark, tile = c(0xFF1C1C21), onTile = c(0xFFF7F6FA),
    ink = c(0xFFF4F3EF), onInk = Ink, accent = c(0xFFFF5A3C), onAccent = c(0xFFFFFFFF), muted = c(0xFFA8A6B3), dark = true,
)

val LocalWidgetColors = staticCompositionLocalOf { LightWidgets }

@Composable
fun ShieldTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    dynamicColor: Boolean = false,
    accent: AccentPreset = AccentPreset.VIOLET,
    content: @Composable () -> Unit,
) {
    val dark = when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK, ThemeMode.AMOLED -> true
    }
    val amoled = themeMode == ThemeMode.AMOLED
    val context = LocalContext.current
    val scheme = if (dynamicColor && Build.VERSION.SDK_INT >= 31) {
        val d = if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        if (amoled) d.copy(background = Color.Black, surface = Color.Black, surfaceContainerLowest = Color.Black) else d
    } else {
        shieldColorScheme(dark, amoled, accent)
    }
    val pastels = if (dark) darkPastels(amoled) else LightPastels
    val status = if (dark) {
        StatusColors(Color(0xFF6FD39A), Color(0xFFFDB45C), Color(0xFFFF7A66), Color(0xFFB9A6F7))
    } else {
        StatusColors(Color(0xFF1F8A4C), Color(0xFFE08A00), Color(0xFFD93A1F), Color(0xFF6D4DF2))
    }
    val widgets = if (dark) darkWidgets(amoled) else LightWidgets
    CompositionLocalProvider(LocalPastels provides pastels, LocalStatusColors provides status, LocalWidgetColors provides widgets) {
        MaterialTheme(colorScheme = scheme, typography = ShieldTypography, shapes = ShieldShapes) {
            // Text with no colour of its own (outside a Surface, or on a card with a custom colour)
            // otherwise falls back to black, which disappears on a dark background.
            CompositionLocalProvider(LocalContentColor provides scheme.onBackground, content = content)
        }
    }
}

/**
 * Gives Settings / Blocklist the widget-board look: grey board, white tiles, red accent for
 * switches, sliders and buttons. Everything inside keeps using MaterialTheme as usual.
 */
@Composable
fun WidgetStyle(content: @Composable () -> Unit) {
    val w = LocalWidgetColors.current
    val base = MaterialTheme.colorScheme
    val scheme = base.copy(
        primary = w.accent, onPrimary = w.onAccent,
        primaryContainer = w.accent.copy(alpha = 0.16f), onPrimaryContainer = w.onTile,
        secondaryContainer = w.accent.copy(alpha = 0.16f), onSecondaryContainer = w.onTile,
        background = w.board, surface = w.board, onBackground = w.onTile, onSurface = w.onTile,
        onSurfaceVariant = w.muted,
    )
    CompositionLocalProvider(LocalPastels provides LocalPastels.current.copy(card = w.tile)) {
        MaterialTheme(colorScheme = scheme, typography = MaterialTheme.typography, shapes = MaterialTheme.shapes) {
            CompositionLocalProvider(LocalContentColor provides scheme.onBackground, content = content)
        }
    }
}

/** Colours for content placed on an "ink" (black in light mode) tile. */
@Composable
fun InkScope(content: @Composable () -> Unit) {
    val w = LocalWidgetColors.current
    val base = MaterialTheme.colorScheme
    val scheme = base.copy(
        background = w.ink, surface = w.ink, onBackground = w.onInk, onSurface = w.onInk,
        onSurfaceVariant = w.onInk.copy(alpha = 0.62f),
        outline = w.onInk.copy(alpha = 0.3f), outlineVariant = w.onInk.copy(alpha = 0.16f),
        surfaceContainerHighest = w.onInk.copy(alpha = 0.18f),
    )
    CompositionLocalProvider(LocalPastels provides LocalPastels.current.copy(card = w.ink)) {
        MaterialTheme(colorScheme = scheme, typography = MaterialTheme.typography, shapes = MaterialTheme.shapes, content = content)
    }
}
