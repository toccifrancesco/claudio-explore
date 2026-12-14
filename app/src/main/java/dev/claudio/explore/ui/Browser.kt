package dev.claudio.explore.ui

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import dev.claudio.design.TeColors
import dev.claudio.design.TeLabel
import dev.claudio.design.TeShape
import dev.claudio.design.TeType
import dev.claudio.design.quietClickable
import dev.claudio.explore.data.ExploreSettings
import dev.claudio.explore.data.PinEntity
import dev.claudio.explore.domain.FileKind
import dev.claudio.explore.domain.Format
import dev.claudio.explore.domain.Item
import dev.claudio.explore.domain.Names
import dev.claudio.explore.domain.Rel
import dev.claudio.explore.domain.ViewOptions
import dev.claudio.explore.domain.Volume
import dev.claudio.explore.domain.VolumeKind
import dev.claudio.explore.fs.FolderSizes
import dev.claudio.explore.fs.Lister
import androidx.compose.runtime.collectAsState
import dev.claudio.explore.fs.spaceOf
import dev.claudio.explore.ops.OpRecord
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the browser shows above the folder's rows (only at the top of the tree). */
data class Header(
    val interrupted: List<OpRecord>,
    val drives: List<Volume>,
    val pins: List<PinEntity>,
    /** The sides each pinned folder exists on. */
    /** Where each pinned folder exists: one copy per side. */
    val pinSides: Map<PinEntity, List<dev.claudio.explore.domain.Copy>>,
    val settings: ExploreSettings,
    val trashCount: Int,
)

class RowActions(
    val onOpen: (Item) -> Unit,
    val onToggle: (Item) -> Unit,
    val onSelection: (Set<String>) -> Unit,
)

