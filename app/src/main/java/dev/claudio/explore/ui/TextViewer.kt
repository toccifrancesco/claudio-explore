package dev.claudio.explore.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.rememberScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.claudio.design.TeColors
import dev.claudio.design.TeLabel
import dev.claudio.design.TeShape
import dev.claudio.design.TeType
import dev.claudio.design.quietClickable
import dev.claudio.explore.domain.Format
import dev.claudio.explore.domain.Names
import dev.claudio.explore.text.Csv
import dev.claudio.explore.text.Span
import dev.claudio.explore.text.Syntax
import dev.claudio.explore.text.TextIndex
import dev.claudio.explore.text.Tok
import java.io.File
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class ViewMode(val label: String) { TEXT("text"), SOURCE("source"), TABLE("table"), RENDERED("rendered") }

/** A text file, ready to show: its line index and what else its kind offers. */
private class Doc(
    val index: TextIndex,
    val ext: String,
    val syntax: Syntax?,
    val markdown: List<Markdown.Block>?,
    val sep: Char?,
    /** Column widths in characters, for the table. */
    val widths: List<Int>,
) {
    /** The ways to look at it, the usual one first. */
    val modes: List<ViewMode> = when {
        markdown != null -> listOf(ViewMode.RENDERED, ViewMode.SOURCE)
        sep != null -> listOf(ViewMode.TABLE, ViewMode.SOURCE)
        else -> listOf(ViewMode.TEXT)
    }
}

private const val MD_MAX = 1L shl 20
private const val TAB = "    "

/** Vim-like colors in the TE palette. */
private fun colorOf(t: Tok): Color = when (t) {
    Tok.KEYWORD -> TeColors.Signal
    Tok.STRING -> TeColors.Clear
    Tok.COMMENT -> TeColors.Dim
    Tok.NUMBER -> Color(0xFFFF5CC8)
    Tok.TYPE -> Color(0xFFFFD000)
    Tok.KEY -> TeColors.Rest
    Tok.PUNCT -> Color(0xFFB4B4B4)
    Tok.ERROR -> TeColors.Alert
    Tok.WARN -> Color(0xFFFFD000)
}

private fun load(path: String): Doc? {
    val file = File(path)
    val index = TextIndex.build(file) ?: return null
    val ext = Names.extension(file.name)
    val md = if (ext == "md" && index.size <= MD_MAX) Markdown.blocks(file.readText()) else null
    var sep: Char? = null
    var widths = emptyList<Int>()
    if ((ext == "csv" || ext == "tsv") && index.lines > 0) {
        val s = Csv.separator(ext, index.line(0))
        sep = s
        val w = ArrayList<Int>()
        for (i in 0 until minOf(index.lines, 300)) {
            Csv.split(index.line(i), s).forEachIndexed { c, cell ->
                if (c == w.size) w += 3
                w[c] = maxOf(w[c], minOf(cell.length, 28))
            }
        }
        widths = w
    }
    return Doc(index, ext, Syntax.forExtension(ext), md, sep, widths)
}

