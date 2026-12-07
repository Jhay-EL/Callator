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
    primary = Color(0xFF19B75A),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFF0F4F2B),
    onPrimaryContainer = Color(0xFFB8F3CD),
    secondary = Color(0xFF8AB4F8),
    onSecondary = Color(0xFF082D56),
    secondaryContainer = Color(0xFF202A3A),
    onSecondaryContainer = Color(0xFFD2E3FC),
    tertiary = Color(0xFFC4B5FD),
    onTertiary = Color(0xFF2E1065),
    tertiaryContainer = Color(0xFF392B5C),
    onTertiaryContainer = Color(0xFFEDE9FE),
    background = Color(0xFF0B0B0D),
    onBackground = Color(0xFFF5F5F7),
    surface = Color(0xFF0B0B0D),
    onSurface = Color(0xFFF5F5F7),
    surfaceVariant = Color(0xFF222227),
    onSurfaceVariant = Color(0xFF9EA0A8),
    surfaceContainerLowest = Color(0xFF050507),
    surfaceContainerLow = Color(0xFF17171A),
    surfaceContainer = Color(0xFF1E1E22),
    surfaceContainerHigh = Color(0xFF27272C),
    surfaceContainerHighest = Color(0xFF323238),
    outline = Color(0xFF4A4A52),
    outlineVariant = Color(0xFF2C2C32),
    error = Color(0xFFEF4444),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFF5C1919),
    onErrorContainer = Color(0xFFFEE2E2),
)

private val CallatorExpressiveShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    largeIncreased = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp),
    extraLargeIncreased = RoundedCornerShape(32.dp),
    extraExtraLarge = RoundedCornerShape(48.dp),
)

private val BaseTypography = Typography()

private val CallatorExpressiveTypography = BaseTypography.copy(
    displaySmallEmphasized = BaseTypography.displaySmallEmphasized.copy(
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.5).sp,
        fontFeatureSettings = "tnum",
    ),
    headlineLargeEmphasized = BaseTypography.headlineLargeEmphasized.copy(
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.4).sp,
    ),
    headlineMediumEmphasized = BaseTypography.headlineMediumEmphasized.copy(
        fontWeight = FontWeight.Bold,
    ),
    titleMediumEmphasized = BaseTypography.titleMediumEmphasized.copy(
        fontWeight = FontWeight.SemiBold,
    ),
    bodyLargeEmphasized = TextStyle(
        fontSize = 20.sp,
        lineHeight = 27.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 0.sp,
    ),
)

@Composable
fun CallatorTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val colorScheme = when {
        dynamicColor && (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) -> {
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
        content = content,
    )
}