@Composable
fun FolderView(
    rows: List<Item>,
    deeper: List<Item>?,
    deeperLabel: String?,
    options: ViewOptions,
    selection: Set<String>,
    selecting: Boolean,
    gridColumns: Int,
    header: (@Composable () -> Unit)?,
    actions: RowActions,
    thumbnails: Thumbnails,
    modifier: Modifier = Modifier,
    rowSubtitle: ((Item) -> String?)? = null,
    /** Search: files whose text holds the query, under their own label. */
    inside: List<Item>? = null,
    insideLabel: String? = null,
) {
    val keys = remember(rows, deeper, inside) { rows.map { it.key } + deeper.orEmpty().map { it.key } + inside.orEmpty().map { it.key } }
    val selectionNow by rememberUpdatedState(selection)
    val view = LocalView.current
    val tap = { item: Item -> if (selecting || selection.isNotEmpty()) actions.onToggle(item) else actions.onOpen(item) }
    // While searching ([deeper] set), the empty state only shows when nothing matched anywhere.
    val empty = rows.isEmpty() && deeper.isNullOrEmpty() && inside.isNullOrEmpty()
    val emptyLabel = if (deeper != null) "no matches" else "empty folder"
    val byKey = remember(rows, deeper, inside) { (rows + deeper.orEmpty() + inside.orEmpty()).associateBy { it.key } }
    val tag = { key: Any? -> (byKey[key as? String])?.let { scrollTag(it, options) } }

    if (options.grid) {
        val state = rememberLazyGridState()
        val select = dragSelect(keys, { o -> gridKeyAt(state, o) }, { d -> state.scrollBy(d) }, selectionNow, actions.onSelection) {
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
        Box(modifier.fillMaxSize()) {
        LazyVerticalGrid(
            columns = GridCells.Fixed(gridColumns.coerceIn(2, 5)),
            state = state,
            modifier = Modifier.fillMaxSize().then(select),
            // Room under the last row for the bottom bar: padding, not an item, so the scroll bar knows it.
            contentPadding = PaddingValues(bottom = 120.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (header != null) item(key = "h:header", span = { GridItemSpan(maxLineSpan) }) { header() }
            if (empty) item(key = "h:empty", span = { GridItemSpan(maxLineSpan) }) { EmptyFolder(emptyLabel) }
            items(rows, key = { it.key }) { item ->
                ItemTile(item, item.key in selection, options, thumbnails) { tap(item) }
            }
            if (deeper != null) {
                item(key = "h:deeper", span = { GridItemSpan(maxLineSpan) }) { DeeperLabel(deeperLabel) }
                items(deeper, key = { it.key }) { item -> ItemTile(item, item.key in selection, options, thumbnails) { tap(item) } }
            }
            if (insideLabel != null) {
                item(key = "h:inside", span = { GridItemSpan(maxLineSpan) }) { DeeperLabel(insideLabel) }
                items(inside.orEmpty(), key = { "i:" + it.key }) { item -> ItemTile(item, item.key in selection, options, thumbnails) { tap(item) } }
            }
        }
        FastScroller(remember(state) { state.track() }, tag, Modifier.align(Alignment.TopEnd).offset(x = 10.dp).padding(bottom = 64.dp))
        }
    } else {
        val state = rememberLazyListState()
        val select = dragSelect(keys, { o -> listKeyAt(state, o) }, { d -> state.scrollBy(d) }, selectionNow, actions.onSelection) {
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
        Box(modifier.fillMaxSize()) {
        LazyColumn(state = state, modifier = Modifier.fillMaxSize().then(select), contentPadding = PaddingValues(bottom = 120.dp)) {
            if (header != null) item(key = "h:header") { header() }
            if (empty) item(key = "h:empty") { EmptyFolder(emptyLabel) }
            items(rows, key = { it.key }) { item ->
                ItemRow(item, item.key in selection, options, thumbnails, rowSubtitle?.invoke(item)) { tap(item) }
            }
            if (deeper != null) {
                item(key = "h:deeper") { DeeperLabel(deeperLabel) }
                items(deeper, key = { it.key }) { item ->
                    ItemRow(item, item.key in selection, options, thumbnails, rowSubtitle?.invoke(item)) { tap(item) }
                }
            }
            if (insideLabel != null) {
                item(key = "h:inside") { DeeperLabel(insideLabel) }
                items(inside.orEmpty(), key = { "i:" + it.key }) { item ->
                    ItemRow(item, item.key in selection, options, thumbnails, rowSubtitle?.invoke(item)) { tap(item) }
                }
            }
        }
        FastScroller(remember(state) { state.track() }, tag, Modifier.align(Alignment.TopEnd).offset(x = 10.dp).padding(bottom = 64.dp))
        }
    }
}

/** Where a fast scroll has got to, in the terms of the sort: a letter, a type, a month, a size. */
private fun scrollTag(item: Item, options: ViewOptions): String = when (options.sort) {
    dev.claudio.explore.domain.SortKey.NAME -> item.name.trimStart('.', '_', ' ').firstOrNull()?.uppercaseChar()?.toString() ?: "#"
    dev.claudio.explore.domain.SortKey.EXTENSION -> if (item.isDir) "DIR" else item.extension.uppercase().ifEmpty { "—" }
    dev.claudio.explore.domain.SortKey.SIZE -> if (item.isDir) "DIR" else Format.size(item.size)
    dev.claudio.explore.domain.SortKey.MODIFIED -> Format.date(item.modified)
    dev.claudio.explore.domain.SortKey.CREATED -> Format.date(item.created ?: item.modified)
}

private fun listKeyAt(state: LazyListState, o: Offset): String? =
    state.layoutInfo.visibleItemsInfo.firstOrNull { o.y >= it.offset && o.y < it.offset + it.size }?.key as? String

private fun gridKeyAt(state: LazyGridState, o: Offset): String? =
    state.layoutInfo.visibleItemsInfo.firstOrNull {
        o.x >= it.offset.x && o.x < it.offset.x + it.size.width && o.y >= it.offset.y && o.y < it.offset.y + it.size.height
    }?.key as? String

/**
 * Hold an item to select it, then drag over others to select the whole range. Near the top
 * or bottom edge the list scrolls on its own, faster the closer you get.
 */
@Composable
private fun dragSelect(
    keys: List<String>,
    keyAt: (Offset) -> String?,
    scrollBy: suspend (Float) -> Float,
    selection: Set<String>,
    onSelection: (Set<String>) -> Unit,
    tick: () -> Unit,
): Modifier {
    val scope = rememberCoroutineScope()
    val keysNow by rememberUpdatedState(keys)
    val selNow by rememberUpdatedState(selection)
    val edge = with(LocalDensity.current) { 72.dp.toPx() }
    val maxSpeed = with(LocalDensity.current) { 18.dp.toPx() }
    return Modifier.pointerInput(Unit) {
        var anchor = -1
        var last = -1
        var base = emptySet<String>()
        var pointer = Offset.Zero
        var dragging = false
        fun update() {
            val k = keyAt(pointer) ?: return
            val idx = keysNow.indexOf(k)
            if (idx < 0 || anchor < 0 || idx == last) return
            last = idx
            val range = keysNow.subList(minOf(anchor, idx), maxOf(anchor, idx) + 1)
            onSelection(base + range)
            tick()
        }
        // Watched in the Initial pass: rows' own tap handling would otherwise swallow the hold.
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val released = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                while (true) {
                    val e = awaitPointerEvent(PointerEventPass.Initial)
                    val c = e.changes.firstOrNull { it.id == down.id } ?: return@withTimeoutOrNull true
                    if (!c.pressed || c.isConsumed) return@withTimeoutOrNull true
                    if ((c.position - down.position).getDistance() > viewConfiguration.touchSlop) return@withTimeoutOrNull true
                }
                @Suppress("UNREACHABLE_CODE") true
            }
            if (released != null) return@awaitEachGesture // a tap or a scroll: not ours
            val k = keyAt(down.position)
            val idx = k?.let { keysNow.indexOf(it) } ?: -1
            if (idx < 0) return@awaitEachGesture
            anchor = idx
            last = idx
            base = selNow
            pointer = down.position
            onSelection(base + k!!)
            tick()
            dragging = true
            val auto = scope.launch {
                while (dragging && isActive) {
                    val y = pointer.y
                    val speed = when {
                        y < edge -> -maxSpeed * ((edge - y) / edge).coerceIn(0f, 1f)
                        y > size.height - edge -> maxSpeed * ((y - (size.height - edge)) / edge).coerceIn(0f, 1f)
                        else -> 0f
                    }
                    if (speed != 0f) {
                        scrollBy(speed)
                        update()
                    }
                    delay(16)
                }
            }
            try {
                while (true) {
                    val e = awaitPointerEvent(PointerEventPass.Initial)
                    val c = e.changes.firstOrNull { it.id == down.id } ?: break
                    c.consume()
                    if (!c.pressed) break
                    if (c.position != pointer) {
                        pointer = c.position
                        update()
                    }
                }
            } finally {
                dragging = false
                anchor = -1
                auto.cancel()
            }
        }
    }
}

@Composable
private fun EmptyFolder(label: String) {
    Box(Modifier.fillMaxWidth().padding(vertical = 64.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("0", style = TeType.displayLarge, color = TeColors.Faint)
            Spacer(Modifier.height(6.dp))
            TeLabel(label, color = TeColors.Faint)
        }
    }
}

@Composable
private fun DeeperLabel(text: String?) {
    Column(Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 6.dp)) {
        TeLabel(text ?: "in subfolders")
        Spacer(Modifier.height(4.dp))
        Spacer(Modifier.fillMaxWidth().height(1.dp).background(TeColors.Line))
    }
}

