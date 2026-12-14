package dev.claudio.explore.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.claudio.design.BackGlyph
import dev.claudio.design.FadersGlyph
import dev.claudio.design.SearchGlyph
import dev.claudio.design.TeColors
import dev.claudio.design.TeLabel
import dev.claudio.design.TeShape
import dev.claudio.design.TeType
import dev.claudio.design.quietClickable
import dev.claudio.explore.domain.Format
import dev.claudio.explore.domain.Place
import dev.claudio.explore.domain.Rel
import dev.claudio.explore.domain.Scope
import dev.claudio.explore.domain.Volume
import dev.claudio.explore.ops.Operations
import kotlinx.coroutines.delay

val BarHeight = 44.dp

@Composable
fun TopBar(
    query: String,
    onQuery: (String) -> Unit,
    onView: () -> Unit,
    onSettings: () -> Unit,
    viewIsLocal: Boolean,
) {
    Row(
        Modifier.fillMaxWidth().height(BarHeight),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SearchField(query, onQuery, Modifier.weight(1f))
        Box(
            Modifier.size(BarHeight).border(1.dp, if (viewIsLocal) TeColors.White else TeColors.Dim, TeShape).quietClickable(onView),
            contentAlignment = Alignment.Center,
        ) {
            LineGlyph(IconPaths.SORT, size = 18.dp)
        }
        Box(Modifier.size(BarHeight).quietClickable(onSettings), contentAlignment = Alignment.Center) { FadersGlyph() }
    }
}

