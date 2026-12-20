package com.shieldhero.app.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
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
import com.shieldhero.app.R
import com.shieldhero.app.domain.model.AccentPreset
import com.shieldhero.app.domain.model.ThemeMode

// ---- Fonts -----------------------------------------------------------------------------------

private val provider = GoogleFont.Provider(
    providerAuthority = "com.google.android.gms.fonts",
    providerPackage = "com.google.android.gms",
    certificates = R.array.com_google_android_gms_fonts_certs,
)

private fun googleFamily(name: String, vararg weights: FontWeight) =
    FontFamily(weights.map { Font(googleFont = GoogleFont(name), fontProvider = provider, weight = it) })

val JakartaSans = googleFamily("Plus Jakarta Sans", FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold, FontWeight.Bold, FontWeight.ExtraBold)
val JetBrainsMono = googleFamily("JetBrains Mono", FontWeight.Normal, FontWeight.Medium, FontWeight.Bold)

private val base = Typography()
val ShieldTypography = Typography(
    displayLarge = base.displayLarge.copy(fontFamily = JakartaSans, fontWeight = FontWeight.Bold),
    displayMedium = base.displayMedium.copy(fontFamily = JakartaSans, fontWeight = FontWeight.Bold),
    displaySmall = base.displaySmall.copy(fontFamily = JakartaSans, fontWeight = FontWeight.Bold),
    headlineLarge = base.headlineLarge.copy(fontFamily = JakartaSans, fontWeight = FontWeight.SemiBold),
    headlineMedium = base.headlineMedium.copy(fontFamily = JakartaSans, fontWeight = FontWeight.SemiBold),
    headlineSmall = base.headlineSmall.copy(fontFamily = JakartaSans, fontWeight = FontWeight.SemiBold),
    titleLarge = base.titleLarge.copy(fontFamily = JakartaSans, fontWeight = FontWeight.SemiBold),
    titleMedium = base.titleMedium.copy(fontFamily = JakartaSans, fontWeight = FontWeight.SemiBold),
    titleSmall = base.titleSmall.copy(fontFamily = JakartaSans, fontWeight = FontWeight.SemiBold),
    bodyLarge = base.bodyLarge.copy(fontFamily = JakartaSans),
    bodyMedium = base.bodyMedium.copy(fontFamily = JakartaSans),
    bodySmall = base.bodySmall.copy(fontFamily = JakartaSans),
    labelLarge = base.labelLarge.copy(fontFamily = JakartaSans, fontWeight = FontWeight.SemiBold),
    labelMedium = base.labelMedium.copy(fontFamily = JakartaSans, fontWeight = FontWeight.Medium),
    labelSmall = base.labelSmall.copy(fontFamily = JakartaSans, fontWeight = FontWeight.Medium),
)