@Composable
fun TextViewer(vm: ExploreViewModel) {
    val viewing = vm.viewing.collectAsState().value ?: return
    val editing by vm.editing.collectAsState()
    val version by vm.textVersion.collectAsState()
    val context = LocalContext.current
    val path = viewing.path
    val name = path.substringAfterLast('/')
    var doc by remember(path, version) { mutableStateOf<Doc?>(null) }
    var failed by remember(path, version) { mutableStateOf(false) }
    var mode by remember(path) { mutableStateOf<ViewMode?>(null) }
    // Hoisted so EDIT, in the title, can open the editor at the line on screen.
    val list = remember(path, version) { LazyListState(vm.textLine) }
    LaunchedEffect(path, version) {
        val d = withContext(Dispatchers.IO) { runCatching { load(path) }.getOrNull() }
        if (d == null) failed = true else doc = d
    }
    val d = doc
    DisposableEffect(d) { onDispose { d?.index?.close() } }

    Column(Modifier.fillMaxSize()) {
        val e = editing
        ScreenTitle(name, { vm.back() }) {
            when {
                e != null -> {
                    @Suppress("UNUSED_EXPRESSION") e.version.intValue // the key lights up at the first change
                    val changed = e.buffer.changed
                    Chip(if (e.saving.value) "saving…" else if (changed) "save" else "done", changed, if (changed) TeColors.Clear else TeColors.White) { vm.saveEdit() }
                }
                d != null -> Chip("edit", false, TeColors.Signal) {
                    val shown = mode ?: d.modes.first()
                    val line = if (shown == ViewMode.RENDERED) 0 else list.firstVisibleItemIndex + if (shown == ViewMode.TABLE && d.index.lines > 1) 1 else 0
                    vm.startEdit(line, source = shown == ViewMode.SOURCE)
                }
            }
        }
        val openWith = { if (!Opener.open(context, path)) vm.notify("no app opens this kind of file") }
        when {
            e != null -> TextEditor(e)
            failed -> Column(Modifier.padding(vertical = 24.dp)) {
                TeLabel("can't show this file here", color = TeColors.Signal)
                Spacer(Modifier.height(4.dp))
                TeLabel(if (File(path).length() > TextIndex.MAX_SIZE) "it's over 2 GB" else "it couldn't be read", color = TeColors.Dim)
                Spacer(Modifier.height(16.dp))
                Row { Chip("open with…", false, TeColors.White, openWith) }
            }
            d == null -> TeLabel("reading…", Modifier.padding(vertical = 24.dp), color = TeColors.Dim)
            else -> DocView(d, list, mode ?: d.modes.first(), { mode = it }, openWith)
        }
    }
}

@Composable
private fun DocView(d: Doc, list: LazyListState, mode: ViewMode, onMode: (ViewMode) -> Unit, onOpenWith: () -> Unit) {
    val modes = d.modes
    // Prose wraps; code, logs and tables keep their lines and scroll sideways.
    var wrap by remember(d) { mutableStateOf(d.syntax == null && d.sep == null) }
    var finding by remember(d) { mutableStateOf(false) }
    var query by remember(d) { mutableStateOf("") }
    var hit by remember(d) { mutableIntStateOf(-1) }
    var note by remember(d) { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val lines = d.index.lines
    val table = mode == ViewMode.TABLE

    fun next() {
        val q = query.trim()
        if (q.isEmpty()) return
        val from = if (hit >= 0) hit + 1 else list.firstVisibleItemIndex + if (table) 1 else 0
        scope.launch {
            note = "finding…"
            val found = withContext(Dispatchers.IO) { d.index.find(q, from).firstOrNull() }
            if (found == null) {
                hit = -1
                note = "not found"
            } else {
                hit = found
                note = "line ${found + 1}"
                val item = if (table) (found - 1).coerceAtLeast(0) else found
                list.scrollToItem(item, -200)
            }
        }
    }

    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (modes.size > 1) modes.forEach { m -> Chip(m.label, mode == m, TeColors.White) { onMode(m) } }
        if (mode == ViewMode.TEXT || mode == ViewMode.SOURCE) Chip("wrap", wrap, TeColors.White) { wrap = !wrap }
        if (mode != ViewMode.RENDERED) Chip("find", finding, TeColors.White) { finding = !finding; if (!finding) { hit = -1; note = null } }
        Chip("open with…", false, TeColors.Dim, onOpenWith)
        Spacer(Modifier.width(6.dp))
        TeLabel("${"%,d".format(lines)} ${if (lines == 1) "line" else "lines"} · ${Format.size(d.index.size)}", color = TeColors.Faint)
    }
    if (finding && mode != ViewMode.RENDERED) {
        Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            val focus = remember { FocusRequester() }
            LaunchedEffect(Unit) { focus.requestFocus() }
            BasicTextField(
                value = query,
                onValueChange = { query = it; hit = -1; note = null },
                modifier = Modifier.weight(1f).focusRequester(focus).border(1.dp, TeColors.Dim, TeShape).padding(horizontal = 12.dp, vertical = 10.dp),
                singleLine = true,
                textStyle = TeType.input.copy(color = TeColors.White),
                cursorBrush = SolidColor(TeColors.White),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { next() }),
                decorationBox = { inner -> Box { if (query.isEmpty()) TeLabel("text to find", color = TeColors.Faint); inner() } },
            )
            TeLabel(note ?: "", Modifier.padding(horizontal = 10.dp), color = if (note == "not found") TeColors.Signal else TeColors.Dim)
            Chip("next", false, TeColors.White) { next() }
        }
    }

    Box(Modifier.fillMaxSize()) {
        when (mode) {
            ViewMode.RENDERED -> {
                val md = rememberLazyListState()
                LazyColumn(Modifier.fillMaxSize(), state = md, contentPadding = PaddingValues(bottom = 60.dp)) {
                    items(d.markdown.orEmpty()) { b -> MdBlock(b) }
                }
                FastScroller(remember(md) { md.track() }, { null }, Modifier.align(Alignment.TopEnd).offset(x = 10.dp))
            }
            ViewMode.TABLE -> TableView(d, list, hit)
            else -> LinesView(d, list, wrap, query.trim().takeIf { finding && it.isNotEmpty() }, hit)
        }
        if (mode != ViewMode.RENDERED) {
            FastScroller(
                remember(list) { list.track() },
                { key -> (key as? Int)?.let { "L ${it + 1 + if (table) 1 else 0}" } },
                Modifier.align(Alignment.TopEnd).offset(x = 10.dp),
            )
        }
    }
}

