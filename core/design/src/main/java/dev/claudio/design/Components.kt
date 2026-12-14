package dev.claudio.design

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp

/** Corner radius used across the suite: square-ish, like machined hardware. */
val TeShape = RoundedCornerShape(4.dp)

/** Tiny uppercase panel marking. */
@Composable
fun TeLabel(text: String, modifier: Modifier = Modifier, color: Color = TeColors.Dim, style: TextStyle = TeType.label) {
    Text(text = text.uppercase(), modifier = modifier, color = color, style = style, maxLines = 1)
}

/** Clickable without the Material ripple: TE hardware doesn't glow when pressed. */
fun Modifier.quietClickable(onClick: () -> Unit): Modifier =
    this.clickable(interactionSource = null, indication = null, onClick = onClick)

/** Outlined (or filled) rectangular button with an uppercase mono label. */
@Composable
fun TeButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    color: Color = TeColors.White,
    filled: Boolean = false,
) {
    Box(
        modifier = modifier
            .sizeIn(minHeight = 40.dp, minWidth = 40.dp)
            .then(if (filled) Modifier.background(color, TeShape) else Modifier)
            .border(1.dp, color, TeShape)
            .quietClickable(onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        TeLabel(text, color = if (filled) TeColors.Black else color)
    }
}
