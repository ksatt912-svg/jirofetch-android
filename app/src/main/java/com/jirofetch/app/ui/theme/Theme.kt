package com.jirofetch.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object FetchColors {
    val Canvas = Color(0xFF0A1020)
    val Surface = Color(0xFF121A2F)
    val SurfaceInset = Color(0xFF1A2540)
    val Hairline = Color(0xFF314468)
    val ElectricBlue = Color(0xFF38BDF8)
    val Cobalt = Color(0xFF2563EB)
    val Amber = Color(0xFFF59E0B)
    val Green = Color(0xFF22C55E)
    val Red = Color(0xFFF87171)
    val TextPrimary = Color(0xFFF4F7FC)
    val TextSecondary = Color(0xFF9FB0CE)
}

private val FetchDarkColors = darkColorScheme(
    primary = FetchColors.ElectricBlue,
    onPrimary = Color(0xFF041322),
    primaryContainer = FetchColors.Cobalt,
    onPrimaryContainer = Color.White,
    secondary = FetchColors.Amber,
    onSecondary = Color(0xFF1A1000),
    background = FetchColors.Canvas,
    onBackground = FetchColors.TextPrimary,
    surface = FetchColors.Surface,
    onSurface = FetchColors.TextPrimary,
    surfaceVariant = FetchColors.SurfaceInset,
    onSurfaceVariant = FetchColors.TextSecondary,
    outline = FetchColors.Hairline,
    error = FetchColors.Red,
    onError = Color(0xFF1F0909)
)

@Composable
fun JiroFetchTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val typography = remember(context) {
        val bodyFamily = runCatching {
            FontFamily(
                Font("fonts/MyanmarSansPro-Regular.ttf", context.assets, weight = FontWeight.Normal),
                Font("fonts/Padauk-Bold.ttf", context.assets, weight = FontWeight.Bold)
            )
        }.getOrDefault(FontFamily.SansSerif)

        val displayFamily = runCatching {
            FontFamily(
                Font("fonts/Padauk-Bold.ttf", context.assets, weight = FontWeight.Bold),
                Font("fonts/MyanmarSansPro-Regular.ttf", context.assets, weight = FontWeight.Medium)
            )
        }.getOrDefault(FontFamily.SansSerif)

        Typography(
            titleLarge = TextStyle(fontFamily = displayFamily, fontWeight = FontWeight.Bold, fontSize = 21.sp, lineHeight = 27.sp),
            titleMedium = TextStyle(fontFamily = displayFamily, fontWeight = FontWeight.Bold, fontSize = 16.sp, lineHeight = 22.sp),
            titleSmall = TextStyle(fontFamily = bodyFamily, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, lineHeight = 20.sp),
            bodyLarge = TextStyle(fontFamily = bodyFamily, fontWeight = FontWeight.Normal, fontSize = 15.sp, lineHeight = 22.sp),
            bodyMedium = TextStyle(fontFamily = bodyFamily, fontWeight = FontWeight.Normal, fontSize = 13.5.sp, lineHeight = 19.sp),
            bodySmall = TextStyle(fontFamily = bodyFamily, fontWeight = FontWeight.Normal, fontSize = 12.sp, lineHeight = 17.sp),
            labelLarge = TextStyle(fontFamily = bodyFamily, fontWeight = FontWeight.Medium, fontSize = 13.5.sp, lineHeight = 19.sp),
            labelMedium = TextStyle(fontFamily = bodyFamily, fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 16.sp),
            labelSmall = TextStyle(fontFamily = bodyFamily, fontWeight = FontWeight.Medium, fontSize = 11.sp, lineHeight = 15.sp)
        )
    }

    MaterialTheme(
        colorScheme = FetchDarkColors,
        typography = typography,
        content = content
    )
}