/** Shared sideways scroll for rows that don't wrap: the line numbers stay put. */
@Composable
internal fun rememberSideways(maxPx: Float): Pair<androidx.compose.runtime.MutableFloatState, Modifier> {
    val x = remember { mutableFloatStateOf(0f) }
    val max = maxPx.coerceAtLeast(0f)
    if (x.floatValue > max) x.floatValue = max
    val state = rememberScrollableState { delta ->
        val old = x.floatValue
        x.floatValue = (old - delta).coerceIn(0f, max)
        old - x.floatValue
    }
    return Pair(x, Modifier.scrollable(state, Orientation.Horizontal))
}

@Composable
private fun LinesView(d: Doc, list: LazyListState, wrap: Boolean, query: String?, hit: Int) {
    val style = TeType.body.copy(fontSize = 12.sp, lineHeight = 17.sp)
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val charPx = remember(style) { measurer.measure("0000000000", style).size.width / 10f }
    val digits = d.index.lines.coerceAtLeast(1).toString().length
    val gutter = with(density) { (charPx * digits).toDp() } + 12.dp
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val viewPx = with(density) { (maxWidth - gutter).toPx() }
        val widest = minOf(d.index.longest, TextIndex.MAX_LINE + 2) * charPx + with(density) { 24.dp.toPx() }
        val maxX = if (wrap) 0f else widest - viewPx
        val (side, sideways) = rememberSideways(maxX)
        val x = { side.floatValue }
        // A found line: bring the match into view sideways too.
        LaunchedEffect(hit, query, wrap) {
            if (wrap || hit < 0 || query == null) return@LaunchedEffect
            val col = d.index.line(hit).replace("\t", TAB).indexOf(query, ignoreCase = true)
            if (col >= 0) side.floatValue = (col * charPx - viewPx * 0.3f).coerceIn(0f, maxX.coerceAtLeast(0f))
        }
        LazyColumn(
            Modifier.fillMaxSize().then(if (wrap) Modifier else sideways),
            state = list,
            contentPadding = PaddingValues(bottom = 60.dp),
        ) {
            items(d.index.lines, key = { it }) { i ->
                val text = remember(i, d) { d.index.line(i).replace("\t", TAB) }
                val styled = remember(text, query) { styled(text, d.syntax, query) }
                Row(Modifier.fillMaxWidth()) {
                    Text(
                        (i + 1).toString(),
                        style = style,
                        color = if (i == hit) TeColors.Signal else TeColors.Faint,
                        textAlign = TextAlign.End,
                        modifier = Modifier.width(gutter).padding(end = 10.dp),
                    )
                    Box(Modifier.weight(1f).clipToBounds()) {
                        Text(
                            styled,
                            style = style,
                            color = TeColors.White,
                            softWrap = wrap,
                            modifier = if (wrap) Modifier.fillMaxWidth() else Modifier
                                .wrapContentWidth(Alignment.Start, unbounded = true)
                                .offset { IntOffset(-x().roundToInt(), 0) },
                        )
                    }
                }
            }
        }
    }
}

