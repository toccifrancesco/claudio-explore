package dev.claudio.explore.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedText
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ScrollView
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.res.ResourcesCompat
import dev.claudio.design.TeColors
import dev.claudio.design.TeLabel
import dev.claudio.design.TeShape
import dev.claudio.design.TeType
import dev.claudio.explore.domain.Names
import dev.claudio.explore.text.Csv
import dev.claudio.explore.text.CsvTable
import dev.claudio.explore.text.Edit
import dev.claudio.explore.text.EditBuffer
import dev.claudio.explore.text.Syntax
import dev.claudio.explore.text.TextFile

/** A text file being written in. Lives in the view model, so it outlasts the screen. */
class Editing(val path: String, val file: TextFile, source: Boolean) {
    val buffer = EditBuffer(file.text)
    /** What the file held when the writing started. */
    var sha = file.sha
    var caret = 0
    /** Goes up at every change, for the screen to follow. */
    val version = mutableIntStateOf(0)
    val saving = mutableStateOf(false)

    val ext = Names.extension(path.substringAfterLast('/'))
    /** The separator of a CSV/TSV with something in it: it can be written in as a table. */
    val sep: Char? = if ((ext == "csv" || ext == "tsv") && file.text.isNotEmpty()) Csv.separator(ext, file.text.substringBefore('\n')) else null
    val table = mutableStateOf(sep != null && !source)

    /** Whoever shows the text now, told what undo and redo did to it. */
    var follow: ((Edit) -> Unit)? = null

    fun changed() { version.intValue++ }

    fun undo() { buffer.undo()?.let { follow?.invoke(it); changed() } }
    fun redo() { buffer.redo()?.let { follow?.invoke(it); changed() } }

    fun offsetOfLine(line: Int): Int {
        val t = buffer.text
        var at = 0
        repeat(line) { at = t.indexOf('\n', at).let { if (it < 0) return at else it + 1 } }
        return at
    }

    fun lineOfCaret(): Int = buffer.slice(0, caret.coerceIn(0, buffer.length)).count { it == '\n' }
}

@Composable
fun TextEditor(e: Editing) {
    val prose = remember(e) { e.sep == null && Syntax.forExtension(e.ext) == null && e.ext != "csv" && e.ext != "tsv" }
    var wrap by remember(e) { mutableStateOf(prose) }
    val table = e.table.value && e.sep != null
    Column(Modifier.fillMaxSize().imePadding()) {
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            @Suppress("UNUSED_EXPRESSION") e.version.intValue // undo and redo light up as they can be used
            if (e.sep != null) {
                Chip("table", table, TeColors.White) { e.table.value = true }
                Chip("source", !table, TeColors.White) { e.table.value = false }
            }
            Chip("undo", false, if (e.buffer.canUndo) TeColors.White else TeColors.Faint) { if (!e.saving.value) e.undo() }
            Chip("redo", false, if (e.buffer.canRedo) TeColors.White else TeColors.Faint) { if (!e.saving.value) e.redo() }
            if (!table) Chip("wrap", wrap, TeColors.White) { wrap = !wrap }
            Spacer(Modifier.width(6.dp))
            TeLabel(if (e.buffer.changed) "not saved" else if (table) "tap a cell to write" else "writing", color = TeColors.Dim)
        }
        if (table) EditTable(e, e.sep!!, Modifier.weight(1f)) else SourcePane(e, wrap, prose, Modifier.weight(1f))
    }
}

// ------------------------------------------------------------ the text

@Composable
private fun SourcePane(e: Editing, wrap: Boolean, prose: Boolean, modifier: Modifier) {
    val saving = e.saving.value
    AndroidView(
        factory = { EditorView(it, e, wrap, prose) },
        modifier = modifier.fillMaxWidth().clipToBounds(),
        update = { it.set(wrap, !saving) },
        onRelease = { it.release() },
    )
}

/**
 * Android's own text field rather than Compose's: it lays out again only the lines that
 * change, so a file of thousands of lines keeps up with the keyboard.
 */
@SuppressLint("ViewConstructor")
private class EditorView(context: Context, private val e: Editing, wrap: Boolean, prose: Boolean) : ScrollView(context) {
    private val field = Field(context)
    private var mute = false
    private var wrapped = wrap
    private var chars = widest(e.buffer.text) + SPARE_CHARS
    private val charPx: Float

