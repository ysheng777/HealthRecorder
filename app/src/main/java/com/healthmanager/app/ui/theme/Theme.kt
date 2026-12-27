package com.healthmanager.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

val Primary = Color(0xFF0F8F7D)
val PrimaryDark = Color(0xFF0B6F61)
val PrimarySoft = Color(0xFFE8F5F2)
val PageBg = Color(0xFFF3F7F6)
val CardBg = Color(0xFFFFFFFF)
val MainText = Color(0xFF18312D)
val SecondaryText = Color(0xFF6B7D78)
val DividerColor = Color(0xFFE4EDEA)
val Coral = Color(0xFFE4775E)
val Blue = Color(0xFF3F84C5)
val Amber = Color(0xFFD9A13B)
val AmberSoft = Color(0xFFFFF7E8)
val Danger = Color(0xFFD9534F)
val DangerSoft = Color(0xFFFFF4F2)
val Success = Color(0xFF2E9E6B)

private val LightColors = lightColorScheme(
    primary = Primary,
    onPrimary = Color.White,
    primaryContainer = PrimarySoft,
    onPrimaryContainer = PrimaryDark,
    secondary = PrimaryDark,
    onSecondary = Color.White,
    secondaryContainer = PrimarySoft,
    onSecondaryContainer = PrimaryDark,
    tertiary = Amber,
    onTertiary = Color.White,
    background = PageBg,
    onBackground = MainText,
    surface = CardBg,
    onSurface = MainText,
    surfaceVariant = Color(0xFFF6FAF9),
    onSurfaceVariant = SecondaryText,
    outline = DividerColor,
    outlineVariant = DividerColor,
    error = Danger,
    onError = Color.White,
    errorContainer = DangerSoft,
    onErrorContainer = Danger,
)

private val AppTypography = Typography(
    headlineMedium = TextStyle(fontSize = 24.sp, fontWeight = FontWeight.Bold, lineHeight = 32.sp),
    headlineSmall = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.Bold, lineHeight = 28.sp),
    titleLarge = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.SemiBold, lineHeight = 26.sp),
    titleMedium = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.SemiBold, lineHeight = 24.sp),
    titleSmall = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold, lineHeight = 20.sp),
    bodyLarge = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Normal, lineHeight = 23.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Normal, lineHeight = 21.sp),
    bodySmall = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Normal, lineHeight = 18.sp),
    labelLarge = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold, lineHeight = 20.sp),
    labelMedium = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium, lineHeight = 16.sp),
    labelSmall = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Normal, lineHeight = 15.sp),
)

@Composable
fun HealthManagerTheme(
    darkTheme: Boolean = false,
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = LightColors,
        typography = AppTypography,
        content = content,
    )
}
