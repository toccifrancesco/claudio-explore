package dev.claudio.explore.ui

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import dev.claudio.design.TeColors
import dev.claudio.design.TeShape
import dev.claudio.design.TeType
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Where a lazy list or grid is, in pixels. Lines (list items, or grid rows) can have very
 * different heights (the home page mixes a tall block of pins with short rows), so counting
 * items makes the bar jump: each line's height is remembered once seen, and lines not seen
 * yet count as the typical height of those that were.
 */
class Extent {
    private val sizes = HashMap<Int, Int>()
    private var lines = 0

    fun reset(lines: Int) {
        if (lines == this.lines) return
        this.lines = lines
        sizes.clear()
        typical = -1f
    }

    private var typical = -1f

    fun record(line: Int, size: Int) {
        val old = sizes.put(line, size)
        if (old != size) typical = -1f
    }

    /**
     * The height of a line not seen yet: the median of those seen, so one tall block (the
     * home page's pins) doesn't make every unseen row look tall.
     */
    private fun avg(): Float {
        if (typical < 0) typical = if (sizes.isEmpty()) 1f else sizes.values.sorted()[sizes.size / 2].toFloat()
        return typical
    }

    /** Pixels before [line]. */
    fun before(line: Int): Float {
        val a = avg()
        var px = 0f
        for (i in 0 until line.coerceAtMost(lines)) px += sizes[i]?.toFloat() ?: a
        return px
    }

    fun total(): Float = before(lines)

    /** The line holding [px], and how far into it. */
    fun at(px: Float): Pair<Int, Int> {
        val a = avg()
        var acc = 0f
        for (i in 0 until lines) {
            val h = sizes[i]?.toFloat() ?: a
            if (acc + h > px) return i to (px - acc).roundToInt()
            acc += h
        }
        return (lines - 1).coerceAtLeast(0) to 0
    }
}

/** What the scroller needs from a lazy list or grid. */
class ScrollTrack(
    /** Items in the list: a new list (another folder) decides afresh whether it's long. */
    val count: () -> Int,
    /** How far down, 0..1. */
    val fraction: () -> Float,
    /** Content height over viewport height. */
    val ratio: () -> Float,
    val firstKey: () -> Any?,
    val scrolling: () -> Boolean,
    val jumpTo: suspend (Float) -> Unit,
)

fun LazyListState.track(): ScrollTrack {
    val e = Extent()
    fun measure(): Pair<Float, Float> {
        val info = layoutInfo
        e.reset(info.totalItemsCount)
        info.visibleItemsInfo.forEach { e.record(it.index, it.size + info.mainAxisItemSpacing) }
        val viewport = (info.viewportEndOffset - info.viewportStartOffset).toFloat()
        val content = e.total() + info.beforeContentPadding + info.afterContentPadding
        val first = info.visibleItemsInfo.firstOrNull() ?: return 0f to 1f
        val scrolled = e.before(first.index) - (first.offset - info.viewportStartOffset).coerceAtMost(0)
        val range = (content - viewport).coerceAtLeast(1f)
        return (scrolled / range).coerceIn(0f, 1f) to content / viewport.coerceAtLeast(1f)
    }
    return ScrollTrack(
        count = { layoutInfo.totalItemsCount },
        fraction = { measure().first },
        ratio = { measure().second },
        firstKey = { layoutInfo.visibleItemsInfo.firstOrNull()?.key },
        scrolling = { isScrollInProgress },
        jumpTo = { f ->
            val info = layoutInfo
            val viewport = (info.viewportEndOffset - info.viewportStartOffset).toFloat()
            val range = (e.total() + info.beforeContentPadding + info.afterContentPadding - viewport).coerceAtLeast(0f)
            val (line, into) = e.at(f * range)
            scrollToItem(line, into)
        },
    )
}