    private class Field(context: Context) : EditText(context) {
        var onCaret: ((Int) -> Unit)? = null
        /** Asked by the view around it. A text wider than the screen scrolls sideways with it. */
        var fixedWidth = 0

        override fun onMeasure(w: Int, h: Int) = super.onMeasure(MeasureSpec.makeMeasureSpec(fixedWidth, MeasureSpec.EXACTLY), h)

        override fun onSelectionChanged(selStart: Int, selEnd: Int) {
            super.onSelectionChanged(selStart, selEnd)
            onCaret?.invoke(selEnd)
        }

        /** Pasted text leaves its fonts and colors behind. */
        override fun onTextContextMenuItem(id: Int): Boolean =
            super.onTextContextMenuItem(if (id == android.R.id.paste) android.R.id.pasteAsPlainText else id)

        /**
         * Keyboards ask for the whole text at once. A big one doesn't fit in a message between
         * apps, and both would hang waiting for it: they get the part around the caret.
         */
        override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
            val base = super.onCreateInputConnection(outAttrs) ?: return null
            return object : InputConnectionWrapper(base, false) {
                override fun getExtractedText(request: ExtractedTextRequest?, flags: Int): ExtractedText? {
                    val t = text ?: return null
                    if (t.length <= KEYBOARD_CHARS) return super.getExtractedText(request, flags)
                    val a = selectionStart.coerceAtLeast(0)
                    val b = selectionEnd.coerceAtLeast(0)
                    val from = (minOf(a, b) - KEYBOARD_CHARS / 2).coerceAtLeast(0)
                    val to = (from + KEYBOARD_CHARS).coerceAtMost(t.length)
                    return ExtractedText().apply {
                        text = t.subSequence(from, to).toString()
                        startOffset = from
                        partialStartOffset = -1
                        partialEndOffset = -1
                        selectionStart = a - from
                        selectionEnd = (b - from).coerceAtMost(to - from)
                    }
                }
            }
        }

