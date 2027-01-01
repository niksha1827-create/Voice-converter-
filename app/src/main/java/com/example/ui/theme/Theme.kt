package com.example.ui.theme

import android.app.Activity
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat

private val KathaVoiceColorScheme = darkColorScheme(
    primary = AmberGold,
    onPrimary = ObsidianDeep,
    primaryContainer = AmberGoldContainer,
    onPrimaryContainer = AmberGoldBright,
    secondary = TwilightTeal,
    onSecondary = ObsidianDeep,
    secondaryContainer = TwilightTealContainer,
    onSecondaryContainer = TwilightTealBright,
    tertiary = MoodFantasy,
    onTertiary = ObsidianDeep,
    background = ObsidianCanvas,
    onBackground = ParchmentText,
    surface = SlateSurface,
    onSurface = ParchmentText,
    surfaceVariant = SlateSurfaceHigh,
    onSurfaceVariant = ParchmentMuted,
    surfaceContainerLowest = ObsidianDeep,
    surfaceContainerLow = ObsidianCanvas,
    surfaceContainer = SlateSurface,
    surfaceContainerHigh = SlateSurfaceHigh,
    surfaceContainerHighest = SlateSurfaceHighest,
    outline = SlateOutline,
    outlineVariant = SlateOutlineSubtle,
    error = CrimsonError,
    onError = ObsidianDeep,
    errorContainer = CrimsonContainer,
    onErrorContainer = CrimsonError
)

private val KathaVoiceShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
fun KathaVoiceTheme(content: @Composable () -> Unit) {
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window
            if (window != null) {
                WindowCompat.getInsetsController(window, view).apply {
                    isAppearanceLightStatusBars = false
                    isAppearanceLightNavigationBars = false
                }
            }
        }
    }

    MaterialTheme(
        colorScheme = KathaVoiceColorScheme,
        typography = Typography,
        shapes = KathaVoiceShapes,
        content = content
    )
}