@Composable
private fun SearchField(query: String, onQuery: (String) -> Unit, modifier: Modifier) {
    val focus = LocalFocusManager.current
    Row(
        modifier.fillMaxHeight().border(1.dp, if (query.isEmpty()) TeColors.Line else TeColors.Dim, TeShape).padding(start = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SearchGlyph(color = TeColors.Dim)
        Spacer(Modifier.width(10.dp))
        BasicTextField(
            value = query,
            onValueChange = onQuery,
            modifier = Modifier.weight(1f),
            singleLine = true,
            textStyle = TeType.input.copy(color = TeColors.White),
            cursorBrush = SolidColor(TeColors.White),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
            decorationBox = { inner ->
                Box(contentAlignment = Alignment.CenterStart) {
                    if (query.isEmpty()) TeLabel("search")
                    inner()
                }
            },
        )
        if (query.isNotEmpty()) {
            Box(Modifier.size(BarHeight).quietClickable { onQuery(""); focus.clearFocus() }, contentAlignment = Alignment.Center) {
                LineGlyph(IconPaths.K_CLOSE, color = TeColors.Dim, size = 14.dp)
            }
        } else {
            Spacer(Modifier.width(12.dp))
        }
    }
}

/** Where you are: a back key, the sides the folder is on, and tappable path segments. */
@Composable
fun Breadcrumb(place: Place, here: List<Volume>, driveLabel: String?, onBack: () -> Unit, onGo: (Place) -> Unit) {
    val sides = LocalSides.current
    Row(Modifier.fillMaxWidth().height(36.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(36.dp).quietClickable(onBack), contentAlignment = Alignment.Center) { BackGlyph(size = 16.dp) }
        here.forEach { SideMark(it.kind, sides, Modifier.padding(end = 3.dp)) }
        Spacer(Modifier.width(6.dp))
        val scroll = rememberScrollState()
        LaunchedEffect(place) { scroll.scrollTo(scroll.maxValue) }
        Row(Modifier.horizontalScroll(scroll), verticalAlignment = Alignment.CenterVertically) {
            val rootName = driveLabel ?: "all"
            Crumb(rootName, place.isRoot) { onGo(Place(place.scope)) }
            val segs = Rel.segments(place.rel)
            segs.forEachIndexed { i, s ->
                TeLabel("/", Modifier.padding(horizontal = 6.dp), color = TeColors.Faint)
                Crumb(s, i == segs.lastIndex) { onGo(Place(place.scope, segs.take(i + 1).joinToString("/"))) }
            }
        }
    }
}

@Composable
private fun Crumb(text: String, current: Boolean, onClick: () -> Unit) {
    TeLabel(text, Modifier.quietClickable(onClick).padding(vertical = 8.dp), color = if (current) TeColors.White else TeColors.Dim)
}

/** A toolbar key: a line glyph with its name printed under it, like a key on TE hardware. */
@Composable
fun Key(glyph: String, label: String, onClick: () -> Unit, modifier: Modifier = Modifier, color: Color = TeColors.White, lit: Boolean = false) {
    Column(
        modifier
            .height(52.dp)
            .widthIn(min = 44.dp)
            .then(if (lit) Modifier.background(TeColors.White, TeShape) else Modifier)
            .quietClickable(onClick)
            .padding(horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        LineGlyph(glyph, color = if (lit) TeColors.Black else color, size = 20.dp, width = 1.7f)
        Spacer(Modifier.height(5.dp))
        Text(
            label.uppercase(),
            style = TeType.label.copy(fontSize = 8.sp, letterSpacing = 1.sp),
            color = if (lit) TeColors.Black else color,
            maxLines = 1,
        )
    }
}

@Composable
fun BottomBar(
    selecting: Boolean,
    selected: Int,
    canPaste: Boolean,
    onSelect: () -> Unit,
    onUnselect: () -> Unit,
    onAll: () -> Unit,
    onCopy: () -> Unit,
    onMove: () -> Unit,
    onTrash: () -> Unit,
    onMore: () -> Unit,
    onNewFolder: () -> Unit,
    onNewFile: () -> Unit,
    onPaste: () -> Unit,
    onStats: () -> Unit,
    /** Away from the home screen: info about the open folder, in place of Stats. */
    onInfo: (() -> Unit)? = null,
    /** Only on the home screen: makes a new macro. */
    onMacro: (() -> Unit)? = null,
) {
    val corner: @Composable (Modifier) -> Unit = { m ->
        if (onInfo != null) Key(IconPaths.K_INFO, "info", onInfo, m) else Key(IconPaths.STATS, "stats", onStats, m)
    }
    Column(Modifier.fillMaxWidth().background(TeColors.Black)) {
        Spacer(Modifier.fillMaxWidth().height(1.dp).background(TeColors.Line))
        if (selected > 0) {
            // Eight slots share the width evenly, so every key has the same breathing room.
            Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                val cell = Modifier.weight(1f)
                Key(IconPaths.K_UNSELECT, "none", onUnselect, cell)
                Key(IconPaths.K_ALL, "all", onAll, cell)
                Key(IconPaths.K_COPY, "copy", onCopy, cell)
                Key(IconPaths.K_MOVE, "move", onMove, cell)
                Key(IconPaths.K_TRASH, "trash", onTrash, cell, color = TeColors.Signal)
                Key(IconPaths.MORE, "more", onMore, cell)
                // The count sits in the toolbar like a key: a dot-matrix figure over its label.
                Column(cell, horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("$selected", style = TeType.display, color = TeColors.White, maxLines = 1)
                    Spacer(Modifier.height(5.dp))
                    Text("PICKED", style = TeType.label.copy(fontSize = 8.sp, letterSpacing = 1.sp), color = TeColors.Dim, maxLines = 1)
                }
                corner(cell)
            }
        } else {
            Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                // Up to six keys: select, folder, file, paste, macro, stats/info.
                val cell = Modifier.width(64.dp)
                Key(IconPaths.K_SELECT, "select", onSelect, cell, lit = selecting)
                if (!selecting) {
                    Key(IconPaths.K_NEW_FOLDER, "folder", onNewFolder, cell)
                    Key(IconPaths.K_NEW_FILE, "file", onNewFile, cell)
                    if (canPaste) Key(IconPaths.K_PASTE, "paste", onPaste, cell)
                    if (onMacro != null) Key(K_MACRO, "macro", onMacro, cell)
                }
                Spacer(Modifier.weight(1f))
                corner(cell)
            }
        }
    }
}

/** The move batch: slides up from the bottom and stays while you browse. */
@Composable
fun MoveBar(count: Int, bytes: Long?, onHere: () -> Unit, onSwap: () -> Unit, onCancel: () -> Unit, onList: () -> Unit) {
    val sides = LocalSides.current
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 6.dp)
            .background(TeColors.Black, TeShape)
            .border(1.dp, TeColors.White, TeShape)
            .padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).quietClickable(onList)) {
            Row(verticalAlignment = Alignment.Bottom) {
                Text("$count", style = TeType.displayLarge, color = TeColors.White)
                Spacer(Modifier.width(8.dp))
                TeLabel(if (count == 1) "element move to…" else "elements move to…", Modifier.padding(bottom = 6.dp), color = TeColors.White)
            }
            TeLabel(bytes?.let(Format::size) ?: "measuring…")
        }
        Box(Modifier.size(44.dp).quietClickable(onCancel), contentAlignment = Alignment.Center) {
            LineGlyph(IconPaths.K_CLOSE, color = TeColors.Dim, size = 16.dp)
        }
        Box(Modifier.size(44.dp).border(1.dp, TeColors.Line, TeShape).quietClickable(onSwap), contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(22.dp)) {
                strokeGlyph("M4,8h14 M14,4l4,4l-4,4", sides.sd, 1.9f)
                strokeGlyph("M20,16h-14 M10,12l-4,4l4,4", sides.internal, 1.9f)
            }
        }
        Spacer(Modifier.width(6.dp))
        Box(
            Modifier.height(44.dp).background(TeColors.White, TeShape).quietClickable(onHere).padding(horizontal = 16.dp),
            contentAlignment = Alignment.Center,
        ) {
            TeLabel("here", color = TeColors.Black, style = TeType.title)
        }
    }
}

