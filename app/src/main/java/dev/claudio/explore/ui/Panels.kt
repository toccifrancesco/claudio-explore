package dev.claudio.explore.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.claudio.design.TeColors
import dev.claudio.design.TeLabel
import dev.claudio.design.TeShape
import dev.claudio.design.TeType
import dev.claudio.design.quietClickable
import dev.claudio.explore.domain.FileKind
import dev.claudio.explore.domain.Format
import dev.claudio.explore.domain.Item
import dev.claudio.explore.domain.Names
import dev.claudio.explore.domain.SortKey
import dev.claudio.explore.domain.ViewOptions
import dev.claudio.explore.domain.Volume
import dev.claudio.explore.domain.VolumeKind
import dev.claudio.explore.fs.spaceOf
import dev.claudio.explore.ops.Choice
import dev.claudio.explore.ops.Clash
import dev.claudio.explore.ops.Issue
import dev.claudio.explore.ops.Mode
import dev.claudio.explore.ops.Preflight
import dev.claudio.explore.ops.Tree
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A panel that rises from the bottom over a dimmed screen. Back or a tap outside closes it. */
@Composable
fun Panel(title: String, onDismiss: () -> Unit, accent: Color = TeColors.White, content: @Composable ColumnScope.() -> Unit) {
    BackHandler(onBack = onDismiss)
    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.7f)).quietClickable(onDismiss),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .imePadding()
                .padding(8.dp)
                .heightIn(max = 620.dp)
                .background(TeColors.Black, TeShape)
                .border(1.dp, accent, TeShape)
                .quietClickable {}
                .padding(16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TeLabel(title, Modifier.weight(1f), color = accent)
                Box(Modifier.size(32.dp).quietClickable(onDismiss), contentAlignment = Alignment.Center) {
                    LineGlyph(IconPaths.K_CLOSE, color = TeColors.Dim, size = 14.dp)
                }
            }
            Spacer(Modifier.height(10.dp))
            content()
        }
    }
}

/** A big filled key, for the main choices in a panel. */
@Composable
fun BigKey(text: String, color: Color, onClick: () -> Unit, modifier: Modifier = Modifier, sub: String? = null, filled: Boolean = true) {
    Column(
        modifier
            .heightIn(min = 56.dp)
            .then(if (filled) Modifier.background(color, TeShape) else Modifier.border(1.dp, color, TeShape))
            .quietClickable(onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        val on = if (filled) contentOn(color) else color
        TeLabel(text, color = on, style = TeType.title)
        if (sub != null) {
            Spacer(Modifier.height(2.dp))
            TeLabel(sub, color = on.copy(alpha = 0.75f))
        }
    }
}

/** Black text on light keys, white on dark ones. */
fun contentOn(c: Color): Color = if (c.luminance() > 0.55f) TeColors.Black else TeColors.White

// ------------------------------------------------------------ side choice

@Composable
fun SidePanel(title: String, volumes: List<Volume>, onPick: (Volume) -> Unit, onDismiss: () -> Unit) {
    val sides = LocalSides.current
    Panel(title, onDismiss) {
        Text("This folder is on more than one side. Where should it go?", style = TeType.body, color = TeColors.Dim)
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            volumes.forEach { v ->
                val free by produceState<Long?>(null, v.root) { value = withContext(Dispatchers.IO) { spaceOf(v).free } }
                BigKey(
                    sideName(v),
                    sides.of(v.kind),
                    { onPick(v) },
                    Modifier.weight(1f),
                    sub = free?.let { "${Format.size(it)} free" } ?: "…",
                )
            }
        }
    }
}

fun sideName(v: Volume) = when (v.kind) {
    VolumeKind.INTERNAL -> "internal"
    VolumeKind.SD -> "sd card"
    VolumeKind.USB -> v.label
}

// ------------------------------------------------------------ review before running

