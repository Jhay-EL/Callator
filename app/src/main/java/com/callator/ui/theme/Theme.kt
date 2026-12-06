package com.callator.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.expressiveLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val CallatorExpressiveDarkColors = darkColorScheme(
    primary = Color(0xFF6EE7B7),
    onPrimary = Color(0xFF003824),
    primaryContainer = Color(0xFF0F5137),
    onPrimaryContainer = Color(0xFFA7F3D0),
    secondary = Color(0xFF7DD3FC),
    onSecondary = Color(0xFF00344C),
    secondaryContainer = Color(0xFF0C4A6E),
    onSecondaryContainer = Color(0xFFBAE6FD),
    tertiary = Color(0xFFC4B5FD),
    onTertiary = Color(0xFF2E1065),
    tertiaryContainer = Color(0xFF4C1D95),
    onTertiaryContainer = Color(0xFFEDE9FE),
    background = Color(0xFF0A0F18),
    onBackground = Color(0xFFEFF4FA),
    surface = Color(0xFF0F1724),
    onSurface = Color(0xFFEFF4FA),
    surfaceVariant = Color(0xFF1E293B),
    onSurfaceVariant = Color(0xFF9FB0C7),
    surfaceContainerLowest = Color(0xFF060A11),
    surfaceContainerLow = Color(0xFF111A29),
    surfaceContainer = Color(0xFF162032),
    surfaceContainerHigh = Color(0xFF1D2940),
    surfaceContainerHighest = Color(0xFF263550),
    outline = Color(0xFF475569),
    outlineVariant = Color(0xFF2B394F),
    error = Color(0xFFFCA5A5),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF7F1D1D),
    onErrorContainer = Color(0xFFFEE2E2)
)

private val CallatorExpressiveShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    largeIncreased = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp),
    extraLargeIncreased = RoundedCornerShape(32.dp),
    extraExtraLarge = RoundedCornerShape(48.dp)
)

private val BaseTypography = Typography()

private val CallatorExpressiveTypography = BaseTypography.copy(
    displaySmallEmphasized = BaseTypography.displaySmallEmphasized.copy(
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.5).sp,
        fontFeatureSettings = "tnum"
    ),
    headlineLargeEmphasized = BaseTypography.headlineLargeEmphasized.copy(
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.4).sp
    ),
    headlineMediumEmphasized = BaseTypography.headlineMediumEmphasized.copy(
        fontWeight = FontWeight.Bold
    ),
    titleMediumEmphasized = BaseTypography.titleMediumEmphasized.copy(
        fontWeight = FontWeight.SemiBold
    ),
    bodyLargeEmphasized = TextStyle(
        fontSize = 20.sp,
        lineHeight = 27.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 0.sp
    )
)

@Composable
fun CallatorTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }

        darkTheme -> CallatorExpressiveDarkColors
        else -> expressiveLightColorScheme()
    }

    MaterialExpressiveTheme(
        colorScheme = colorScheme,
        motionScheme = MotionScheme.expressive(),
        shapes = CallatorExpressiveShapes,
        typography = CallatorExpressiveTypography,
        content = content
    )
}
