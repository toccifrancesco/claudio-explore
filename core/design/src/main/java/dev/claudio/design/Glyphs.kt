package dev.claudio.design

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/*
 * Line glyphs drawn on a Canvas, so the suite needs no icon font and every glyph
 * shares the same 1.5dp stroke.
 */

private val StrokeWidth = 1.5.dp

/** Three faders at different heights: the "settings" mark. */
@Composable
fun FadersGlyph(modifier: Modifier = Modifier, color: Color = TeColors.White, size: Dp = 20.dp) {
    Canvas(modifier.size(size)) {
        val s = StrokeWidth.toPx()
        val knob = this.size.width * 0.14f
        val xs = listOf(0.2f, 0.5f, 0.8f)
        val ys = listOf(0.35f, 0.7f, 0.5f)
        xs.forEachIndexed { i, fx ->
            val x = this.size.width * fx
            drawLine(color, Offset(x, 0f), Offset(x, this.size.height), s, StrokeCap.Round)
            drawRect(
                color,
                topLeft = Offset(x - knob, this.size.height * ys[i] - knob * 0.6f),
                size = Size(knob * 2, knob * 1.2f),
            )
        }
    }
}

/** Magnifier. */
@Composable
fun SearchGlyph(modifier: Modifier = Modifier, color: Color = TeColors.White, size: Dp = 16.dp) {
    Canvas(modifier.size(size)) {
        val s = StrokeWidth.toPx()
        val r = this.size.width * 0.32f
        val c = Offset(this.size.width * 0.42f, this.size.height * 0.42f)
        drawCircle(color, r, c, style = Stroke(s))
        drawLine(
            color,
            Offset(c.x + r * 0.72f, c.y + r * 0.72f),
            Offset(this.size.width * 0.95f, this.size.height * 0.95f),
            s,
            StrokeCap.Round,
        )
    }
}

/** Bin with a lid. */
@Composable
fun TrashGlyph(modifier: Modifier = Modifier, color: Color = TeColors.White, size: Dp = 24.dp) {
    Canvas(modifier.size(size)) {
        val s = StrokeWidth.toPx()
        val w = this.size.width
        val h = this.size.height
        drawLine(color, Offset(w * 0.12f, h * 0.22f), Offset(w * 0.88f, h * 0.22f), s, StrokeCap.Round)
        drawLine(color, Offset(w * 0.38f, h * 0.08f), Offset(w * 0.62f, h * 0.08f), s, StrokeCap.Round)
        drawRect(color, Offset(w * 0.22f, h * 0.22f), Size(w * 0.56f, h * 0.7f), style = Stroke(s))
        listOf(0.4f, 0.6f).forEach { fx ->
            drawLine(color, Offset(w * fx, h * 0.36f), Offset(w * fx, h * 0.78f), s, StrokeCap.Round)
        }
    }
}

/** Plus sign. */
@Composable
fun PlusGlyph(modifier: Modifier = Modifier, color: Color = TeColors.White, size: Dp = 16.dp) {
    Canvas(modifier.size(size)) {
        val s = StrokeWidth.toPx()
        val w = this.size.width
        val h = this.size.height
        drawLine(color, Offset(w / 2, 0f), Offset(w / 2, h), s, StrokeCap.Round)
        drawLine(color, Offset(0f, h / 2), Offset(w, h / 2), s, StrokeCap.Round)
    }
}

/** Check mark: "all done". */
@Composable
fun CheckGlyph(modifier: Modifier = Modifier, color: Color = TeColors.Clear, size: Dp = 16.dp) {
    Canvas(modifier.size(size)) {
        val s = StrokeWidth.toPx()
        val w = this.size.width
        val h = this.size.height
        drawLine(color, Offset(w * 0.1f, h * 0.55f), Offset(w * 0.38f, h * 0.82f), s, StrokeCap.Round)
        drawLine(color, Offset(w * 0.38f, h * 0.82f), Offset(w * 0.9f, h * 0.2f), s, StrokeCap.Round)
    }
}

/** Eight-toothed gear: "settings". */
@Composable
fun GearGlyph(modifier: Modifier = Modifier, color: Color = TeColors.White, size: Dp = 16.dp) {
    Canvas(modifier.size(size)) {
        val s = StrokeWidth.toPx()
        val w = this.size.width
        val c = Offset(w / 2, this.size.height / 2)
        drawCircle(color, radius = w * 0.3f, center = c, style = Stroke(s))
        drawCircle(color, radius = w * 0.1f, center = c, style = Stroke(s))
        repeat(8) { i ->
            val a = Math.toRadians(i * 45.0)
            val dir = Offset(kotlin.math.cos(a).toFloat(), kotlin.math.sin(a).toFloat())
            drawLine(color, c + dir * (w * 0.3f), c + dir * (w * 0.48f), w * 0.14f, StrokeCap.Butt)
        }
    }
}

/** Two upright bars. */
@Composable
fun PauseGlyph(modifier: Modifier = Modifier, color: Color = TeColors.White, size: Dp = 16.dp) {
    Canvas(modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val bar = w * 0.26f
        drawRect(color, Offset(w * 0.18f, h * 0.12f), Size(bar, h * 0.76f))
        drawRect(color, Offset(w * 0.82f - bar, h * 0.12f), Size(bar, h * 0.76f))
    }
}

/** Right-pointing solid triangle. */
@Composable
fun PlayGlyph(modifier: Modifier = Modifier, color: Color = TeColors.White, size: Dp = 16.dp) {
    Canvas(modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val path = Path().apply {
            moveTo(w * 0.22f, h * 0.12f)
            lineTo(w * 0.88f, h * 0.5f)
            lineTo(w * 0.22f, h * 0.88f)
            close()
        }
        drawPath(path, color)
    }
}

/** Left-pointing chevron (back). */
@Composable
fun BackGlyph(modifier: Modifier = Modifier, color: Color = TeColors.White, size: Dp = 18.dp) {
    Canvas(modifier.size(size)) {
        val s = StrokeWidth.toPx()
        val w = this.size.width
        val h = this.size.height
        drawLine(color, Offset(w * 0.65f, h * 0.15f), Offset(w * 0.3f, h * 0.5f), s, StrokeCap.Round)
        drawLine(color, Offset(w * 0.3f, h * 0.5f), Offset(w * 0.65f, h * 0.85f), s, StrokeCap.Round)
    }
}