/** A grid scrolls by rows: rows are the lines, and a row's first item is where to jump. */
fun LazyGridState.track(): ScrollTrack {
    val e = Extent()
    val rowStart = HashMap<Int, Int>()
    var perRow = 1f
    var lastRow = 0
    var lastIndex = 0
    fun measure(): Pair<Float, Float> {
        val info = layoutInfo
        val items = info.visibleItemsInfo
        if (items.isEmpty()) return 0f to 1f
        items.forEach { if (it.index < (rowStart[it.row] ?: Int.MAX_VALUE)) rowStart[it.row] = it.index }
        val rows = items.groupBy { it.row }
        // Items per row from full rows on screen (headers span a whole row and would skew it).
        perRow = rows.values.maxOf { it.size }.toFloat()
        lastRow = items.maxOf { it.row }
        lastIndex = items.maxOf { it.index }
        val totalRows = lastRow + 1 + ((info.totalItemsCount - 1 - lastIndex) / perRow).toInt().coerceAtLeast(0) +
            if ((info.totalItemsCount - 1 - lastIndex) % perRow.toInt().coerceAtLeast(1) != 0) 1 else 0
        e.reset(totalRows.coerceAtLeast(1))
        rows.forEach { (row, its) -> e.record(row, its.maxOf { it.size.height } + info.mainAxisItemSpacing) }
        val viewport = (info.viewportEndOffset - info.viewportStartOffset).toFloat()
        val content = e.total() + info.beforeContentPadding + info.afterContentPadding
        val first = items.minBy { it.index }
        val scrolled = e.before(first.row) - (first.offset.y - info.viewportStartOffset).coerceAtMost(0)
        val range = (content - viewport).coerceAtLeast(1f)
        return (scrolled / range).coerceIn(0f, 1f) to content / viewport.coerceAtLeast(1f)
    }
    return ScrollTrack(
        count = { layoutInfo.totalItemsCount },
        fraction = { measure().first },
        ratio = { measure().second },
        firstKey = { layoutInfo.visibleItemsInfo.firstOrNull()?.key },
        scrolling = { isScrollInProgress },
        jumpTo = { f ->
            val info = layoutInfo
            val viewport = (info.viewportEndOffset - info.viewportStartOffset).toFloat()
            val range = (e.total() + info.beforeContentPadding + info.afterContentPadding - viewport).coerceAtLeast(0f)
            val (row, into) = e.at(f * range)
            val index = rowStart[row] ?: (lastIndex + ((row - lastRow) * perRow).roundToInt())
            scrollToItem(index.coerceIn(0, (info.totalItemsCount - 1).coerceAtLeast(0)), into)
        },
    )
}

/**
 * A fast scroller on the right edge, like a fader on a TE mixer: a hairline track and a
 * block you drag. Only long lists get one. It glows while the list moves; while dragged, a
 * dot-matrix tag beside it says where you are ([label] of the first row on screen).
 * Only the block takes touches, so the rows underneath stay tappable.
 */
@Composable
fun FastScroller(t: ScrollTrack, label: (Any?) -> String?, modifier: Modifier = Modifier) {
    // Long = at least half a screen more to scroll. Once long, it stays: the estimate of the
    // content height moves as rows get measured, and the bar shouldn't come and go.
    val ratio by remember(t) { derivedStateOf { t.ratio() } }
    val count by remember(t) { derivedStateOf { t.count() } }
    var long by remember(t, count) { mutableStateOf(false) }
    if (!long && ratio >= 1.5f) long = true
    if (!long) return
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    var dragging by remember { mutableStateOf(false) }
    var dragAt by remember { mutableFloatStateOf(0f) }
    var lit by remember { mutableStateOf(false) }
    val scrolling by remember(t) { derivedStateOf { t.scrolling() } }
    LaunchedEffect(scrolling, dragging) {
        if (scrolling || dragging) lit = true
        else { delay(900); lit = false }
    }
    val density = LocalDensity.current
    val thumbH = with(density) { 40.dp.toPx() }
    BoxWithConstraints(modifier.fillMaxHeight().width(30.dp)) {
        val trackH = constraints.maxHeight.toFloat()
        val travel = (trackH - thumbH).coerceAtLeast(1f)
        val fraction by remember(t) { derivedStateOf { t.fraction() } }
        val f = if (dragging) dragAt else fraction
        val top = f * travel
        Canvas(Modifier.fillMaxHeight().width(30.dp)) {
            val x = size.width - 3.dp.toPx()
            drawRect(TeColors.Line, Offset(x, 0f), Size(1.dp.toPx(), size.height))
            val w = if (lit) 5.dp.toPx() else 3.dp.toPx()
            drawRect(if (lit) TeColors.White else TeColors.Dim, Offset(x + 0.5.dp.toPx() - w / 2, top), Size(w, thumbH))
        }
        // The touch target: wider than the block, only where the block is.
        Box(
            Modifier
                .offset { IntOffset(0, top.roundToInt() - with(density) { 10.dp.roundToPx() }) }
                .size(30.dp, with(density) { (thumbH.toDp() + 20.dp) })
                // The block sits on the screen edge: keep the back gesture off it.
                .systemGestureExclusion()
                .pointerInput(t) {
                    var last = -1f
                    detectVerticalDragGestures(
                        onDragStart = {
                            dragging = true
                            dragAt = fraction
                            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        },
                        onDragEnd = { dragging = false },
                        onDragCancel = { dragging = false },
                    ) { change, dy ->
                        change.consume()
                        dragAt = (dragAt + dy / travel).coerceIn(0f, 1f)
                        if (dragAt != last) {
                            last = dragAt
                            val at = dragAt
                            scope.launch { t.jumpTo(at) }
                        }
                    }
                },
        )
        if (dragging) {
            val text = label(t.firstKey())
            if (!text.isNullOrBlank()) {
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .offset { IntOffset(-with(density) { 40.dp.roundToPx() }, (top + thumbH / 2).roundToInt() - with(density) { 22.dp.roundToPx() }) }
                        .height(44.dp)
                        .widthIn(min = 44.dp)
                        .background(TeColors.Black, TeShape)
                        .border(1.dp, TeColors.White, TeShape)
                        .padding(horizontal = 10.dp),
                    contentAlignment = Alignment.Center,
                ) { Text(text, style = TeType.display, color = TeColors.White, maxLines = 1) }
            }
        }
    }
}