@Composable
fun ReviewPanel(title: String, pre: Preflight, onRun: (Map<String, Choice>) -> Unit, onDismiss: () -> Unit) {
    val choices = remember(pre) {
        mutableStateMapOf<String, Choice>().apply { pre.clashes.forEach { put(it.src, it.options.first()) } }
    }
    val blockedOnly = !pre.canRun
    Panel(title, onDismiss, accent = if (pre.noSpace.isNotEmpty() || blockedOnly) TeColors.Signal else TeColors.White) {
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
            if (pre.noSpace.isNotEmpty()) {
                IssueList("not enough space", pre.noSpace, TeColors.Signal)
            }
            if (pre.blocked.isNotEmpty()) IssueList("won't be touched", pre.blocked, TeColors.Signal)
            if (pre.warnings.isNotEmpty()) IssueList("protected: will go anyway if you confirm", pre.warnings, TeColors.Signal)
            if (pre.skips.isNotEmpty()) IssueList("will be skipped", pre.skips, TeColors.Dim)
            if (pre.clashes.isNotEmpty() && pre.canRun) {
                ClashList(pre.clashes, choices)
            }
        }
        Spacer(Modifier.height(14.dp))
        if (pre.canRun) {
            val verb = if (pre.mode == Mode.MOVE) "move" else "copy"
            val n = pre.entries.size
            BigKey(
                "$verb ${Format.count(n, "item")}",
                TeColors.White,
                { onRun(choices.toMap()) },
                Modifier.fillMaxWidth(),
                sub = if (pre.bytes > 0) Format.size(pre.bytes) + " to write" else "instant: same drive",
            )
        } else {
            BigKey("close", TeColors.Dim, onDismiss, Modifier.fillMaxWidth(), filled = false)
        }
    }
}

@Composable
internal fun IssueList(title: String, issues: List<Issue>, color: Color) {
    TeLabel("$title · ${issues.size}", color = color)
    Spacer(Modifier.height(6.dp))
    issues.take(30).forEach { i ->
        Row(Modifier.padding(vertical = 3.dp)) {
            Text(
                i.path.substringAfterLast('/').ifEmpty { i.path },
                style = TeType.body,
                color = TeColors.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Text(i.reason, style = TeType.label, color = TeColors.Dim, maxLines = 2, modifier = Modifier.weight(1f))
        }
    }
    if (issues.size > 30) TeLabel("+ ${issues.size - 30} more")
    Spacer(Modifier.height(14.dp))
}

@Composable
private fun ClashList(clashes: List<Clash>, choices: MutableMap<String, Choice>) {
    TeLabel("name taken · ${clashes.size}", color = TeColors.White)
    Spacer(Modifier.height(8.dp))
    val files = clashes.filter { !it.srcIsDir && !it.dstIsDir }
    val folders = clashes.filter { it.srcIsDir && it.dstIsDir }
    if (files.size > 1) ApplyAll("all files", listOf(Choice.KEEP_BOTH, Choice.SKIP, Choice.REPLACE)) { c -> files.forEach { choices[it.src] = c } }
    if (folders.size > 1) ApplyAll("all folders", listOf(Choice.MERGE, Choice.KEEP_BOTH, Choice.SKIP)) { c -> folders.forEach { choices[it.src] = c } }
    clashes.take(60).forEach { c ->
        Column(Modifier.padding(vertical = 6.dp)) {
            Text(
                (if (c.nested) "  └ " else "") + c.src.substringAfterLast('/'),
                style = TeType.body,
                color = TeColors.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val there = remember(c.dst) { java.io.File(c.dst) }
            val theirs = c.dst.substringAfterLast('/')
            TeLabel(
                buildString {
                    append("there: ")
                    if (!theirs.equals(c.src.substringAfterLast('/'), ignoreCase = false)) append("$theirs · ")
                    if (c.dstIsDir) append("folder") else {
                        append(Format.size(there.length()))
                        append(" vs ")
                        append(Format.size(java.io.File(c.src).length()))
                    }
                },
            )
            Spacer(Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                c.options.forEach { o -> Chip(o.label, choices[c.src] == o, if (o == Choice.REPLACE) TeColors.Signal else TeColors.White) { choices[c.src] = o } }
            }
        }
    }
    if (clashes.size > 60) TeLabel("+ ${clashes.size - 60} more: they follow “apply to all”, or keep both")
    if (clashes.any { choices[it.src] == Choice.REPLACE }) {
        Spacer(Modifier.height(8.dp))
        TeLabel("replaced files go to the trash, not away", color = TeColors.Signal)
    }
}

@Composable
internal fun ApplyAll(title: String, options: List<Choice>, onPick: (Choice) -> Unit) {
    Row(Modifier.padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        TeLabel(title, Modifier.width(88.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            options.forEach { o -> Chip(o.label, false, TeColors.Dim) { onPick(o) } }
        }
    }
}

@Composable
fun Chip(text: String, on: Boolean, color: Color, onClick: () -> Unit) {
    Box(
        Modifier
            .height(30.dp)
            .then(if (on) Modifier.background(color, TeShape) else Modifier.border(1.dp, TeColors.Line, TeShape))
            .quietClickable(onClick)
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) { TeLabel(text, color = if (on) TeColors.Black else color) }
}

// ------------------------------------------------------------ confirm, name, issues

@Composable
fun ConfirmPanel(title: String, lines: List<String>, action: String, danger: Boolean, onConfirm: () -> Unit, dismiss: String = "cancel", onDismiss: () -> Unit) {
    val accent = if (danger) TeColors.Signal else TeColors.White
    Panel(title, onDismiss, accent) {
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
            lines.take(40).forEach { Text(it, style = TeType.body, color = TeColors.White, modifier = Modifier.padding(vertical = 2.dp)) }
        }
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BigKey(action, accent, onConfirm, Modifier.weight(1f))
            BigKey(dismiss, TeColors.Dim, onDismiss, Modifier.weight(1f), filled = false)
        }
    }
}

@Composable
fun NamePanel(title: String, initial: String, onDone: (String) -> String?, onDismiss: () -> Unit, note: String? = null, number: Boolean = false) {
    // Select the name without its extension, so typing replaces just that.
    val stemEnd = Names.stem(initial).length
    var value by remember { mutableStateOf(TextFieldValue(initial, TextRange(0, stemEnd))) }
    var error by remember { mutableStateOf<String?>(null) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val submit = { error = onDone(value.text.trim()) }
    Panel(title, onDismiss) {
        BasicTextField(
            value = value,
            onValueChange = { value = it; error = null },
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(focus)
                .border(1.dp, if (error != null) TeColors.Signal else TeColors.Dim, TeShape)
                .padding(12.dp),
            singleLine = true,
            textStyle = TeType.input.copy(color = TeColors.White),
            cursorBrush = SolidColor(TeColors.White),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done, keyboardType = if (number) KeyboardType.Number else KeyboardType.Text),
            keyboardActions = KeyboardActions(onDone = { submit() }),
        )
        Spacer(Modifier.height(6.dp))
        TeLabel(error ?: note ?: " ", color = if (error != null) TeColors.Signal else TeColors.Dim)
        Spacer(Modifier.height(8.dp))
        BigKey("ok", TeColors.White, { submit() }, Modifier.fillMaxWidth())
    }
}

@Composable
fun IssuesPanel(title: String, issues: List<Issue>, onDismiss: () -> Unit) {
    Panel(title, onDismiss) {
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
            IssueList("details", issues, TeColors.Dim)
        }
    }
}

