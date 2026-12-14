package dev.claudio.design

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/** Monospace workhorse for every piece of text. */
val SpaceMono = FontFamily(
    Font(R.font.space_mono_regular, FontWeight.Normal),
    Font(R.font.space_mono_bold, FontWeight.Bold),
)

/** Dot-matrix display face for numbers and headings. Variable font (wght 100–900, ROND 0–100). */
val Doto = FontFamily(
    Font(
        R.font.doto_variable,
        FontWeight.Normal,
        variationSettings = FontVariation.Settings(FontVariation.weight(500), FontVariation.Setting("ROND", 100f)),
    ),
    Font(
        R.font.doto_variable,
        FontWeight.Bold,
        variationSettings = FontVariation.Settings(FontVariation.weight(900), FontVariation.Setting("ROND", 100f)),
    ),
)

/** The handful of text styles the suite uses. Keep this list short. */
object TeType {
    /** Tiny uppercase panel marking, like the print on a TE device. */
    val label = TextStyle(fontFamily = SpaceMono, fontSize = 10.sp, letterSpacing = 1.5.sp, lineHeight = 12.sp)
    val body = TextStyle(fontFamily = SpaceMono, fontSize = 13.sp, lineHeight = 18.sp)
    val title = TextStyle(fontFamily = SpaceMono, fontWeight = FontWeight.Bold, fontSize = 14.sp, lineHeight = 18.sp)
    val input = TextStyle(fontFamily = SpaceMono, fontSize = 14.sp, lineHeight = 20.sp)
    val display = TextStyle(fontFamily = Doto, fontWeight = FontWeight.Bold, fontSize = 22.sp, lineHeight = 24.sp)
    val displayLarge = TextStyle(fontFamily = Doto, fontWeight = FontWeight.Bold, fontSize = 34.sp, lineHeight = 36.sp)
}