/** What each copy of a folder holds (null until measured); measured again after changes. */
@Composable
fun folderTotals(item: Item): List<FolderSizes.Total?> {
    val sizes = LocalSizes.current
    val tick by sizes.updates.collectAsState()
    val generation by sizes.generation.collectAsState()
    LaunchedEffect(item.key, generation) {
        item.copies.forEach { c -> launch { runCatching { sizes.measure(c.path) } } }
    }
    return remember(item.key, tick) { item.copies.map { sizes.cached(it.path) } }
}

/** The internal side's share of a two-sided folder, by bytes; null while unknown or empty. */
fun internalShare(item: Item, totals: List<FolderSizes.Total?>): Float? {
    if (item.copies.size < 2 || totals.any { it == null }) return null
    val all = totals.sumOf { it!!.bytes }
    if (all <= 0) return null
    val internal = item.copies.indices.filter { item.copies[it].volume.kind == VolumeKind.INTERNAL }.sumOf { totals[it]!!.bytes }
    return internal.toFloat() / all
}

@Composable
fun ItemIcon(item: Item, thumbnails: Thumbnails, size: androidx.compose.ui.unit.Dp) {
    val sides = LocalSides.current
    if (item.isDir) {
        val copy = item.copies.first()
        val rel = copy.volume.relOf(copy.path) ?: ""
        val split = if (item.copies.size > 1) internalShare(item, folderTotals(item)) else null
        FolderIcon(item.kinds, sides, if (copy.volume.kind == VolumeKind.USB) null else specialOf(rel), size = size, split = split)
        return
    }
    val kind = FileKind.of(item.name)
    val copy = item.copies.single()
    if (kind.hasThumbnail) {
        val bmp by produceState<ImageBitmap?>(thumbnails.cached(copy.path, copy.size, copy.modified), copy.path, copy.modified) {
            if (value == null) value = thumbnails.load(copy.path, copy.size, copy.modified, kind)
        }
        val b = bmp
        if (b != null) {
            Box(Modifier.size(size)) {
                Image(b, null, Modifier.fillMaxSize().clip(TeShape), contentScale = ContentScale.Crop)
                if (kind == FileKind.VIDEO) {
                    // A small play key in the corner tells videos from photos.
                    Box(
                        Modifier.align(Alignment.BottomStart).padding(2.dp).size(size * 0.36f).background(kindColor(kind), TeShape),
                        contentAlignment = Alignment.Center,
                    ) { androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) { drawGlyph("M8,6v12l10,-6z", TeColors.Black) } }
                }
            }
            return
        }
    }
    FileIcon(kind, size = size)
}