// ------------------------------------------------------------ info

@Composable
fun InfoPanel(item: Item, here: Boolean = false, onDismiss: () -> Unit) {
    val sides = LocalSides.current
    val totals = if (item.isDir) folderTotals(item) else emptyList()
    val known = totals.isNotEmpty() && totals.all { it != null }
    Panel(if (here) "this folder" else "info", onDismiss) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ItemIcon(item, LocalThumbnails.current, 48.dp)
            Spacer(Modifier.width(12.dp))
            Text(item.name, style = TeType.title, color = TeColors.White)
        }
        Spacer(Modifier.height(14.dp))
        InfoLine("type", if (item.isDir) "folder" else FileKind.of(item.name).name.lowercase() + (item.extension.takeIf { it.isNotEmpty() }?.let { " · .$it" } ?: ""))
        if (item.isDir) {
            InfoLine("size", if (known) Format.size(totals.sumOf { it!!.bytes }) else "measuring…")
            if (known) {
                val files = totals.sumOf { it!!.files }
                val folders = totals.sumOf { it!!.folders }
                InfoLine("holds", Format.count(files, "file") + " · " + Format.count(folders, "folder"))
            }
        } else {
            InfoLine("size", Format.size(item.size))
        }
        InfoLine("modified", Format.date(item.modified))
        InfoLine("created", item.created?.let(Format::date) ?: "not recorded by the file system")
        Spacer(Modifier.height(8.dp))
        item.copies.forEachIndexed { i, c ->
            Column(Modifier.padding(vertical = 4.dp)) {
                Row(verticalAlignment = Alignment.Top) {
                    SideMark(c.volume.kind, sides, Modifier.padding(top = 3.dp, end = 8.dp))
                    Text(c.path, style = TeType.label, color = TeColors.Dim, modifier = Modifier.weight(1f))
                    val t = totals.getOrNull(i)
                    if (item.copies.size > 1 && t != null) TeLabel(Format.size(t.bytes), Modifier.padding(start = 8.dp), color = sides.of(c.volume.kind))
                }
            }
        }
        if (item.copies.size > 1 && known) {
            // How the folder is spread over the sides, in the stepped style of the disks.
            val all = totals.sumOf { it!!.bytes }.coerceAtLeast(1)
            Spacer(Modifier.height(6.dp))
            androidx.compose.foundation.Canvas(Modifier.fillMaxWidth().height(10.dp)) {
                val blocks = 40
                val gap = 2.dp.toPx()
                val w = (size.width - gap * (blocks - 1)) / blocks
                val counts = dev.claudio.explore.domain.Blocks.split(totals.map { it!!.bytes }, all, blocks)
                var b = 0
                counts.forEachIndexed { i, n ->
                    repeat(n) {
                        drawRect(sides.of(item.copies[i].volume.kind), androidx.compose.ui.geometry.Offset(b * (w + gap), 0f), androidx.compose.ui.geometry.Size(w, size.height))
                        b++
                    }
                }
            }
        }
    }
}