        private companion object {
            const val KEYBOARD_CHARS = 20_000
        }
    }

    private val watcher = object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) = Unit
        override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {
            grow(s, start, count)
            if (mute) return
            if (e.buffer.replace(start, before, s.subSequence(start, start + count).toString())) e.changed()
        }
        override fun afterTextChanged(s: Editable) = Unit
    }

    init {
        val dp = resources.displayMetrics.density
        isFillViewport = true
        // The text itself lives in the view model: a big one wouldn't fit in the saved state.
        field.isSaveEnabled = false
        field.background = null
        field.typeface = ResourcesCompat.getFont(context, dev.claudio.design.R.font.space_mono_regular)
        field.setTextColor(TeColors.White.toArgb())
        field.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        field.setLineSpacing(0f, 1.05f)
        field.gravity = Gravity.TOP or Gravity.START
        field.setPadding(0, (4 * dp).toInt(), (8 * dp).toInt(), (60 * dp).toInt())
        field.highlightColor = TeColors.Signal.copy(alpha = 0.4f).toArgb()
        field.textCursorDrawable = GradientDrawable().apply { setColor(TeColors.Signal.toArgb()); setSize((2 * dp).toInt(), 0) }
        fun tint(d: android.graphics.drawable.Drawable?) = d?.mutate()?.apply { setTint(TeColors.Signal.toArgb()) }
        tint(field.textSelectHandle)?.let(field::setTextSelectHandle)
        tint(field.textSelectHandleLeft)?.let(field::setTextSelectHandleLeft)
        tint(field.textSelectHandleRight)?.let(field::setTextSelectHandleRight)
        field.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            if (prose) InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT else InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        field.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
        charPx = field.paint.measureText("0000000000") / 10f
        val sideways = HorizontalScrollView(context)
        sideways.isFillViewport = true
        sideways.isHorizontalScrollBarEnabled = false
        sideways.overScrollMode = OVER_SCROLL_NEVER
        sideways.addView(field, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))
        addView(sideways, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        e.follow = ::follow
    }

    private var filled = false
    private var shown = false

    /**
     * Puts the text in. Only once the width is known: with none yet, Android would lay it out
     * in a column of single letters first, which takes seconds on a big file.
     */
    private fun fill() {
        filled = true
        field.setText(e.buffer.text)
        field.setSelection(e.caret.coerceIn(0, field.length()))
        field.onCaret = { e.caret = it }
        field.addTextChangedListener(watcher)
    }

    /**
     * Without wrap the field is as wide as its longest line. (Android's own way, a field that
     * scrolls sideways inside, lays out the whole text again each time it's measured.)
     */
    override fun onMeasure(w: Int, h: Int) {
        val view = MeasureSpec.getSize(w)
        field.fixedWidth = if (wrapped) view else maxOf(view, (chars * charPx).toInt() + field.paddingRight)
        if (!filled && view > 0) fill()
        super.onMeasure(w, h)
    }

    /** How many characters wide the lines of [t] get, up to where they wrap anyway. */
    private fun widest(t: CharSequence): Int {
        var most = 0
        var n = 0
        for (c in t) {
            if (c == '\n') n = 0 else n += if (c == '\t') 8 else if (c.code > 0x2E80) 2 else 1
            if (n > most) most = n
        }
        return minOf(most, MAX_CHARS)
    }

    /** Text was put at [start]: makes room if its lines are now the longest. */
    private fun grow(s: CharSequence, start: Int, count: Int) {
        val from = s.lastIndexOf('\n', start - 1) + 1
        val to = s.indexOf('\n', start + count).let { if (it < 0) s.length else it }
        val need = widest(s.subSequence(from, to))
        if (need < chars || chars >= MAX_CHARS) return
        chars = minOf(need + need / 2 + SPARE_CHARS, MAX_CHARS)
        if (!wrapped) field.requestLayout()
    }

    private companion object {
        const val MAX_CHARS = 4000
        const val SPARE_CHARS = 40
    }

    fun set(wrap: Boolean, enabled: Boolean) {
        if (wrapped != wrap) {
            wrapped = wrap
            field.requestLayout()
            post(::showCaret)
        }
        if (field.isEnabled != enabled) field.isEnabled = enabled
    }

    private fun follow(edit: Edit) {
        mute = true
        field.text.replace(edit.at, edit.at + edit.removed.length, edit.inserted)
        mute = false
        field.setSelection((edit.at + edit.inserted.length).coerceAtMost(field.length()))
    }

    private fun showCaret() { field.bringPointIntoView(field.selectionEnd.coerceAtLeast(0)) }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        if (shown || !filled) return
        shown = true
        post {
            // The line that was on top in the viewer is on top here too.
            field.layout?.let { scrollTo(0, it.getLineTop(it.getLineForOffset(field.selectionEnd.coerceAtLeast(0)))) }
            field.requestFocus()
            context.getSystemService(InputMethodManager::class.java).showSoftInput(field, 0)
        }
    }

    override fun onDetachedFromWindow() {
        // Android leaves the keyboard up over the viewer otherwise.
        context.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(windowToken, 0)
        super.onDetachedFromWindow()
    }

    /** The keyboard came up or left: the caret stays in sight. */
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (oldh > 0 && h < oldh) post(::showCaret)
    }

    fun release() {
        e.follow = null
        field.removeTextChangedListener(watcher)
    }
}

// ------------------------------------------------------------ the table