private fun styled(text: String, syntax: Syntax?, query: String?): AnnotatedString = buildAnnotatedString {
    append(text)
    syntax?.spans(text)?.forEach { s: Span ->
        val end = minOf(s.end, text.length)
        if (s.start < end) addStyle(SpanStyle(color = colorOf(s.kind)), s.start, end)
    }
    if (query != null) {
        var at = text.indexOf(query, ignoreCase = true)
        while (at >= 0) {
            addStyle(SpanStyle(background = TeColors.Signal.copy(alpha = 0.45f), color = TeColors.White), at, at + query.length)
            at = text.indexOf(query, at + query.length, ignoreCase = true)
        }
    }
}

/** CSV/TSV as a table: the first row stays on top, the row numbers on the left. */
@Composable
private fun TableView(d: Doc, list: LazyListState, hit: Int) {
    val style = TeType.body.copy(fontSize = 12.sp, lineHeight = 16.sp)
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val charPx = remember(style) { measurer.measure("0000000000", style).size.width / 10f }
    val pad = 8.dp
    val widths = remember(d, charPx) { d.widths.map { with(density) { (it * charPx).toDp() } + pad * 2 } }
    val digits = d.index.lines.coerceAtLeast(1).toString().length
    val gutter = with(density) { (charPx * digits).toDp() } + 12.dp
    val sep = d.sep ?: ','
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val total = with(density) { widths.fold(0.dp) { a, w -> a + w + 1.dp }.toPx() }
        val (side, sideways) = rememberSideways(total - with(density) { (maxWidth - gutter).toPx() } + with(density) { 16.dp.toPx() })
        val x = { side.floatValue }
        Column(Modifier.fillMaxSize().then(sideways)) {
            val head = remember(d) { Csv.split(d.index.line(0), sep) }
            TableRow(head, widths, gutter, "", x, style.copy(fontWeight = FontWeight.Bold), TeColors.Dim, TeColors.Line, header = true)
            LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(bottom = 60.dp)) {
                items((d.index.lines - 1).coerceAtLeast(0), key = { it }) { r ->
                    val i = r + 1
                    val cells = remember(i, d) { Csv.split(d.index.line(i), sep) }
                    TableRow(cells, widths, gutter, i.toString(), x, style, if (i == hit) TeColors.Signal else TeColors.Faint, Color.Transparent)
                }
            }
        }
    }
}

/** [onCell] makes the cells keys to write in, up to [columns] of them; [selected] is the lit one. */
@Composable
internal fun TableRow(
    cells: List<String>,
    widths: List<androidx.compose.ui.unit.Dp>,
    gutter: androidx.compose.ui.unit.Dp,
    number: String,
    x: () -> Float,
    style: TextStyle,
    numberColor: Color,
    background: Color,
    header: Boolean = false,
    columns: Int = 0,
    selected: Int = -1,
    onCell: ((Int) -> Unit)? = null,
) {
    Row(Modifier.fillMaxWidth().height(if (onCell == null) 28.dp else 36.dp).background(background), verticalAlignment = Alignment.CenterVertically) {
        Text(number, style = style, color = numberColor, textAlign = TextAlign.End, modifier = Modifier.width(gutter).padding(end = 10.dp))
        Box(Modifier.weight(1f).fillMaxHeight().clipToBounds()) {
            Row(
                Modifier.fillMaxHeight().wrapContentWidth(Alignment.Start, unbounded = true).offset { IntOffset(-x().roundToInt(), 0) },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                for (c in 0 until maxOf(cells.size, columns)) {
                    val cell = cells.getOrElse(c) { "" }
                    val w = widths.getOrElse(c) { 80.dp }
                    val number = !header && cell.isNotBlank() && cell.trim().toDoubleOrNull() != null
                    val key = if (onCell == null) Modifier else Modifier
                        .fillMaxHeight()
                        .then(if (c == selected) Modifier.border(1.dp, TeColors.Signal) else Modifier)
                        .quietClickable { onCell(c) }
                        .wrapContentHeight(Alignment.CenterVertically)
                    Text(
                        cell.replace("\n", " ⏎ "),
                        style = style,
                        color = when {
                            header -> TeColors.White
                            number -> Color(0xFFFF5CC8)
                            else -> TeColors.White
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = if (number) TextAlign.End else TextAlign.Start,
                        modifier = Modifier.width(w).then(key).padding(horizontal = 8.dp),
                    )
                    Spacer(Modifier.width(1.dp).fillMaxHeight().background(TeColors.Line))
                }
            }
        }
    }
}