@Composable
private fun ItemRow(item: Item, selected: Boolean, options: ViewOptions, thumbnails: Thumbnails, subtitle: String?, onClick: () -> Unit) {
    val sides = LocalSides.current
    Row(
        Modifier
            .fillMaxWidth()
            .height(60.dp)
            .background(if (selected) SelectedFill else TeColors.Black)
            .clickable(interactionSource = null, indication = null, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(3.dp).height(60.dp).background(if (selected) TeColors.White else TeColors.Black))
        Spacer(Modifier.width(9.dp))
        ItemIcon(item, thumbnails, 40.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                VolumeKind.entries.filter { it in item.kinds }.forEach { SideMark(it, sides, Modifier.padding(end = 4.dp)) }
                Spacer(Modifier.width(2.dp))
                FittedName(item.name, TeType.body.copy(color = TeColors.White), Modifier.weight(1f))
            }
            Spacer(Modifier.height(3.dp))
            Text(
                subtitle ?: secondLine(item, options),
                style = TeType.label.copy(letterSpacing = TeType.label.letterSpacing * 0.6f),
                color = TeColors.Dim,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (selected) {
            Box(Modifier.padding(end = 14.dp).size(14.dp).background(TeColors.White, TeShape), contentAlignment = Alignment.Center) {
                androidx.compose.foundation.Canvas(Modifier.size(10.dp)) { strokeGlyph("M5,12l4,4l10,-10", TeColors.Black, 3.2f) }
            }
        } else {
            Spacer(Modifier.width(14.dp))
        }
    }
}

private val SelectedFill = androidx.compose.ui.graphics.Color(0xFF161616)

@Composable
private fun secondLine(item: Item, options: ViewOptions): String {
    if (item.isDir) {
        val count by produceState<Int?>(null, item.key, options.showHidden) {
            value = withContext(Dispatchers.IO) {
                // Counted the way the folder will show: same-named folders on several sides are
                // one row, same-named files one row per side. Only shared names need a stat.
                val byKey = HashMap<String, MutableList<File>>()
                for (c in item.copies) {
                    File(c.path).list()?.forEach { n ->
                        if (options.showHidden || !n.startsWith(".")) byKey.getOrPut(Rel.key(n)) { ArrayList(1) } += File(c.path, n)
                    }
                }
                byKey.values.sumOf { fs ->
                    if (fs.size == 1) 1 else {
                        val files = fs.count { !java.nio.file.Files.isDirectory(it.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS) }
                        files + if (files < fs.size) 1 else 0
                    }
                }
            }
        }
        val n = count
        val totals = folderTotals(item)
        val bytes = if (totals.all { it != null }) totals.sumOf { it!!.bytes } else null
        return listOfNotNull(if (n == null) "…" else Format.count(n, "item"), bytes?.let(Format::size), Format.date(item.modified))
            .joinToString(" · ").uppercase()
    }
    val date = if (options.showsCreated) {
        item.created?.let { "made " + Format.date(it) } ?: ("edited " + Format.date(item.modified))
    } else {
        Format.date(item.modified)
    }
    return (Format.size(item.size) + " · " + date).uppercase()
}

/** The name in one line, shortened as "start….ext" so the extension always shows. */
@Composable
fun FittedName(name: String, style: TextStyle, modifier: Modifier = Modifier, center: Boolean = false) {
    BoxWithConstraints(modifier) {
        val measurer = rememberTextMeasurer()
        val max = constraints.maxWidth
        val text = remember(name, max, style) {
            Names.ellipsize(name) { measurer.measure(it, style, maxLines = 1, softWrap = false).size.width <= max }
        }
        Text(text, style = style, maxLines = 1, softWrap = false, textAlign = if (center) TextAlign.Center else null, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
private fun ItemTile(item: Item, selected: Boolean, options: ViewOptions, thumbnails: Thumbnails, onClick: () -> Unit) {
    val sides = LocalSides.current
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, if (selected) TeColors.White else TeColors.Line, TeShape)
            .background(if (selected) SelectedFill else TeColors.Black, TeShape)
            .clickable(interactionSource = null, indication = null, onClick = onClick)
            .padding(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth().aspectRatio(1f), contentAlignment = Alignment.Center) {
            ItemIcon(item, thumbnails, maxWidth * 0.82f)
        }
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            VolumeKind.entries.filter { it in item.kinds }.forEach { SideMark(it, sides, Modifier.padding(end = 3.dp), size = 9.dp) }
            FittedName(item.name, TeType.label.copy(color = TeColors.White, letterSpacing = TeType.label.letterSpacing * 0.4f), Modifier.weight(1f))
        }
        val tileSize = if (item.isDir) {
            val totals = folderTotals(item)
            if (totals.all { it != null }) Format.size(totals.sumOf { it!!.bytes }) else " "
        } else Format.size(item.size)
        Text(
            tileSize,
            style = TeType.label,
            color = TeColors.Dim,
            maxLines = 1,
        )
    }
}

// ------------------------------------------------------------ header: interrupted ops, drives, pads

@Composable
fun BrowserHeader(
    h: Header,
    onResume: (OpRecord) -> Unit,
    onRollback: (OpRecord) -> Unit,
    onDismissOp: (OpRecord) -> Unit,
    onDrive: (Volume) -> Unit,
    onPin: (PinEntity) -> Unit,
    onUnpin: (PinEntity) -> Unit,
    onReorder: (List<PinEntity>) -> Unit,
    onRecent: () -> Unit,
    onVault: () -> Unit,
    onTrash: () -> Unit,
    showPads: Boolean,
    banners: @Composable () -> Unit = {},
    macros: @Composable () -> Unit = {},
) {
    Column(Modifier.fillMaxWidth()) {
        banners()
        h.interrupted.forEach { op -> InterruptedBanner(op, { onResume(op) }, { onRollback(op) }, { onDismissOp(op) }) }
        if (h.drives.isNotEmpty()) {
            Section("drives")
            h.drives.forEach { DriveRow(it) { onDrive(it) } }
        }
        if (showPads) {
            Section("pinned")
            Pads(h, onPin, onUnpin, onReorder, onRecent, onVault, onTrash)
            Spacer(Modifier.height(10.dp))
            macros()
            Section("folders")
        }
    }
}

@Composable
fun Section(title: String) {
    Column(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 8.dp)) {
        TeLabel(title)
        Spacer(Modifier.height(4.dp))
        Spacer(Modifier.fillMaxWidth().height(1.dp).background(TeColors.Line))
    }
}