val ShieldShapes = Shapes(
    extraSmall = RoundedCornerShape(10.dp),
    small = RoundedCornerShape(14.dp),
    medium = RoundedCornerShape(20.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

// ---- Colours ---------------------------------------------------------------------------------

private data class Tone(val primary: Long, val onPrimary: Long, val container: Long, val onContainer: Long)
private data class AccentTones(val light: Tone, val dark: Tone)

private val accents = mapOf(
    AccentPreset.SUNNY to AccentTones(Tone(0xFFF9B921, 0xFF1C1B1A, 0xFFFFE7A8, 0xFF4A3500), Tone(0xFFFFC94A, 0xFF2E2200, 0xFF5C4300, 0xFFFFE7A8)),
    AccentPreset.EMERALD to AccentTones(Tone(0xFF059669, 0xFFFFFFFF, 0xFFD1FAE5, 0xFF064E3B), Tone(0xFF34D399, 0xFF003826, 0xFF065F46, 0xFFA7F3D0)),
    AccentPreset.INDIGO to AccentTones(Tone(0xFF4F46E5, 0xFFFFFFFF, 0xFFE0E7FF, 0xFF312E81), Tone(0xFFA5B4FC, 0xFF1E1B4B, 0xFF3730A3, 0xFFE0E7FF)),
    AccentPreset.SKY to AccentTones(Tone(0xFF0284C7, 0xFFFFFFFF, 0xFFE0F2FE, 0xFF0C4A6E), Tone(0xFF7DD3FC, 0xFF082F49, 0xFF075985, 0xFFE0F2FE)),
    AccentPreset.AMBER to AccentTones(Tone(0xFFB45309, 0xFFFFFFFF, 0xFFFEF3C7, 0xFF78350F), Tone(0xFFFCD34D, 0xFF451A03, 0xFF92400E, 0xFFFEF3C7)),
    AccentPreset.CORAL to AccentTones(Tone(0xFFE11D48, 0xFFFFFFFF, 0xFFFFE4E6, 0xFF881337), Tone(0xFFFDA4AF, 0xFF4C0519, 0xFF9F1239, 0xFFFFE4E6)),
)

private fun c(v: Long) = Color(v)

fun shieldColorScheme(dark: Boolean, amoled: Boolean, accent: AccentPreset): ColorScheme {
    val tones = accents.getValue(accent)
    return if (dark) {
        val t = tones.dark
        val bg = if (amoled) c(0xFF000000) else c(0xFF161412)
        darkColorScheme(
            primary = c(t.primary), onPrimary = c(t.onPrimary), primaryContainer = c(t.container), onPrimaryContainer = c(t.onContainer),
            secondary = c(0xFFC4B9FF), onSecondary = c(0xFF2A1F66), secondaryContainer = c(0xFF3F3480), onSecondaryContainer = c(0xFFE6E0FF),
            tertiary = c(0xFFB5CF6B), onTertiary = c(0xFF233300), tertiaryContainer = c(0xFF3F5212), onTertiaryContainer = c(0xFFDCEBB4),
            error = c(0xFFFF8A80), onError = c(0xFF4A0A05), errorContainer = c(0xFF7A2A22), onErrorContainer = c(0xFFFFDAD5),
            background = bg, onBackground = c(0xFFF1EDE7), surface = bg, onSurface = c(0xFFF1EDE7),
            surfaceVariant = c(if (amoled) 0xFF1E1C1A else 0xFF34302C), onSurfaceVariant = c(0xFFB3ACA3),
            surfaceContainerLowest = c(if (amoled) 0xFF000000 else 0xFF0F0E0D),
            surfaceContainerLow = c(if (amoled) 0xFF0B0A09 else 0xFF1D1B19),
            surfaceContainer = c(if (amoled) 0xFF121110 else 0xFF23211E),
            surfaceContainerHigh = c(if (amoled) 0xFF181716 else 0xFF2A2724),
            surfaceContainerHighest = c(if (amoled) 0xFF22201E else 0xFF34302C),
            outline = c(0xFF5A544D), outlineVariant = c(0xFF3A3632),
        )
    } else {
        val t = tones.light
        lightColorScheme(
            primary = c(t.primary), onPrimary = c(t.onPrimary), primaryContainer = c(t.container), onPrimaryContainer = c(t.onContainer),
            secondary = c(0xFF6C5BD4), onSecondary = c(0xFFFFFFFF), secondaryContainer = c(0xFFE3DEFA), onSecondaryContainer = c(0xFF2A1F66),
            tertiary = c(0xFF6F8F2A), onTertiary = c(0xFFFFFFFF), tertiaryContainer = c(0xFFE4EDC8), onTertiaryContainer = c(0xFF2B3A08),
            error = c(0xFFC2412E), onError = c(0xFFFFFFFF), errorContainer = c(0xFFF6D6D1), onErrorContainer = c(0xFF6B1A10),
            background = c(0xFFEFEDE9), onBackground = c(0xFF1C1B1A), surface = c(0xFFEFEDE9), onSurface = c(0xFF1C1B1A),
            surfaceVariant = c(0xFFE0DCD6), onSurfaceVariant = c(0xFF6F6A64),
            surfaceContainerLowest = c(0xFFFFFFFF), surfaceContainerLow = c(0xFFF7F5F2), surfaceContainer = c(0xFFF3F1ED),
            surfaceContainerHigh = c(0xFFE9E6E1), surfaceContainerHighest = c(0xFFE0DCD6),
            outline = c(0xFFBDB7AF), outlineVariant = c(0xFFE2DED8),
        )
    }
}

/** Fixed semantic colours. */
@Immutable
data class StatusColors(val success: Color, val warning: Color, val danger: Color, val focus: Color)

/** Soft card colours (pink / lavender / sand / yellow) with matching text and tag colours. */
@Immutable
data class Pastel(val container: Color, val content: Color, val tag: Color)

@Immutable
data class PastelPalette(
    val yellow: Pastel,
    val pink: Pastel,
    val lavender: Pastel,
    val sand: Pastel,
    val olive: Pastel,
    /** Card surface used for white "bento" cards. */
    val card: Color,
    /** Bar chart colours, in order. */
    val chart: List<Color>,
    val dark: Boolean,
)

private val LightPastels = PastelPalette(
    yellow = Pastel(c(0xFFFCC53A), c(0xFF1C1B1A), c(0xFF8A5A00)),
    pink = Pastel(c(0xFFF6D6D1), c(0xFF2B1D1A), c(0xFFC2412E)),
    lavender = Pastel(c(0xFFE3DEFA), c(0xFF1F1A3A), c(0xFF6C5BD4)),
    sand = Pastel(c(0xFFD9D1C7), c(0xFF2A2621), c(0xFF6F6A64)),
    olive = Pastel(c(0xFFDCE8B8), c(0xFF22300A), c(0xFF6F8F2A)),
    card = c(0xFFFFFFFF),
    chart = listOf(c(0xFFFBBF24), c(0xFF6E4034), c(0xFF84A62E), c(0xFF7B7365), c(0xFF8E7CF0), c(0xFFE07A5F)),
    dark = false,
)

private fun darkPastels(amoled: Boolean) = PastelPalette(
    yellow = Pastel(c(0xFFFFC94A), c(0xFF1C1B1A), c(0xFF5C4300)),
    pink = Pastel(c(0xFF4A2E2A), c(0xFFF6D6D1), c(0xFFFF9C8C)),
    lavender = Pastel(c(0xFF332D55), c(0xFFE6E0FF), c(0xFFC4B9FF)),
    sand = Pastel(c(0xFF3B3631), c(0xFFEDE6DC), c(0xFFC9BFB2)),
    olive = Pastel(c(0xFF323D1A), c(0xFFDCEBB4), c(0xFFB5CF6B)),
    card = if (amoled) c(0xFF121110) else c(0xFF24211E),
    chart = listOf(c(0xFFFFC94A), c(0xFFC07A62), c(0xFFA4C74F), c(0xFFA39A8D), c(0xFFA799FF), c(0xFFF09A80)),
    dark = true,
)

val LocalPastels = staticCompositionLocalOf { LightPastels }

val LocalStatusColors = staticCompositionLocalOf {
    StatusColors(Color(0xFF84A62E), Color(0xFFF5B82E), Color(0xFFC2412E), Color(0xFF7C6BE0))
}

@Composable
fun ShieldTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    dynamicColor: Boolean = false,
    accent: AccentPreset = AccentPreset.SUNNY,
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
        StatusColors(Color(0xFFA4C74F), Color(0xFFFFC94A), Color(0xFFFF8A80), Color(0xFFA799FF))
    } else {
        StatusColors(Color(0xFF6F8F2A), Color(0xFFE0A100), Color(0xFFC2412E), Color(0xFF6C5BD4))
    }
    CompositionLocalProvider(LocalPastels provides pastels, LocalStatusColors provides status) {
        MaterialTheme(colorScheme = scheme, typography = ShieldTypography, shapes = ShieldShapes, content = content)
    }
}
