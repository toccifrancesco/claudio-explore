package dev.claudio.design

import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp

/** Monochrome OLED palette shared by every app of the suite. */
object TeColors {
    val Black = Color(0xFF000000)
    val White = Color(0xFFFFFFFF)
    /** Secondary text, inactive outlines. */
    val Dim = Color(0xFF8A8A8A)
    /** Very low-contrast text: days outside the month, hints. */
    val Faint = Color(0xFF3C3C3C)
    /** Hairlines and dividers. */
    val Line = Color(0xFF242424)
    /** The grey veil laid over finished things. */
    val Done = Color(0xFF6E6E6E)
    /** Teenage-Engineering-ish orange, used sparingly (warnings, destructive actions). */
    val Signal = Color(0xFFFF4F00)
    /** Red, for "look at this" markers. */
    val Alert = Color(0xFFFF2E2E)
    /** Green, for "all done" (a cleared day). */
    val Clear = Color(0xFF2EE66B)
    /** Pomodoro work phase. */
    val Grind = Color(0xFFFF2E2E)
    /** Pomodoro break phase. */
    val Rest = Color(0xFF00B4FF)
}

/** How strongly the grey veil covers a finished or unused thing: its color still shows through. */
const val DoneVeil = 0.72f

/** [color] under the grey veil, as a solid color (for dashes, dots and bars). */
fun doneColor(color: Color): Color = lerp(color, TeColors.Done, DoneVeil)

private val scheme = darkColorScheme(
    primary = TeColors.White,
    onPrimary = TeColors.Black,
    secondary = TeColors.Dim,
    onSecondary = TeColors.Black,
    background = TeColors.Black,
    onBackground = TeColors.White,
    surface = TeColors.Black,
    onSurface = TeColors.White,
    surfaceVariant = TeColors.Black,
    onSurfaceVariant = TeColors.Dim,
    surfaceContainer = TeColors.Black,
    surfaceContainerHigh = TeColors.Black,
    surfaceContainerHighest = TeColors.Black,
    surfaceContainerLow = TeColors.Black,
    surfaceContainerLowest = TeColors.Black,
    outline = TeColors.Dim,
    outlineVariant = TeColors.Line,
    error = TeColors.Signal,
    onError = TeColors.Black,
)

private val typography = Typography(
    bodyLarge = TeType.input,
    bodyMedium = TeType.body,
    bodySmall = TeType.body,
    labelLarge = TeType.label,
    labelMedium = TeType.label,
    labelSmall = TeType.label,
    titleMedium = TeType.title,
    titleSmall = TeType.title,
)

@Composable
fun ClaudioTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = scheme, typography = typography) {
        CompositionLocalProvider(
            LocalTextSelectionColors provides TextSelectionColors(
                handleColor = TeColors.White,
                backgroundColor = TeColors.White.copy(alpha = 0.3f),
            ),
            content = content,
        )
    }
}