@Composable
private fun InterruptedBanner(op: OpRecord, onResume: () -> Unit, onRollback: () -> Unit, onDismiss: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(top = 8.dp).border(1.dp, TeColors.Signal, TeShape).padding(12.dp),
    ) {
        TeLabel("interrupted: ${op.label}", color = TeColors.Signal)
        Spacer(Modifier.height(4.dp))
        Text(
            "Explore stopped while this ran. Nothing was lost: finish it, or put everything back where it was.",
            style = TeType.body,
            color = TeColors.Dim,
        )
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            dev.claudio.design.TeButton("resume", onResume)
            dev.claudio.design.TeButton("roll back", onRollback)
            dev.claudio.design.TeButton("leave it", onDismiss, color = TeColors.Dim)
        }
    }
}

@Composable
private fun DriveRow(v: Volume, onClick: () -> Unit) {
    val space by produceState<dev.claudio.explore.fs.Space?>(null, v.root) { value = withContext(Dispatchers.IO) { spaceOf(v) } }
    Row(
        Modifier.fillMaxWidth().height(56.dp).quietClickable(onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TileIcon(Tile.USB, size = 36.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(v.label, style = TeType.body, color = TeColors.White, maxLines = 1)
            val s = space
            TeLabel(if (s == null) "…" else "${Format.size(s.free)} free of ${Format.size(s.total)} · ${v.fsType}")
        }
        val s = space
        if (s != null && s.total > 0) SteppedBar(s.used.toFloat() / s.total, TeColors.White, Modifier.width(64.dp).height(8.dp), blocks = 10)
    }
}

/** A pad: like the square keys of a TE sampler. */
@Composable
private fun Pad(label: String, modifier: Modifier, sub: String? = null, icon: @Composable () -> Unit) {
    Column(
        modifier.aspectRatio(1f).border(1.dp, TeColors.Line, TeShape).padding(6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        icon()
        Spacer(Modifier.height(6.dp))
        Text(
            label.uppercase(),
            style = TeType.label.copy(letterSpacing = TeType.label.letterSpacing * 0.5f),
            color = TeColors.White,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (sub != null) {
            Spacer(Modifier.height(2.dp))
            Text(
                sub.uppercase(),
                style = TeType.label.copy(letterSpacing = TeType.label.letterSpacing * 0.5f),
                color = TeColors.Faint,
                maxLines = 1,
            )
        }
    }
}

private sealed interface PadEntry {
    data class Pin(val pin: PinEntity) : PadEntry
    data class Special(val tile: Tile, val label: String) : PadEntry
}

/** Pinned folders, then Recent, Vault and Trash, four to a row. Hold a pin to drag it or unpin it. */
@Composable
private fun Pads(
    h: Header,
    onPin: (PinEntity) -> Unit,
    onUnpin: (PinEntity) -> Unit,
    onReorder: (List<PinEntity>) -> Unit,
    onRecent: () -> Unit,
    onVault: () -> Unit,
    onTrash: () -> Unit,
) {
    val sides = LocalSides.current
    val entries = buildList<PadEntry> {
        h.pins.forEach { add(PadEntry.Pin(it)) }
        if (h.settings.showRecent) add(PadEntry.Special(Tile.RECENT, "recent"))
        if (h.settings.showVault) add(PadEntry.Special(Tile.VAULT, "vault"))
        if (h.settings.showTrash) add(PadEntry.Special(Tile.TRASH, if (h.trashCount > 0) "trash ${h.trashCount}" else "trash"))
    }
    val cols = 4
    var padW by remember { mutableIntStateOf(1) }
    var dragging by remember { mutableIntStateOf(-1) }
    var dx by remember { mutableFloatStateOf(0f) }
    var dy by remember { mutableFloatStateOf(0f) }
    val view = LocalView.current
    val pinsNow by rememberUpdatedState(h.pins)
    val gap = 6.dp
    val gapPx = with(LocalDensity.current) { gap.toPx() }

    Column(verticalArrangement = Arrangement.spacedBy(gap)) {
        entries.chunked(cols).forEachIndexed { r, row ->
            Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                row.forEachIndexed { cIdx, e ->
                    val index = r * cols + cIdx
                    val isDragged = index == dragging
                    val m = Modifier
                        .weight(1f)
                        .onSizeChanged { padW = it.width }
                        .zIndex(if (isDragged) 1f else 0f)
                        .graphicsLayer {
                            if (isDragged) {
                                translationX = dx
                                translationY = dy
                                scaleX = 1.06f
                                scaleY = 1.06f
                            }
                        }
                    when (e) {
                        is PadEntry.Pin -> {
                            val pin = e.pin
                            val copies = h.pinSides[pin].orEmpty()
                            val kinds = copies.mapTo(LinkedHashSet()) { it.volume.kind }
                            val pinItem = remember(pin.rel, copies) { Item(Rel.name(pin.rel), true, copies) }
                            val totals = if (copies.isEmpty()) emptyList() else folderTotals(pinItem)
                            // The size under the name, once every side is measured.
                            val size = if (totals.isNotEmpty() && totals.all { it != null }) Format.size(totals.sumOf { it!!.bytes }) else null
                            Pad(
                                Rel.name(pin.rel),
                                m.quietClickable { onPin(pin) }.pointerInput(pin) {
                                    detectDragGesturesAfterLongPress(
                                        onDragStart = {
                                            dragging = index
                                            dx = 0f
                                            dy = 0f
                                            view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                                        },
                                        onDrag = { ch, d ->
                                            ch.consume()
                                            dx += d.x
                                            dy += d.y
                                        },
                                        onDragEnd = {
                                            val step = padW + gapPx
                                            val from = dragging
                                            dragging = -1
                                            if (abs(dx) < step / 3 && abs(dy) < step / 3) {
                                                onUnpin(pin)
                                            } else {
                                                val col = (from % cols + (dx / step).roundToInt()).coerceIn(0, cols - 1)
                                                val rowN = from / cols + (dy / step).roundToInt()
                                                val to = (rowN * cols + col).coerceIn(0, pinsNow.size - 1)
                                                if (to != from) {
                                                    val list = pinsNow.toMutableList()
                                                    list.add(to, list.removeAt(from))
                                                    onReorder(list)
                                                }
                                            }
                                        },
                                        onDragCancel = { dragging = -1 },
                                    )
                                },
                                sub = size ?: " ",
                            ) {
                                val rel = pin.rel
                                val split = if (copies.size > 1) internalShare(pinItem, totals) else null
                                FolderIcon(kinds, sides, specialOf(rel), size = 34.dp, split = split)
                            }
                        }
                        is PadEntry.Special -> Pad(
                            e.label,
                            m.quietClickable {
                                when (e.tile) {
                                    Tile.RECENT -> onRecent()
                                    Tile.VAULT -> onVault()
                                    Tile.TRASH -> onTrash()
                                    Tile.USB -> Unit
                                }
                            },
                            sub = " ", // keeps the names in a row on one line with the pins' sizes
                        ) { TileIcon(e.tile, size = 34.dp) }
                    }
                }
                repeat(cols - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}