/** A running operation: a stepped bar that fills in blocks, the figures in dot-matrix, cancel. */
@Composable
fun ProgressPanel(r: Operations.Running, onCancel: () -> Unit) {
    val p = r.progress
    val fraction = when {
        p == null -> 0f
        p.bytesTotal > 0 -> p.bytesDone.toFloat() / p.bytesTotal
        p.itemsTotal > 0 -> p.itemsDone.toFloat() / p.itemsTotal
        else -> 0f
    }.coerceIn(0f, 1f)
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 6.dp)
            .background(TeColors.Black, TeShape)
            .border(1.dp, TeColors.Line, TeShape)
            .padding(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TeLabel(r.label, Modifier.weight(1f), color = TeColors.White)
            if (r.cancellable) TeLabel("cancel", Modifier.quietClickable(onCancel).padding(start = 12.dp, top = 6.dp, bottom = 6.dp), color = TeColors.Signal)
        }
        Spacer(Modifier.height(8.dp))
        SteppedBar(fraction, TeColors.White, Modifier.fillMaxWidth().height(10.dp))
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            Text("${(fraction * 100).toInt()}%", style = TeType.display, color = TeColors.White)
            Spacer(Modifier.width(10.dp))
            val detail = when {
                p == null -> "checking…"
                p.bytesTotal > 0 -> "${Format.size(p.bytesDone)} / ${Format.size(p.bytesTotal)}"
                else -> "${p.itemsDone} / ${p.itemsTotal}"
            }
            TeLabel(detail, Modifier.padding(bottom = 3.dp))
            Spacer(Modifier.weight(1f))
            Text(
                p?.current.orEmpty(),
                style = TeType.label,
                color = TeColors.Dim,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 160.dp).padding(bottom = 3.dp),
            )
        }
    }
}

/** A bar made of separate blocks, lit from the left. */
@Composable
fun SteppedBar(fraction: Float, color: Color, modifier: Modifier, blocks: Int = 40, gap: Dp = 2.dp) {
    Canvas(modifier) {
        val g = gap.toPx()
        val w = (size.width - g * (blocks - 1)) / blocks
        val lit = (fraction * blocks).toInt()
        for (i in 0 until blocks) {
            drawRect(
                if (i < lit) color else TeColors.Line,
                topLeft = Offset(i * (w + g), 0f),
                size = Size(w, size.height),
            )
        }
    }
}

/** A result: what happened, with UNDO when it can be undone. Goes away after a while. */
@Composable
fun NoticeBar(notice: dev.claudio.explore.ui.Notice, onUndo: () -> Unit, onDetails: () -> Unit, onDismiss: () -> Unit) {
    LaunchedEffect(notice) {
        // A whole macro can be put back from here: give it longer.
        delay(if ((notice.undoOp ?: 0) < 0) 30_000 else if (notice.error) 14_000 else 10_000)
        onDismiss()
    }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 6.dp)
            .background(TeColors.Black, TeShape)
            .border(1.dp, if (notice.error) TeColors.Signal else TeColors.Line, TeShape)
            .quietClickable { if (notice.issues.isNotEmpty()) onDetails() else onDismiss() }
            .padding(start = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            notice.text.uppercase(),
            style = TeType.label,
            color = TeColors.White,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(vertical = 14.dp),
        )
        if (notice.issues.isNotEmpty()) TeLabel("details", Modifier.padding(horizontal = 8.dp), color = TeColors.Dim)
        if (notice.undoOp != null) {
            Box(Modifier.height(44.dp).quietClickable(onUndo).padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
                TeLabel("undo", color = TeColors.Signal)
            }
        }
    }
}

fun driveLabel(scope: Scope, vols: List<Volume>): String? = when (scope) {
    Scope.Merged -> null
    is Scope.Drive -> vols.firstOrNull { it.id == scope.volumeId }?.label ?: "drive"
}
