package io.github.norobb.longcut.ui

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.norobb.longcut.R

/** Colours from docs/DESIGN-LANGUAGE.md. `onBlaze` is dark in both modes because the sign stays yellow. */
@Immutable
data class SignColors(
    val dark: Boolean,
    val blaze: Color, val onBlaze: Color, val ink: Color, val ground: Color, val sheet: Color, val sheetHigh: Color,
    val post: Color, val water: Color, val moss: Color, val rowan: Color,
)

internal val Day = SignColors(
    dark = false, blaze = Color(0xFFFFCB1F), onBlaze = Color(0xFF15181A), ink = Color(0xFF15181A), ground = Color(0xFFEDF0EA), sheet = Color.White,
    sheetHigh = Color(0xFFE0E5DC), post = Color(0xFF59615B), water = Color(0xFF1B6CA8), moss = Color(0xFF2C7548), rowan = Color(0xFFBE2F26),
)
internal val Night = SignColors(
    dark = true, blaze = Color(0xFFFFCB1F), onBlaze = Color(0xFF15181A), ink = Color(0xFFF1F3EE), ground = Color(0xFF111412), sheet = Color(0xFF1C201D),
    sheetHigh = Color(0xFF2A302B), post = Color(0xFFA3ACA4), water = Color(0xFF7DB9E8), moss = Color(0xFF83C99A), rowan = Color(0xFFFF9A8E),
)

/** Wallpaper as an option: only the signs take on its colour, surfaces and meaning colours stay. */
private fun SignColors.with(s: ColorScheme) = copy(blaze = s.primaryContainer, onBlaze = s.onPrimaryContainer)

/** Material components get the same colours. Yellow is never `primary`: that would be yellow text on a light ground. */
private fun SignColors.scheme(): ColorScheme = (if (dark) darkColorScheme() else lightColorScheme()).copy(
    primary = ink, onPrimary = ground, primaryContainer = blaze, onPrimaryContainer = onBlaze, inversePrimary = blaze,
    secondary = post, onSecondary = sheet, secondaryContainer = sheetHigh, onSecondaryContainer = ink,
    tertiary = water, onTertiary = if (dark) ground else Color.White, tertiaryContainer = lerp(sheet, water, 0.18f), onTertiaryContainer = ink,
    error = rowan, onError = if (dark) ground else Color.White, errorContainer = lerp(sheet, rowan, 0.16f), onErrorContainer = ink,
    background = ground, onBackground = ink, surface = ground, onSurface = ink, surfaceVariant = sheetHigh, onSurfaceVariant = post, surfaceTint = ink,
    surfaceBright = sheet, surfaceDim = sheetHigh, surfaceContainerLowest = sheet, surfaceContainerLow = sheet, surfaceContainer = sheet,
    surfaceContainerHigh = sheet, surfaceContainerHighest = sheetHigh, outline = post, outlineVariant = lerp(sheet, ink, 0.16f),
    inverseSurface = ink, inverseOnSurface = ground,
)

@OptIn(ExperimentalTextApi::class)
val NationalPark = FontFamily(
    listOf(400, 450, 600, 700, 800).map { Font(R.font.national_park, FontWeight(it), variationSettings = FontVariation.Settings(FontVariation.weight(it))) },
)

private fun type(size: Int, line: Int, weight: Int) = TextStyle(
    fontFamily = NationalPark, fontWeight = FontWeight(weight), fontSize = size.sp, lineHeight = line.sp,
    // Times and distances should not jump while counting.
    fontFeatureSettings = "tnum",
    lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
)

private val Type = Typography(
    displayLarge = type(64, 64, 800), displayMedium = type(48, 50, 800), displaySmall = type(38, 40, 800),
    headlineLarge = type(34, 37, 800), headlineMedium = type(29, 32, 700), headlineSmall = type(25, 29, 700),
    titleLarge = type(22, 26, 700), titleMedium = type(18, 23, 700), titleSmall = type(16, 20, 700),
    bodyLarge = type(17, 24, 450), bodyMedium = type(16, 22, 450), bodySmall = type(14, 19, 450),
    labelLarge = type(16, 20, 600), labelMedium = type(14, 18, 600), labelSmall = type(13, 16, 600),
)

private val Corners = Shapes(
    extraSmall = RoundedCornerShape(6.dp), small = RoundedCornerShape(12.dp), medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(14.dp), extraLarge = RoundedCornerShape(20.dp),
    largeIncreased = RoundedCornerShape(14.dp), extraLargeIncreased = RoundedCornerShape(20.dp), extraExtraLarge = RoundedCornerShape(20.dp),
)

/** Beauty as a colour, the same everywhere: plain in post grey, beautiful in sign yellow. */
fun beautyColor(b: Int, c: SignColors): Color = lerp(c.post, c.blaze, ((b - 25) / 55f).coerceIn(0f, 1f))

private val LocalSign = staticCompositionLocalOf { Day }

/** Short form for the design language colours: `Sign.blaze`. */
val Sign: SignColors @Composable get() = LocalSign.current

@Composable
fun LongcutTheme(dark: Boolean = isSystemInDarkTheme(), wallpaper: Boolean = false, content: @Composable () -> Unit) {
    val ctx = LocalContext.current
    val colors = remember(dark, wallpaper) {
        val base = if (dark) Night else Day
        if (wallpaper && Build.VERSION.SDK_INT >= 31) base.with(if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)) else base
    }
    MaterialExpressiveTheme(colorScheme = remember(colors) { colors.scheme() }, motionScheme = MotionScheme.expressive(), shapes = Corners, typography = Type) {
        CompositionLocalProvider(LocalSign provides colors, content = content)
    }
}
