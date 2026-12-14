package dev.claudio.explore.ui

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import dev.claudio.explore.data.ExploreSettings
import dev.claudio.explore.domain.VolumeKind

/** The side colors: internal blue and SD magenta by default; USB drives are white. */
@Immutable
data class SidePalette(val internal: Color, val sd: Color, val usb: Color = Color(0xFFE6E6E6)) {
    fun of(kind: VolumeKind) = when (kind) {
        VolumeKind.INTERNAL -> internal
        VolumeKind.SD -> sd
        VolumeKind.USB -> usb
    }

    /** Folder colors, internal first. */
    fun colorsOf(kinds: Set<VolumeKind>): List<Color> =
        VolumeKind.entries.filter { it in kinds }.map(::of).ifEmpty { listOf(usb) }

    companion object {
        fun from(s: ExploreSettings) = SidePalette(Color(s.internalColor), Color(s.sdColor))
    }
}

val LocalSides = staticCompositionLocalOf { SidePalette.from(ExploreSettings()) }

/** Colors offered in settings, besides free hex input (same set as Quests). */
val PresetColors: List<Long> = listOf(
    0xFF2E6BFF, 0xFF00B4FF, 0xFF00D26A, 0xFFFFD400, 0xFFFF4F00, 0xFFFF2E2E, 0xFFFF2BD6, 0xFF8A5CFF,
)
