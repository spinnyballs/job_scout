package com.jobscout.android.ui.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

// Brand palette, shared with the desktop dashboard (desktop/static/styles.css).
internal val ScoutBlue = Color(0xFF4F8CFF)
internal val Ground = Color(0xFF0F1117)
internal val Surface = Color(0xFF171B24)

internal val DarkColors = darkColorScheme(
    primary = ScoutBlue,
    onPrimary = Color(0xFF0B1220),
    primaryContainer = Color(0xFF1C2B4A),
    onPrimaryContainer = Color(0xFFD6E3FF),
    inversePrimary = Color(0xFF2563EB),
    secondary = Color(0xFFB7C3DA),
    onSecondary = Color(0xFF1E2330),
    secondaryContainer = Color(0xFF2A3346),
    onSecondaryContainer = Color(0xFFD6DEEE),
    tertiary = Color(0xFFC4A5FF),
    onTertiary = Color(0xFF24164A),
    tertiaryContainer = Color(0xFF251D3D),
    onTertiaryContainer = Color(0xFFE4D9FF),
    background = Ground,
    onBackground = Color(0xFFE6EBF5),
    surface = Ground,
    onSurface = Color(0xFFE6EBF5),
    surfaceVariant = Color(0xFF1E2330),
    onSurfaceVariant = Color(0xFF93A0B8),
    surfaceTint = ScoutBlue,
    inverseSurface = Color(0xFFE6EBF5),
    inverseOnSurface = Color(0xFF171B24),
    error = Color(0xFFF87171),
    onError = Color(0xFF2A0A0A),
    errorContainer = Color(0xFF3A1D1D),
    onErrorContainer = Color(0xFFFCA5A5),
    outline = Color(0xFF3A4358),
    outlineVariant = Color(0xFF2B3245),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFF262C3A),
    surfaceDim = Ground,
    surfaceContainerLowest = Color(0xFF0B0D12),
    surfaceContainerLow = Color(0xFF141821),
    surfaceContainer = Surface,
    surfaceContainerHigh = Color(0xFF1A1F29),
    surfaceContainerHighest = Color(0xFF1E2330),
)

internal val LightColors = lightColorScheme(
    primary = Color(0xFF2563EB),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFDCE7FF),
    onPrimaryContainer = Color(0xFF0B2A6B),
    inversePrimary = Color(0xFF8AB4FF),
    secondary = Color(0xFF4B5875),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFE1E6F0),
    onSecondaryContainer = Color(0xFF1E2638),
    tertiary = Color(0xFF6D4BC7),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFEDE5FF),
    onTertiaryContainer = Color(0xFF2B1A5E),
    background = Color(0xFFF6F8FC),
    onBackground = Color(0xFF111827),
    surface = Color(0xFFF6F8FC),
    onSurface = Color(0xFF111827),
    surfaceVariant = Color(0xFFE3E8F1),
    onSurfaceVariant = Color(0xFF4B5563),
    surfaceTint = Color(0xFF2563EB),
    inverseSurface = Color(0xFF1E2330),
    inverseOnSurface = Color(0xFFE6EBF5),
    error = Color(0xFFB91C1C),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFDE2E2),
    onErrorContainer = Color(0xFF7F1D1D),
    outline = Color(0xFF8A94A6),
    outlineVariant = Color(0xFFCBD2DE),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFFFFFFFF),
    surfaceDim = Color(0xFFDCE1EA),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFFFFFF),
    surfaceContainer = Color(0xFFEEF1F7),
    surfaceContainerHigh = Color(0xFFFFFFFF),
    surfaceContainerHighest = Color(0xFFFFFFFF),
)

/** A tinted background and the text colour that reads on it. */
@Immutable
data class Tint(val container: Color, val content: Color)

/**
 * Colours Material doesn't have a slot for: pipeline stages, match scores and swipe actions.
 * Read them with `JobScoutTheme.colors`.
 */
@Immutable
data class JobScoutColors(
    val scoreStrong: Color,
    val scoreMid: Color,
    val scoreWeak: Color,
    val stageNew: Tint,
    val stageShortlisted: Tint,
    val stageTailored: Tint,
    val stageApplied: Tint,
    val stageInterview: Tint,
    val stageClosed: Tint,
    // Swipe backgrounds carry white text and icons in both themes.
    val swipeForward: Color,
    val swipeProgress: Color,
    val swipeDismiss: Color,
    val swipeCaution: Color,
    val swipeNeutral: Color,
)

private val SwipeColors = arrayOf(
    Color(0xFF15803D), // forward: shortlist, applied
    Color(0xFF1D4ED8), // progress: queue tailor, interview
    Color(0xFFDC2626), // dismiss: skip, rejected
    Color(0xFFB45309), // caution: reset PDFs
    Color(0xFF64748B), // neutral: no reply
)

internal val DarkExtraColors = JobScoutColors(
    scoreStrong = Color(0xFF4ADE80),
    scoreMid = Color(0xFF8AB4FF),
    scoreWeak = Color(0xFF93A0B8),
    stageNew = Tint(Color(0xFF16233D), Color(0xFF8AB4FF)),
    stageShortlisted = Tint(Color(0xFF2A2113), Color(0xFFFBD38D)),
    stageTailored = Tint(Color(0xFF251D3D), Color(0xFFD8C6FF)),
    stageApplied = Tint(Color(0xFF0F2E2B), Color(0xFF99F6E4)),
    stageInterview = Tint(Color(0xFF12301E), Color(0xFFA7E8BE)),
    stageClosed = Tint(Color(0xFF1E2330), Color(0xFFAAB4C8)),
    swipeForward = SwipeColors[0],
    swipeProgress = SwipeColors[1],
    swipeDismiss = SwipeColors[2],
    swipeCaution = SwipeColors[3],
    swipeNeutral = SwipeColors[4],
)

internal val LightExtraColors = JobScoutColors(
    scoreStrong = Color(0xFF15803D),
    scoreMid = Color(0xFF1D4ED8),
    scoreWeak = Color(0xFF64748B),
    stageNew = Tint(Color(0xFFDCE7FF), Color(0xFF1E40AF)),
    stageShortlisted = Tint(Color(0xFFFEF3C7), Color(0xFF92400E)),
    stageTailored = Tint(Color(0xFFEDE5FF), Color(0xFF5B21B6)),
    stageApplied = Tint(Color(0xFFCCFBF1), Color(0xFF115E59)),
    stageInterview = Tint(Color(0xFFDCFCE7), Color(0xFF166534)),
    stageClosed = Tint(Color(0xFFE5E7EB), Color(0xFF374151)),
    swipeForward = SwipeColors[0],
    swipeProgress = SwipeColors[1],
    swipeDismiss = SwipeColors[2],
    swipeCaution = SwipeColors[3],
    swipeNeutral = SwipeColors[4],
)