/** CSV/TSV cells: tap one, write in the bar under the table. */
@Composable
private fun EditTable(e: Editing, sep: Char, modifier: Modifier) {
    val table = remember(e) { CsvTable(e.buffer, sep) }
    var row by remember(e) { mutableIntStateOf(-1) }
    var col by remember(e) { mutableIntStateOf(0) }
    var value by remember(e) { mutableStateOf(TextFieldValue("")) }
    val version = e.version.intValue
    val columns = remember(version) { table.columns }
    val list = rememberLazyListState(remember(e) { (e.lineOfCaret() - 1).coerceAtLeast(0) })
    val focus = remember { FocusRequester() }

    fun pick(r: Int, c: Int) {
        row = r
        col = c
        value = table.cell(r, c).let { TextFieldValue(it, TextRange(it.length)) }
    }
    DisposableEffect(e) {
        e.follow = {
            table.reload()
            if (row >= table.size) row = -1 else if (row >= 0) pick(row, col)
        }
        onDispose { e.follow = null }
    }
    fun next() {
        if (col + 1 < columns) pick(row, col + 1) else if (row + 1 < table.size) pick(row + 1, 0)
    }

    val style = TeType.body.copy(fontSize = 12.sp, lineHeight = 16.sp)
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val charPx = remember(style) { measurer.measure("0000000000", style).size.width / 10f }
    val widths = remember(version, charPx) {
        val w = IntArray(columns) { 3 }
        for (r in 0 until minOf(table.size, 300)) table.row(r).forEachIndexed { c, cell -> if (c < columns) w[c] = maxOf(w[c], minOf(cell.length, 28)) }
        w.map { with(density) { (it * charPx).toDp() } + 16.dp }
    }
    val gutter = with(density) { (charPx * table.size.toString().length).toDp() } + 12.dp

    Column(modifier.fillMaxWidth()) {
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val viewPx = with(density) { (maxWidth - gutter).toPx() }
            val total = with(density) { widths.fold(0.dp) { a, w -> a + w + 1.dp }.toPx() }
            val (side, sideways) = rememberSideways(total - viewPx + with(density) { 16.dp.toPx() })
            val x = { side.floatValue }
            // The cell being written stays in sight, above the keyboard too.
            LaunchedEffect(row, col, maxHeight) {
                if (row < 0) return@LaunchedEffect
                val from = with(density) { widths.take(col).fold(0.dp) { a, w -> a + w + 1.dp }.toPx() }
                val to = from + with(density) { (widths.getOrNull(col) ?: 0.dp).toPx() }
                if (from < side.floatValue) side.floatValue = from else if (to > side.floatValue + viewPx) side.floatValue = minOf(from, to - viewPx)
                if (row > 0) {
                    val info = list.layoutInfo
                    val seen = info.visibleItemsInfo.firstOrNull { it.index == row - 1 }
                    if (seen == null || seen.offset < 0 || seen.offset + seen.size > info.viewportEndOffset) {
                        list.scrollToItem(row - 1, -(info.viewportEndOffset / 2))
                    }
                }
            }
            Column(Modifier.fillMaxSize().then(sideways)) {
                val head = remember(version) { table.row(0) }
                TableRow(head, widths, gutter, "", x, style.copy(fontWeight = FontWeight.Bold), TeColors.Dim, TeColors.Line, header = true, columns = columns, selected = if (row == 0) col else -1) { pick(0, it) }
                LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(bottom = 20.dp)) {
                    items((table.size - 1).coerceAtLeast(0)) { i ->
                        val r = i + 1
                        val cells = remember(r, version) { table.row(r) }
                        TableRow(cells, widths, gutter, r.toString(), x, style, if (r == row) TeColors.Signal else TeColors.Faint, Color.Transparent, columns = columns, selected = if (r == row) col else -1) { pick(r, it) }
                    }
                }
            }
        }
        if (row >= 0) {
            LaunchedEffect(row, col) { focus.requestFocus() }
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                val head = if (row == 0) "" else remember(version, col) { table.cell(0, col) }
                TeLabel((if (row == 0) "header" else "row $row") + " · " + head.ifBlank { "column ${col + 1}" }.take(18), Modifier.weight(1f), color = TeColors.Dim)
                Chip("+ row", false, TeColors.White) { if (!e.saving.value) { val r = table.addRow(row); e.changed(); pick(r, 0) } }
                if (row > 0) Chip("− row", false, TeColors.White) {
                    if (!e.saving.value) {
                        table.removeRow(row)
                        e.changed()
                        if (row < table.size) pick(row, col) else row = -1
                    }
                }
                Chip("next", false, TeColors.White) { next() }
            }
            Box(Modifier.fillMaxWidth().padding(vertical = 8.dp).border(1.dp, TeColors.Signal, TeShape).padding(horizontal = 12.dp, vertical = 10.dp)) {
                BasicTextField(
                    value = value,
                    onValueChange = { v ->
                        if (e.saving.value) return@BasicTextField
                        val typed = v.text != value.text
                        value = v
                        if (typed) { table.set(row, col, v.text); e.changed() }
                    },
                    modifier = Modifier.fillMaxWidth().focusRequester(focus),
                    maxLines = 4,
                    textStyle = TeType.input.copy(color = TeColors.White),
                    cursorBrush = SolidColor(TeColors.Signal),
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Next),
                    keyboardActions = KeyboardActions(onNext = { next() }),
                )
            }
        }
    }
}