@Composable
private fun InfoLine(k: String, v: String) {
    Row(Modifier.padding(vertical = 3.dp)) {
        TeLabel(k, Modifier.width(88.dp))
        Text(v, style = TeType.body, color = TeColors.White)
    }
}

// ------------------------------------------------------------ swap (⇄)

@Composable
fun SwapPanel(basket: List<String>, volumes: List<Volume>, onPick: (VolumeKind) -> Unit, onDismiss: () -> Unit) {
    val sides = LocalSides.current
    val holder = remember(volumes) { dev.claudio.explore.ops.Volumes(volumes) }
    val onSd = basket.count { holder.of(it)?.kind == VolumeKind.SD }
    val onInternal = basket.count { holder.of(it)?.kind == VolumeKind.INTERNAL }
    Panel("same folders, other side", onDismiss) {
        Text(
            "Every item goes to the same folder on the other side. What's already there stays put.",
            style = TeType.body,
            color = TeColors.Dim,
        )
        Spacer(Modifier.height(14.dp))
        if (volumes.any { it.kind == VolumeKind.SD }) {
            BigKey("all to sd card", sides.sd, { onPick(VolumeKind.SD) }, Modifier.fillMaxWidth(), sub = "${basket.size - onSd} to move · $onSd already there")
            Spacer(Modifier.height(8.dp))
        }
        BigKey("all to internal", sides.internal, { onPick(VolumeKind.INTERNAL) }, Modifier.fillMaxWidth(), sub = "${basket.size - onInternal} to move · $onInternal already there")
    }
}

// ------------------------------------------------------------ the batch list

