package com.elderradio.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp

@Immutable
data class ElderPalette(
    val bg: Color,
    val surface: Color,
    val surfaceActive: Color,
    val border: Color,
    val text: Color,
    val subText: Color,
    val accent: Color,
    val accentDark: Color,
    val accentSoft: Color,
    val starText: Color,
    val starBg: Color,
    val starBorder: Color,
    val btnBg: Color,
    val btnText: Color,
    val bannerBg: Color,
    val bannerText: Color,
    val bannerBorder: Color
)

val LightElderPalette = ElderPalette(
    bg = Color(0xFFFAF6F0),
    surface = Color(0xFFFFFFFF),
    surfaceActive = Color(0xFFFFF1EC),
    border = Color(0xFFE5DDD2),
    text = Color(0xFF1A1614),
    subText = Color(0xFF57504A),
    accent = Color(0xFFC83825),
    accentDark = Color(0xFFA52A1A),
    accentSoft = Color(0xFFFCE8E4),
    starText = Color(0xFFB45309),
    starBg = Color(0xFFFEF3C7),
    starBorder = Color(0xFFF59E0B),
    btnBg = Color(0xFFF1EAE0),
    btnText = Color(0xFF1A1614),
    bannerBg = Color(0xFFFEF3C7),
    bannerText = Color(0xFF92400E),
    bannerBorder = Color(0xFFF59E0B)
)

val DarkElderPalette = ElderPalette(
    bg = Color(0xFF111315),
    surface = Color(0xFF1D2126),
    surfaceActive = Color(0xFF2E1A18),
    border = Color(0xFF363E47),
    text = Color(0xFFFAF9F6),
    subText = Color(0xFFC5CCD4),
    accent = Color(0xFFF0523E),
    accentDark = Color(0xFFD93B27),
    accentSoft = Color(0xFF3D1D19),
    starText = Color(0xFFFBBF24),
    starBg = Color(0xFF3B2E0D),
    starBorder = Color(0xFFF59E0B),
    btnBg = Color(0xFF2A3038),
    btnText = Color(0xFFFAF9F6),
    bannerBg = Color(0xFF3B2E0D),
    bannerText = Color(0xFFFDE68A),
    bannerBorder = Color(0xFFF59E0B)
)

val LocalElderPalette = staticCompositionLocalOf { LightElderPalette }
val LocalFontScale = staticCompositionLocalOf { 1.0f }

/**
 * 适老化独立字号体系：
 * 锁定系统 fontScale 为 1.0f，防止与国产手机系统“老年模式 1.5x 大字”双重叠加导致按钮撑爆、错位截断；
 * 由 APP 内部提供精准可控的“标准大字 (1.0f)”与“超大关怀 (1.12f)”两档字号。
 */
@Composable
fun ElderRadioTheme(
    darkTheme: Boolean,
    extraLargeFont: Boolean,
    content: @Composable () -> Unit
) {
    val palette = if (darkTheme) DarkElderPalette else LightElderPalette
    val appScale = if (extraLargeFont) 1.12f else 1.0f
    val currentDensity = LocalDensity.current
    val controlledDensity = Density(density = currentDensity.density, fontScale = 1.0f)

    val m3Scheme = if (darkTheme) {
        darkColorScheme(
            primary = palette.accent,
            background = palette.bg,
            surface = palette.surface,
            onBackground = palette.text,
            onSurface = palette.text
        )
    } else {
        lightColorScheme(
            primary = palette.accent,
            background = palette.bg,
            surface = palette.surface,
            onBackground = palette.text,
            onSurface = palette.text
        )
    }

    MaterialTheme(colorScheme = m3Scheme) {
        CompositionLocalProvider(
            LocalDensity provides controlledDensity,
            LocalElderPalette provides palette,
            LocalFontScale provides appScale,
            content = content
        )
    }
}

@Composable
fun scaledSp(base: Float): TextUnit = (base * LocalFontScale.current).sp
