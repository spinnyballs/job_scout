package com.jobscout.android.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.jobscout.android.model.JobStatus

private val LocalJobScoutColors = staticCompositionLocalOf { DarkExtraColors }

private val JobScoutShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

/**
 * App theme. Follows the phone's dark/light setting and uses the Job Scout palette.
 * [dynamicColor] switches to the wallpaper-based Material You palette on Android 12+;
 * it's off until there's a setting for it, so the app keeps its own look by default.
 */
@Composable
fun JobScoutTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> DarkColors
        else -> LightColors
    }
    val extraColors = if (darkTheme) DarkExtraColors else LightExtraColors

    CompositionLocalProvider(LocalJobScoutColors provides extraColors) {
        MaterialTheme(
            colorScheme = colorScheme,
            shapes = JobScoutShapes,
            content = content
        )
    }
}

object JobScoutTheme {
    val colors: JobScoutColors
        @Composable
        @ReadOnlyComposable
        get() = LocalJobScoutColors.current
}

/** Colour for a 0–100 match score: 70+ strong, 50–69 worth a look, below 50 weak. */
@Composable
@ReadOnlyComposable
fun scoreColor(score: Int): Color {
    val colors = JobScoutTheme.colors
    return when {
        score >= 70 -> colors.scoreStrong
        score >= 50 -> colors.scoreMid
        else -> colors.scoreWeak
    }
}

/** The tint used for a pipeline stage everywhere it appears. */
@Composable
@ReadOnlyComposable
fun stageTint(status: JobStatus): Tint {
    val colors = JobScoutTheme.colors
    return when (status) {
        JobStatus.DISCOVERED -> colors.stageNew
        JobStatus.SHORTLISTED -> colors.stageShortlisted
        JobStatus.TAILORED -> colors.stageTailored
        JobStatus.APPLIED -> colors.stageApplied
        JobStatus.INTERVIEW -> colors.stageInterview
        JobStatus.NO_REPLY,
        JobStatus.REJECTED,
        JobStatus.SKIPPED,
        JobStatus.BLOCKED -> colors.stageClosed
    }
}
