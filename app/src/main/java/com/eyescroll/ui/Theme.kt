package com.eyescroll.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

private val Light = lightColorScheme(
    primary = Color(0xFF1F6864), onPrimary = Color(0xFFFFFDF6),
    primaryContainer = Color(0xFFCFE6E1), onPrimaryContainer = Color(0xFF0E3A37),
    secondary = Color(0xFFA8483A), onSecondary = Color(0xFFFFFDF6),
    secondaryContainer = Color(0xFFFFDDD5), onSecondaryContainer = Color(0xFF5A1D13),
    tertiaryContainer = Color(0xFFFFE9A6), onTertiaryContainer = Color(0xFF4A3900),
    background = Color(0xFFFFF4DF), onBackground = Color(0xFF1B2420),
    surface = Color(0xFFFFFBF1), onSurface = Color(0xFF1B2420),
    surfaceVariant = Color(0xFFF3E8CF), onSurfaceVariant = Color(0xFF58615A),
    surfaceContainerHigh = Color(0xFFFFFBF1),
    outline = Color(0xFF837C69), outlineVariant = Color(0xFFE6DABD),
    error = Color(0xFFA8301C), onError = Color(0xFFFFFDF6)
)

private val Dark = darkColorScheme(
    primary = Color(0xFF85CEC8), onPrimary = Color(0xFF0B2E2B),
    primaryContainer = Color(0xFF1E4643), onPrimaryContainer = Color(0xFFC9ECE7),
    secondary = Color(0xFFFFA897), onSecondary = Color(0xFF4A160D),
    secondaryContainer = Color(0xFF5B2A21), onSecondaryContainer = Color(0xFFFFDDD5),
    tertiaryContainer = Color(0xFF4B3D0E), onTertiaryContainer = Color(0xFFFFE9A6),
    background = Color(0xFF101512), onBackground = Color(0xFFF4EEDF),
    surface = Color(0xFF1A211D), onSurface = Color(0xFFF4EEDF),
    surfaceVariant = Color(0xFF252E29), onSurfaceVariant = Color(0xFFADB7AF),
    surfaceContainerHigh = Color(0xFF1F2723),
    outline = Color(0xFF7D877F), outlineVariant = Color(0xFF303B35),
    error = Color(0xFFFFB4A5), onError = Color(0xFF5A1D13)
)

private val Type = Typography(
    displaySmall = TextStyle(fontSize = 34.sp, lineHeight = 38.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.02).em),
    headlineSmall = TextStyle(fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.01).em),
    titleMedium = TextStyle(fontSize = 17.sp, lineHeight = 23.sp, fontWeight = FontWeight.SemiBold),
    bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 23.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
    labelLarge = TextStyle(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold),
    labelMedium = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium)
)

/** [dark] is forced on for the floating box, which must read well over any app. */
@Composable
internal fun EyeScrollTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) = MaterialTheme(
    colorScheme = if (dark) Dark else Light,
    typography = Type,
    shapes = Shapes(small = RoundedCornerShape(12.dp), medium = RoundedCornerShape(20.dp), large = RoundedCornerShape(28.dp)),
    content = content
)