@Composable
fun BasketPanel(paths: List<String>, volumes: List<Volume>, onRemove: (String) -> Unit, onDismiss: () -> Unit) {
    val sides = LocalSides.current
    val holder = remember(volumes) { dev.claudio.explore.ops.Volumes(volumes) }
    Panel("move batch · ${paths.size}", onDismiss) {
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
            paths.forEach { p ->
                Row(Modifier.fillMaxWidth().height(40.dp), verticalAlignment = Alignment.CenterVertically) {
                    holder.of(p)?.let { SideMark(it.kind, sides, Modifier.padding(end = 6.dp)) }
                    Column(Modifier.weight(1f)) {
                        Text(p.substringAfterLast('/'), style = TeType.body, color = TeColors.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(holder.of(p)?.relOf(p.substringBeforeLast('/'))?.ifEmpty { "/" } ?: p, style = TeType.label, color = TeColors.Dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Box(Modifier.size(40.dp).quietClickable { onRemove(p) }, contentAlignment = Alignment.Center) {
                        LineGlyph(IconPaths.K_CLOSE, color = TeColors.Dim, size = 12.dp)
                    }
                }
            }
        }
    }
}

// ------------------------------------------------------------ the ⋯ menu

@Composable
fun MorePanel(
    count: Int,
    hasFolders: Boolean,
    hasFiles: Boolean,
    singleZip: Boolean,
    onRename: () -> Unit,
    onShare: () -> Unit,
    onInfo: () -> Unit,
    onPin: () -> Unit,
    onZip: () -> Unit,
    onUnzip: () -> Unit,
    onVault: () -> Unit,
    onDismiss: () -> Unit,
) {
    Panel(Format.count(count, "item") + " selected", onDismiss) {
        val keys = buildList<Triple<String, String, () -> Unit>> {
            if (count == 1) add(Triple("rename", "M4,20h4l10,-10l-4,-4l-10,10z M13,7l4,4", onRename))
            if (hasFiles && !hasFolders) add(Triple("share", "M18,8a3,3 0 1 0 -0.01,0 M6,15a3,3 0 1 0 -0.01,0 M18,22a3,3 0 1 0 -0.01,0 M8.6,13.5l6.8,-4 M8.6,16.5l6.8,4", onShare))
            if (count == 1) add(Triple("info", "M12,3a9,9 0 1 0 0.01,0 M12,11v6 M12,7.5v0.5", onInfo))
            if (hasFolders && !hasFiles) add(Triple("pin", "M9,3h6l-1,6l4,3v2h-12v-2l4,-3z M12,14v7", onPin))
            add(Triple("zip", "M6,3h12v18h-12z M11,5h2 M11,8h2 M11,11h2 M10,14h4v4h-4z", onZip))
            if (singleZip) add(Triple("unzip", "M6,3h12v18h-12z M12,8v8 M9,13l3,3l3,-3", onUnzip))
            add(Triple("vault", "M4,4h16v16h-16z M12,9a3,3 0 1 0 0.01,0 M12,12l2,-2 M17,8v8 M6,20v2 M18,20v2", onVault))
        }
        keys.chunked(3).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 8.dp)) {
                row.forEach { (label, glyph, action) ->
                    Column(
                        Modifier.weight(1f).height(72.dp).border(1.dp, TeColors.Line, TeShape).quietClickable(action),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        LineGlyph(glyph, size = 22.dp)
                        Spacer(Modifier.height(8.dp))
                        TeLabel(label, color = TeColors.White)
                    }
                }
                repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

// ------------------------------------------------------------ view options

@Composable
fun ViewPanel(options: ViewOptions, isLocal: Boolean, onChange: (ViewOptions) -> Unit, onDismiss: () -> Unit) {
    Panel("view · this folder", onDismiss) {
        TeLabel(if (isLocal) "own view: kept until the next global change" else "following the global view: a change here is for this folder only")
        Spacer(Modifier.height(12.dp))
        ViewOptionsEditor(options, onChange)
    }
}

/** Sort key and direction, list or grid, hidden files. Shared by the folder menu and settings. */
@Composable
fun ViewOptionsEditor(options: ViewOptions, onChange: (ViewOptions) -> Unit) {
    TeLabel("sort by")
    Spacer(Modifier.height(6.dp))
    SortKey.entries.forEach { k ->
        val on = options.sort == k
        Row(
            Modifier
                .fillMaxWidth()
                .height(40.dp)
                .quietClickable { onChange(if (on) options.copy(ascending = !options.ascending) else options.copy(sort = k, ascending = k == SortKey.NAME || k == SortKey.EXTENSION)) },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(14.dp).border(1.dp, if (on) TeColors.White else TeColors.Dim, TeShape).padding(3.dp).then(if (on) Modifier.background(TeColors.White) else Modifier))
            Spacer(Modifier.width(12.dp))
            Text(k.label, style = TeType.input, color = if (on) TeColors.White else TeColors.Dim, modifier = Modifier.weight(1f))
            if (on) {
                LineGlyph(if (options.ascending) IconPaths.K_UP else IconPaths.K_DOWN, size = 16.dp)
                Spacer(Modifier.width(6.dp))
                TeLabel(directionLabel(k, options.ascending), color = TeColors.White)
            }
        }
    }
    Spacer(Modifier.height(12.dp))
    TeLabel("show as")
    Spacer(Modifier.height(6.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ShowAs("list", IconPaths.LIST, !options.grid, Modifier.weight(1f)) { onChange(options.copy(grid = false)) }
        ShowAs("grid", IconPaths.GRID, options.grid, Modifier.weight(1f)) { onChange(options.copy(grid = true)) }
    }
    Spacer(Modifier.height(12.dp))
    Row(
        Modifier.fillMaxWidth().height(40.dp).quietClickable { onChange(options.copy(showHidden = !options.showHidden)) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(16.dp).border(1.dp, TeColors.White, TeShape), contentAlignment = Alignment.Center) {
            if (options.showHidden) androidx.compose.foundation.Canvas(Modifier.size(12.dp)) { strokeGlyph("M5,12l4,4l10,-10", TeColors.White, 3f) }
        }
        Spacer(Modifier.width(12.dp))
        Text("show hidden files and folders", style = TeType.input, color = TeColors.White)
    }
}

private fun directionLabel(k: SortKey, asc: Boolean) = when (k) {
    SortKey.NAME, SortKey.EXTENSION -> if (asc) "a → z" else "z → a"
    SortKey.SIZE -> if (asc) "small first" else "big first"
    SortKey.CREATED, SortKey.MODIFIED -> if (asc) "old first" else "new first"
}

@Composable
private fun ShowAs(label: String, glyph: String, on: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Row(
        modifier
            .height(48.dp)
            .then(if (on) Modifier.background(TeColors.White, TeShape) else Modifier.border(1.dp, TeColors.Line, TeShape))
            .quietClickable(onClick),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        LineGlyph(glyph, color = if (on) TeColors.Black else TeColors.White, size = 18.dp)
        Spacer(Modifier.width(10.dp))
        TeLabel(label, color = if (on) TeColors.Black else TeColors.White)
    }
}
