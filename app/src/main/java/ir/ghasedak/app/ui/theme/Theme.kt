package ir.ghasedak.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ir.ghasedak.app.R

val Vazir = FontFamily(
    Font(R.font.vazirmatn_regular, FontWeight.Normal),
    Font(R.font.vazirmatn_medium, FontWeight.Medium),
    Font(R.font.vazirmatn_semibold, FontWeight.SemiBold),
    Font(R.font.vazirmatn_bold, FontWeight.Bold)
)

data class GColors(
    val bgTop: Color,
    val bgBottom: Color,
    val surface: Color,
    val surfaceAlt: Color,
    val stroke: Color,
    val primary: Color,
    val primarySoft: Color,
    val accent: Color,
    val text: Color,
    val muted: Color,
    val success: Color,
    val error: Color,
    val warn: Color,
    val onPrimary: Color,
    val ring: Color
)

val LightG = GColors(
    bgTop = Color(0xFFE8F1F9),
    bgBottom = Color(0xFFF6FAFD),
    surface = Color(0xFFFFFFFF),
    surfaceAlt = Color(0xFFF2F7FB),
    stroke = Color(0xFFDDE8F1),
    primary = Color(0xFF0E8F9B),
    primarySoft = Color(0xFFD8F0F2),
    accent = Color(0xFF2F6FED),
    text = Color(0xFF13242F),
    muted = Color(0xFF73869A),
    success = Color(0xFF16A34A),
    error = Color(0xFFDC2626),
    warn = Color(0xFFE09B2D),
    onPrimary = Color(0xFFFFFFFF),
    ring = Color(0xFFCFE3F0)
)

val DarkG = GColors(
    bgTop = Color(0xFF08131A),
    bgBottom = Color(0xFF0D1B24),
    surface = Color(0xFF10212B),
    surfaceAlt = Color(0xFF162B37),
    stroke = Color(0xFF1F3947),
    primary = Color(0xFF3FC8D3),
    primarySoft = Color(0xFF123B41),
    accent = Color(0xFF6C9BFF),
    text = Color(0xFFE7F2F7),
    muted = Color(0xFF8AA3B2),
    success = Color(0xFF4ADE80),
    error = Color(0xFFF87171),
    warn = Color(0xFFFBBF24),
    onPrimary = Color(0xFF04222A),
    ring = Color(0xFF1B3341)
)

val LocalG = staticCompositionLocalOf { LightG }

private val AppTypography = Typography(
    displayLarge = TextStyle(fontFamily = Vazir, fontWeight = FontWeight.Bold, fontSize = 44.sp),
    displayMedium = TextStyle(fontFamily = Vazir, fontWeight = FontWeight.Bold, fontSize = 34.sp),
    headlineLarge = TextStyle(fontFamily = Vazir, fontWeight = FontWeight.Bold, fontSize = 26.sp),
    headlineMedium = TextStyle(fontFamily = Vazir, fontWeight = FontWeight.Bold, fontSize = 22.sp),
    headlineSmall = TextStyle(fontFamily = Vazir, fontWeight = FontWeight.SemiBold, fontSize = 19.sp),
    titleLarge = TextStyle(fontFamily = Vazir, fontWeight = FontWeight.SemiBold, fontSize = 17.sp),
    titleMedium = TextStyle(fontFamily = Vazir, fontWeight = FontWeight.Medium, fontSize = 15.sp),
    titleSmall = TextStyle(fontFamily = Vazir, fontWeight = FontWeight.Medium, fontSize = 13.sp),
    bodyLarge = TextStyle(fontFamily = Vazir, fontWeight = FontWeight.Normal, fontSize = 15.sp, lineHeight = 24.sp),
    bodyMedium = TextStyle(fontFamily = Vazir, fontWeight = FontWeight.Normal, fontSize = 13.5.sp, lineHeight = 21.sp),
    bodySmall = TextStyle(fontFamily = Vazir, fontWeight = FontWeight.Normal, fontSize = 12.sp, lineHeight = 18.sp),
    labelLarge = TextStyle(fontFamily = Vazir, fontWeight = FontWeight.Medium, fontSize = 14.sp),
    labelMedium = TextStyle(fontFamily = Vazir, fontWeight = FontWeight.Medium, fontSize = 12.sp),
    labelSmall = TextStyle(fontFamily = Vazir, fontWeight = FontWeight.Normal, fontSize = 11.sp)
)

@Composable
fun GhasedakTheme(
    mode: Int = 0,
    content: @Composable () -> Unit
) {
    val dark = when (mode) {
        1 -> false
        2 -> true
        else -> isSystemInDarkTheme()
    }
    val colors = if (dark) DarkG else LightG
    val scheme = if (dark) {
        darkColorScheme(
            primary = colors.primary,
            onPrimary = colors.onPrimary,
            background = colors.bgBottom,
            surface = colors.surface,
            onSurface = colors.text,
            surfaceVariant = colors.surfaceAlt,
            onSurfaceVariant = colors.muted,
            outline = colors.stroke,
            error = colors.error
        )
    } else {
        lightColorScheme(
            primary = colors.primary,
            onPrimary = colors.onPrimary,
            background = colors.bgBottom,
            surface = colors.surface,
            onSurface = colors.text,
            surfaceVariant = colors.surfaceAlt,
            onSurfaceVariant = colors.muted,
            outline = colors.stroke,
            error = colors.error
        )
    }
    CompositionLocalProvider(LocalG provides colors) {
        MaterialTheme(colorScheme = scheme, typography = AppTypography, content = content)
    }
}

@Composable
fun appBackgroundBrush(): Brush {
    val c = LocalG.current
    return Brush.verticalGradient(listOf(c.bgTop, c.bgBottom))
}

val CardRadius = 24.dp
val SmallRadius = 16.dp
