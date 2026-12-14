package dev.claudio.explore.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.claudio.design.PlayGlyph
import dev.claudio.design.TeColors
import dev.claudio.design.TeLabel
import dev.claudio.design.TeShape
import dev.claudio.design.TeType
import dev.claudio.design.quietClickable
import dev.claudio.explore.data.MacroEntity
import dev.claudio.explore.macro.Answers
import dev.claudio.explore.macro.GAction
import dev.claudio.explore.macro.GFilters
import dev.claudio.explore.macro.GMacro
import dev.claudio.explore.macro.GPhase
import dev.claudio.explore.macro.GSort
import dev.claudio.explore.macro.GVerb
import dev.claudio.explore.macro.Graph
import dev.claudio.explore.macro.MPath
import dev.claudio.explore.macro.MacroClash
import dev.claudio.explore.macro.Parser
import dev.claudio.explore.macro.Pattern
import dev.claudio.explore.macro.PlanStep
import dev.claudio.explore.macro.RunRecord
import dev.claudio.explore.macro.Trigger
import dev.claudio.explore.macro.Triggers
import dev.claudio.explore.ops.Choice

// ------------------------------------------------------------ icons

/** The icons a macro can wear: a colored tile with a black glyph, like the pads. */
enum class MacroIcon(val color: Color, val glyph: String, val evenOdd: Boolean = true) {
    SHELL(Color(0xFFE6E6E6), "M6,8.4l1.3,-1.3l4.9,4.9l-4.9,4.9l-1.3,-1.3l3.6,-3.6z M12.6,15.4h5.6v1.9h-5.6z"),
    PHOTO(Color(0xFFFFD400), IconPaths.G_PICTURES),
    CAMERA(Color(0xFFFFD400), IconPaths.G_CAMERA),
    DOWNLOAD(Color(0xFF00B4FF), IconPaths.G_DOWNLOAD),
    DOCS(Color(0xFF00B4FF), IconPaths.G_DOCUMENTS),
    MUSIC(Color(0xFF2EE66B), IconPaths.G_MUSIC),
    MOVIE(Color(0xFF2EE66B), IconPaths.G_MOVIES),
    BOLT(Color(0xFFFF4F00), "M13.4,5l-6,8.4h4.2l-1.2,6.6l6.2,-8.8h-4.3z"),
    BROOM(Color(0xFFFF4F00), "M15.6,5l1.4,1.4l-3.6,3.6l1.2,1.2l-1.1,1.1l-4.9,-0.1l3.1,-3.1z M8,13.6h5.4l-0.6,5.4h-7.6z"),
    CLOCK(Color(0xFFE6E6E6), IconPaths.G_CLOCK),
    HEART(Color(0xFFFF4F7B), "M12,18.8l-5.3,-5.2a3.4,3.4 0 0 1 4.8,-4.8l0.5,0.5l0.5,-0.5a3.4,3.4 0 0 1 4.8,4.8z"),
    STAR(Color(0xFFFFD400), "M12,5.6L13.7,10.2L18.6,10.4L14.7,13.4L16.1,18.1L12,15.4L7.9,18.1L9.3,13.4L5.4,10.4L10.3,10.2Z"),
    SUN(
        Color(0xFFFF9500),
        "M12,9.2a3.3,3.3 0 1 1 -0.01,0z M11.2,4.6h1.6v2.4h-1.6z M11.2,18h1.6v2.4h-1.6z M4.1,11.7h2.4v1.6h-2.4z M17.5,11.7h2.4v1.6h-2.4z " +
            "M15.9,7.5l1.1,1.1l-1.1,1.1l-1.1,-1.1z M15.9,15.3l1.1,1.1l-1.1,1.1l-1.1,-1.1z M8.1,15.3l1.1,1.1l-1.1,1.1l-1.1,-1.1z M8.1,7.5l1.1,1.1l-1.1,1.1l-1.1,-1.1z",
    ),
    MOON(Color(0xFFB9C7FF), "M14.2,5.8a6.6,6.6 0 1 0 4.6,10.6a5.4,5.4 0 0 1 -4.6,-10.6z"),
    BRIEFCASE(Color(0xFFC8955A), "M4.8,9.2h14.4v9.6h-14.4z M9.4,9.2v-2.6h5.2v2.6h-1.5v-1.2h-2.2v1.2z M4.8,12.9h14.4v1.2h-14.4z"),
    CLOUD(Color(0xFF00B4FF), "M8.2,17.8a3.2,3.2 0 0 1 -0.3,-6.4a4.3,4.3 0 0 1 8.3,-0.9a3.7,3.7 0 0 1 0.4,7.3z", evenOdd = false),
    FLAG(Color(0xFF2EE66B), "M6.6,4.8h1.6v15h-1.6z M8.2,5.6h9.6l-2.2,3.4l2.2,3.4h-9.6z"),
    ;

    companion object {
        fun of(name: String) = entries.firstOrNull { it.name == name } ?: SHELL
    }
}

@Composable
fun MacroTile(icon: MacroIcon, modifier: Modifier = Modifier, size: Dp = 32.dp) {
    Canvas(modifier.size(size)) {
        drawGlyph(IconPaths.TILE, icon.color)
        scale(0.78f, 0.78f, pivot = Offset(this.size.width / 2, this.size.height * 0.52f)) {
            drawGlyph(icon.glyph, Color.Black, evenOdd = icon.evenOdd)
        }
    }
}

/** The toolbar key that makes a new macro: a terminal window with a prompt. */
const val K_MACRO = "M3,5h18v14h-18z M6.5,9.5l3,2.5l-3,2.5 M11.5,15h5"

// ------------------------------------------------------------ home screen

/** The macros under the pins: icon, name, what it does, ▶ (✕ while it runs). */
@Composable
fun MacroSection(
    macros: List<MacroEntity>,
    runningId: Long?,
    onRun: (MacroEntity) -> Unit,
    onStop: () -> Unit,
    onEdit: (MacroEntity) -> Unit,
) {
    if (macros.isEmpty()) return
    Section("macros")
    macros.forEach { m ->
        val running = runningId == m.id
        val summary = remember(m.script, m.description) { m.description.ifBlank { describeScript(m.script) } }
        Row(
            Modifier.fillMaxWidth().height(56.dp).quietClickable { onEdit(m) },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MacroTile(MacroIcon.of(m.icon), size = 32.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(m.name, style = TeType.body, color = TeColors.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val auto = remember(m.triggers) { Triggers.summary(Triggers.decode(m.triggers)) }
                Text(
                    when {
                        running -> "running…"
                        auto != null -> "$auto · $summary"
                        else -> summary
                    },
                    style = TeType.label,
                    color = if (running) TeColors.Signal else TeColors.Dim,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Box(
                Modifier
                    .size(44.dp)
                    .border(1.dp, if (running) TeColors.Signal else TeColors.Line, TeShape)
                    .quietClickable { if (running) onStop() else onRun(m) },
                contentAlignment = Alignment.Center,
            ) {
                if (running) LineGlyph(IconPaths.K_CLOSE, color = TeColors.Signal, size = 16.dp)
                else PlayGlyph(size = 16.dp)
            }
        }
    }
}

/** What a macro does, in one line, from its script: used when the user wrote no description. */
fun describeScript(script: String): String = Graph.fromScript(script)?.let(::describeGraph) ?: "script · ${script.lines().count { it.isNotBlank() && !it.trimStart().startsWith("#") }} lines"

fun describeGraph(g: GMacro): String {
    val actions = g.phases.flatMap { it.actions }
    return when {
        actions.isEmpty() -> "empty"
        actions.size == 1 -> Graph.describe(actions[0])
        else -> Graph.describe(actions[0]) + " · +${actions.size - 1}"
    }
}

/** A macro the app was killed in: put it all back, or keep what it did. */
@Composable
fun MacroRunBanner(r: RunRecord, onPutBack: () -> Unit, onKeep: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 8.dp).border(1.dp, TeColors.Signal, TeShape).padding(12.dp)) {
        TeLabel("interrupted macro: ${r.name}", color = TeColors.Signal)
        Spacer(Modifier.height(4.dp))
        Text(
            "Explore stopped while this macro ran. Nothing was lost: put everything back as it was before the macro, or keep what it did so far.",
            style = TeType.body,
            color = TeColors.Dim,
        )
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            dev.claudio.design.TeButton("put back", onPutBack)
            dev.claudio.design.TeButton("keep", onKeep, color = TeColors.Dim)
        }
    }
}

/** Replaces the toolbar while picking what a macro leaves out. */
@Composable
fun ExceptBar(count: Int, onDone: () -> Unit) {
    Column(Modifier.fillMaxWidth().background(TeColors.Black)) {
        Spacer(Modifier.fillMaxWidth().height(1.dp).background(TeColors.Signal))
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                TeLabel("leave out · $count", color = TeColors.Signal)
                Text("tap files · hold folders", style = TeType.body, color = TeColors.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            BigKey("done", TeColors.White, onDone)
        }
    }
}

/** Replaces the toolbar while browsing for a macro's folder. */
@Composable
fun PickBar(label: String, where: String, onSelect: () -> Unit, onCancel: () -> Unit) {
    Column(Modifier.fillMaxWidth().background(TeColors.Black)) {
        Spacer(Modifier.fillMaxWidth().height(1.dp).background(TeColors.Signal))
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                TeLabel(label, color = TeColors.Signal)
                Text(where, style = TeType.body, color = TeColors.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            TeLabel("cancel", Modifier.quietClickable(onCancel).padding(12.dp), color = TeColors.Dim)
            BigKey("select here", TeColors.White, onSelect)
        }
    }
}

// ------------------------------------------------------------ editor

@Composable
fun MacroEditor(vm: ExploreViewModel) {
    val m = vm.macros
    val d = m.draft.collectAsState().value ?: return
    Column(Modifier.fillMaxSize()) {
        ScreenTitle(if (d.id == null) "new macro" else "macro", { m.back() }) {
            if (d.id != null) TeLabel("delete", Modifier.quietClickable { m.delete() }.padding(12.dp), color = TeColors.Signal)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            MacroTile(MacroIcon.of(d.icon), size = 40.dp)
            Spacer(Modifier.width(12.dp))
            Field(d.name, { v -> m.update { it.copy(name = v) } }, "name", Modifier.weight(1f), TeType.title)
        }
        Spacer(Modifier.height(6.dp))
        // Left empty, the description is written from what the macro does.
        val auto = remember(d.script, d.graph, d.mode) {
            val g = d.graph.takeIf { d.mode == EditMode.BLOCKS }
            when {
                g != null && g.phases.any { it.actions.isNotEmpty() } -> describeGraph(g)
                g == null && d.script.isNotBlank() -> describeScript(d.script)
                else -> "what it does"
            }
        }
        Field(d.description, { v -> m.update { it.copy(description = v) } }, auto, Modifier.fillMaxWidth(), TeType.body, singleLine = false)
        Spacer(Modifier.height(10.dp))
        TeLabel("icons")
        Spacer(Modifier.height(4.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MacroIcon.entries.forEach { icon ->
                Box(
                    Modifier
                        .border(1.dp, if (icon.name == d.icon) TeColors.White else Color.Transparent, TeShape)
                        .quietClickable { m.update { it.copy(icon = icon.name) } }
                        .padding(4.dp),
                ) { MacroTile(icon, size = 28.dp) }
            }
        }
        Spacer(Modifier.height(12.dp))
        TeLabel("runs on its own")
        Spacer(Modifier.height(4.dp))
        Row(
            Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (d.triggers.isEmpty()) TeLabel("only by hand", color = TeColors.Faint)
            d.triggers.forEach { t ->
                TriggerChip(
                    t,
                    onEdit = when (t) {
                        is Trigger.Daily -> { { m.editTime(t) } }
                        is Trigger.Fills -> { { m.editFill(t) } }
                        else -> null
                    },
                    onRemove = { m.removeTrigger(t) },
                )
            }
            Chip("+ when", false, TeColors.White) { m.newTrigger() }
        }
        Spacer(Modifier.height(12.dp))
        TeLabel("create using…")
        Spacer(Modifier.height(4.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Chip("blocks", d.mode == EditMode.BLOCKS, TeColors.White) { m.setMode(EditMode.BLOCKS) }
            Chip("script", d.mode == EditMode.SCRIPT, TeColors.White) { m.setMode(EditMode.SCRIPT) }
            Spacer(Modifier.weight(1f))
            if (d.mode == EditMode.SCRIPT) TeLabel(d.error?.toString() ?: "ok", color = if (d.error != null) TeColors.Signal else TeColors.Clear, modifier = Modifier.weight(2f, fill = false))
        }
        Spacer(Modifier.height(8.dp))
        Box(Modifier.weight(1f)) {
            when (d.mode) {
                EditMode.BLOCKS -> Blocks(m, d.graph ?: GMacro())
                else -> ScriptPane(vm, d.script)
            }
        }
        Row(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BigKey("preview", TeColors.White, { m.preview() }, Modifier.weight(1f), filled = false, sub = "nothing changes")
            BigKey("save", TeColors.White, { m.save() }, Modifier.weight(1f))
        }
    }
}

/** One trigger in the editor: tap to change it (time, folder), ✕ to take it away. */
@Composable
private fun TriggerChip(t: Trigger, onEdit: (() -> Unit)?, onRemove: () -> Unit) {
    Row(
        Modifier.height(30.dp).border(1.dp, TeColors.Clear, TeShape),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TeLabel(
            Triggers.short(t),
            Modifier.then(if (onEdit != null) Modifier.quietClickable(onEdit) else Modifier).padding(start = 10.dp, end = 6.dp),
            color = TeColors.Clear,
        )
        Box(Modifier.fillMaxHeight().quietClickable(onRemove).padding(horizontal = 8.dp), contentAlignment = Alignment.Center) {
            LineGlyph(IconPaths.K_CLOSE, color = TeColors.Clear, size = 10.dp)
        }
    }
}

@Composable
private fun Field(
    value: String,
    onChange: (String) -> Unit,
    hint: String,
    modifier: Modifier = Modifier,
    style: androidx.compose.ui.text.TextStyle = TeType.body,
    numeric: Boolean = false,
    singleLine: Boolean = true,
) {
    Box(modifier.border(1.dp, TeColors.Line, TeShape).padding(horizontal = 10.dp, vertical = 8.dp)) {
        if (value.isEmpty()) Text(hint, style = style, color = TeColors.Faint, maxLines = 2, overflow = TextOverflow.Ellipsis)
        BasicTextField(
            value,
            onChange,
            singleLine = singleLine,
            maxLines = if (singleLine) 1 else 3,
            textStyle = style.copy(color = TeColors.White),
            cursorBrush = SolidColor(TeColors.White),
            keyboardOptions = KeyboardOptions(
                keyboardType = if (numeric) KeyboardType.Decimal else KeyboardType.Text,
                capitalization = KeyboardCapitalization.None,
                autoCorrectEnabled = false,
            ),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun ScriptPane(vm: ExploreViewModel, script: String) {
    val context = LocalContext.current
    Column(Modifier.fillMaxSize()) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BigKey("copy instructions", TeColors.White, {
                val text = Manual.text(context)
                (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Explore macros", text))
                vm.notify("instructions copied: paste them to an AI, then say what to automate")
            }, Modifier.weight(1f), sub = "for an AI assistant")
            BigKey("open instructions", TeColors.Dim, { vm.show(Screen.MANUAL) }, Modifier.weight(1f), filled = false, sub = "read them here")
        }
        Spacer(Modifier.height(8.dp))
        Box(
            Modifier.fillMaxWidth().weight(1f).imePadding().border(1.dp, TeColors.Line, TeShape).verticalScroll(rememberScrollState()).padding(10.dp),
        ) {
            if (script.isEmpty()) Text("# paste or write the macro here\nmove \"internal:Download/*\" where type image to \"sd:Pictures\"", style = TeType.body.copy(fontSize = 12.sp), color = TeColors.Faint)
            BasicTextField(
                script,
                { vm.macros.setScript(it) },
                textStyle = TeType.body.copy(fontSize = 12.sp, color = TeColors.White),
                cursorBrush = SolidColor(TeColors.White),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Ascii),
                modifier = Modifier.fillMaxWidth().heightIn(min = 300.dp),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Blocks(m: MacroModel, g: GMacro) {
    var adding by remember { mutableStateOf<Int?>(null) }
    fun setPhases(p: List<GPhase>) = m.setGraph(g.copy(phases = p))
    LazyColumn(Modifier.fillMaxSize(), state = m.listState) {
        g.phases.forEachIndexed { pi, phase ->
            item(key = "phase-$pi") {
                Row(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("${pi + 1}", style = TeType.display, color = TeColors.White)
                    Spacer(Modifier.width(10.dp))
                    Field(phase.name, { v -> setPhases(g.phases.mapIndexed { i, p -> if (i == pi) p.copy(name = v) else p }) }, "phase ${pi + 1}", Modifier.weight(1f), TeType.label)
                    if (g.phases.size > 1) {
                        Box(Modifier.size(36.dp).quietClickable { setPhases(g.phases.filterIndexed { i, _ -> i != pi }) }, contentAlignment = Alignment.Center) {
                            LineGlyph(IconPaths.K_CLOSE, color = TeColors.Dim, size = 12.dp)
                        }
                    }
                }
                if (pi == 0 && g.phases.size > 1) TeLabel("each phase is planned and asked about at the start, then runs on its own")
            }
            phase.actions.forEachIndexed { ai, a ->
                item(key = "a-$pi-$ai") {
                    ActionCard(m, pi, ai, a, phase.actions.size, canPrev = pi > 0)
                }
            }
            item(key = "add-$pi") {
                if (adding == pi) {
                    FlowRow(Modifier.padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        GVerb.entries.forEach { v ->
                            Chip(v.label, false, if (v == GVerb.TRASH) TeColors.Signal else TeColors.White) {
                                val fresh = GAction(v, fromPrev = pi > 0 && v == GVerb.RENAME)
                                setPhases(g.phases.mapIndexed { i, p -> if (i == pi) p.copy(actions = p.actions + fresh) else p })
                                adding = null
                            }
                        }
                        Chip("cancel", false, TeColors.Dim) { adding = null }
                    }
                } else {
                    TeLabel("+ add action", Modifier.quietClickable { adding = pi }.padding(vertical = 10.dp), color = TeColors.White)
                }
                Spacer(Modifier.fillMaxWidth().height(1.dp).background(TeColors.Line))
            }
        }
        item(key = "add-phase") {
            TeLabel("+ add phase", Modifier.quietClickable { setPhases(g.phases + GPhase()) }.padding(vertical = 14.dp), color = TeColors.White)
            if (g.phases.size == 1) TeLabel("a later phase can work on what the one before did")
            Spacer(Modifier.height(24.dp))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ActionCard(m: MacroModel, pi: Int, ai: Int, a: GAction, count: Int, canPrev: Boolean) {
    var more by remember { mutableStateOf(!a.filters.copy(types = emptySet()).isEmpty) }
    val change = { f: (GAction) -> GAction -> m.changeAction(pi, ai, f) }
    fun moveBy(delta: Int) {
        val g = m.draft.value?.graph ?: return
        val list = g.phases[pi].actions.toMutableList()
        val j = ai + delta
        if (j !in list.indices) return
        list[ai] = list[j].also { list[j] = list[ai] }
        m.setGraph(g.copy(phases = g.phases.mapIndexed { i, p -> if (i == pi) p.copy(actions = list) else p }))
    }
    val accent = if (a.verb == GVerb.TRASH) TeColors.Signal else TeColors.White
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp).border(1.dp, TeColors.Line, TeShape).padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(a.verb.label.uppercase(), style = TeType.title, color = accent, modifier = Modifier.weight(1f))
            if (ai > 0) Box(Modifier.size(32.dp).quietClickable { moveBy(-1) }, contentAlignment = Alignment.Center) { LineGlyph(IconPaths.K_UP, color = TeColors.Dim, size = 14.dp) }
            if (ai < count - 1) Box(Modifier.size(32.dp).quietClickable { moveBy(1) }, contentAlignment = Alignment.Center) { LineGlyph(IconPaths.K_DOWN, color = TeColors.Dim, size = 14.dp) }
            Box(
                Modifier.size(32.dp).quietClickable {
                    val g = m.draft.value?.graph ?: return@quietClickable
                    m.setGraph(g.copy(phases = g.phases.mapIndexed { i, p -> if (i == pi) p.copy(actions = p.actions.filterIndexed { j, _ -> j != ai }) else p }))
                },
                contentAlignment = Alignment.Center,
            ) { LineGlyph(IconPaths.K_CLOSE, color = TeColors.Dim, size = 12.dp) }
        }
        Text(Graph.describe(a), style = TeType.label.copy(letterSpacing = 0.5.sp), color = TeColors.Dim)
        a.missing()?.let { TeLabel(it, color = TeColors.Signal) }
        Spacer(Modifier.height(10.dp))

        if (a.verb != GVerb.MKDIR) {
            TeLabel("from")
            Spacer(Modifier.height(4.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                PathKey(a.from.takeIf { !a.fromPrev }, "pick folder", needed = !a.fromPrev) { m.pick(Pick(pi, ai, source = true)) }
                if (canPrev) Chip("previous phase", a.fromPrev, TeColors.White) { change { it.copy(fromPrev = !it.fromPrev, from = if (!it.fromPrev) null else it.from) } }
                if (!a.fromPrev) Chip("+ subfolders", a.deep, TeColors.White) { change { it.copy(deep = !it.deep) } }
            }
            if (!a.fromPrev && a.from != null) {
                Spacer(Modifier.height(10.dp))
                TeLabel("except")
                Spacer(Modifier.height(4.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    a.except.forEach { p ->
                        Row(
                            Modifier.height(30.dp).border(1.dp, TeColors.Signal, TeShape).quietClickable { m.removeExcept(pi, ai, p) }.padding(start = 10.dp, end = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            TeLabel(exceptLabel(a.from, p), color = TeColors.White)
                            Spacer(Modifier.width(8.dp))
                            LineGlyph(IconPaths.K_CLOSE, color = TeColors.Dim, size = 10.dp)
                        }
                    }
                    PathKey(null, if (a.except.isEmpty()) "+ leave something out" else "+ more", needed = false) { m.pick(Pick(pi, ai, source = false, except = true)) }
                }
            }
            Spacer(Modifier.height(10.dp))
            TeLabel("which files")
            Spacer(Modifier.height(4.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Chip("all", a.filters.types.isEmpty(), TeColors.White) { change { it.copy(filters = it.filters.copy(types = emptySet())) } }
                Parser.TYPES.forEach { t ->
                    Chip("${t}s", t in a.filters.types, TeColors.White) {
                        change { x -> x.copy(filters = x.filters.copy(types = if (t in x.filters.types) x.filters.types - t else x.filters.types + t)) }
                    }
                }
                Chip(if (more) "− less" else "+ more", false, TeColors.Dim) { more = !more }
            }
            if (more) FilterFields(a.filters) { f -> change { it.copy(filters = f) } }
        }

        when (a.verb) {
            GVerb.MOVE, GVerb.COPY -> {
                Spacer(Modifier.height(10.dp))
                TeLabel("to")
                Spacer(Modifier.height(4.dp))
                PathKey(a.to, "pick folder") { m.pick(Pick(pi, ai, source = false)) }
                Spacer(Modifier.height(8.dp))
                TeLabel("sort into folders")
                Spacer(Modifier.height(4.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    GSort.entries.forEach { s -> Chip(s.label, a.sort == s, TeColors.White) { change { it.copy(sort = s) } } }
                }
            }
            GVerb.RENAME -> {
                Spacer(Modifier.height(10.dp))
                TeLabel("new name")
                Spacer(Modifier.height(4.dp))
                Field(a.pattern, { v -> change { it.copy(pattern = v) } }, "tap the pieces below")
                Spacer(Modifier.height(6.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(
                        "date taken" to "{taken:YYYY-MM-DD}",
                        "DD-MM-YYYY" to "{taken:DD-MM-YYYY}",
                        "time" to "{taken:HH-mm-ss}",
                        "counter" to "{n:3}",
                        "original name" to "{name}",
                        "folder" to "{parent}",
                        "_" to "_",
                        "-" to "-",
                    ).forEach { (label, token) -> Chip(label, false, TeColors.White) { change { it.copy(pattern = it.pattern + token) } } }
                    if (a.pattern.isNotEmpty()) Chip("⌫", false, TeColors.Dim) {
                        change { x ->
                            val p = x.pattern
                            x.copy(pattern = if (p.endsWith("}")) p.substring(0, p.lastIndexOf('{').coerceAtLeast(0)) else p.dropLast(1))
                        }
                    }
                }
                if (a.pattern.isNotBlank()) {
                    val example = remember(a.pattern) {
                        runCatching {
                            Pattern.check(a.pattern, 1)
                            Pattern.renamed(a.pattern, Pattern.Facts("IMG_20260714_183012.jpg", "Camera", System.currentTimeMillis(), { 1_784_046_612_000L }, System.currentTimeMillis(), 1))
                        }.getOrElse { (it as? dev.claudio.explore.macro.ScriptError)?.message ?: "?" }
                    }
                    Spacer(Modifier.height(6.dp))
                    TeLabel("example: $example", color = TeColors.Clear)
                    TeLabel("extension stays · same names get (1)")
                }
            }
            GVerb.MKDIR -> {
                TeLabel("in")
                Spacer(Modifier.height(4.dp))
                PathKey(a.to?.let { MPath(it.side, it.segments.dropLast(1)) }, "pick folder") { m.pick(Pick(pi, ai, source = false)) }
                Spacer(Modifier.height(8.dp))
                TeLabel("name")
                Spacer(Modifier.height(4.dp))
                Field(a.to?.segments?.lastOrNull() ?: "", { v ->
                    change { x -> x.to?.let { x.copy(to = MPath(it.side, it.segments.dropLast(1) + v.replace("/", ""))) } ?: x }
                }, "pick the folder first")
            }
            GVerb.TRASH -> {
                Spacer(Modifier.height(8.dp))
                TeLabel("they stay 30 days in the trash · a stop puts them back", color = TeColors.Dim)
            }
        }
    }
}

/** An excluded item, as a path inside the action's source folder when it is in it. */
private fun exceptLabel(from: MPath, p: MPath): String {
    val inside = p.segments.size > from.segments.size &&
        p.segments.take(from.segments.size).map { it.lowercase() } == from.segments.map { it.lowercase() }
    return if (inside) p.segments.drop(from.segments.size).joinToString("/") else Graph.show(p)
}

@Composable
private fun PathKey(path: MPath?, empty: String, needed: Boolean = true, onClick: () -> Unit) {
    val color = when {
        path != null -> TeColors.White
        needed -> TeColors.Signal
        else -> TeColors.Dim
    }
    Box(
        Modifier
            .height(30.dp)
            .border(1.dp, if (path == null && !needed) TeColors.Line else color, TeShape)
            .quietClickable(onClick)
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) { TeLabel(path?.let(Graph::show) ?: empty, color = color) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FilterFields(f: GFilters, onChange: (GFilters) -> Unit) {
    fun num(v: Number?) = v?.let { if (it is Double && it == Math.floor(it)) it.toLong().toString() else it.toString() } ?: ""
    Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Labeled("extensions", Modifier.weight(1f)) {
                Field(f.exts.joinToString(", "), { v -> onChange(f.copy(exts = v.split(',', ' ').map { it.trim().removePrefix(".").lowercase() }.filter { it.isNotEmpty() })) }, "pdf, docx")
            }
            Labeled("name has", Modifier.weight(1f)) {
                Field(f.nameHas, { v -> onChange(f.copy(nameHas = v.replace("*", "").replace("?", ""))) }, "IMG_")
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Labeled("older than (days)", Modifier.weight(1f)) {
                Field(num(f.olderDays), { v -> onChange(f.copy(olderDays = v.toIntOrNull()?.takeIf { it > 0 })) }, "—", numeric = true)
            }
            Labeled("newer than (days)", Modifier.weight(1f)) {
                Field(num(f.newerDays), { v -> onChange(f.copy(newerDays = v.toIntOrNull()?.takeIf { it > 0 })) }, "—", numeric = true)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Labeled("bigger than (MB)", Modifier.weight(1f)) {
                Field(num(f.biggerMb), { v -> onChange(f.copy(biggerMb = v.replace(',', '.').toDoubleOrNull()?.takeIf { it > 0 })) }, "—", numeric = true)
            }
            Labeled("smaller than (MB)", Modifier.weight(1f)) {
                Field(num(f.smallerMb), { v -> onChange(f.copy(smallerMb = v.replace(',', '.').toDoubleOrNull()?.takeIf { it > 0 })) }, "—", numeric = true)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Chip("files only", f.filesOnly, TeColors.White) { onChange(f.copy(filesOnly = !f.filesOnly)) }
            Spacer(Modifier.width(8.dp))
            TeLabel("skip folders")
        }
    }
}

@Composable
private fun Labeled(label: String, modifier: Modifier, content: @Composable () -> Unit) {
    Column(modifier) {
        TeLabel(label)
        Spacer(Modifier.height(3.dp))
        content()
    }
}

// ------------------------------------------------------------ review

/** A macro's plan: what each phase does, and every question, asked once. */
@Composable
fun MacroReviewPanel(p: Prompt.MacroReview) {
    val plan = p.plan
    val choices = remember(plan) { mutableStateMapOf<String, Choice>().apply { plan.clashes.forEach { put(it.key, it.options.first()) } } }
    val danger = plan.noSpace.isNotEmpty() || plan.warnings.isNotEmpty()
    Panel(p.title, p.onClose, accent = if (danger) TeColors.Signal else TeColors.White) {
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
            if (plan.noSpace.isNotEmpty()) IssueList("not enough space", plan.noSpace, TeColors.Signal)
            if (plan.warnings.isNotEmpty()) IssueList("protected: will go anyway if you confirm", plan.warnings, TeColors.Signal)
            if (plan.blocked.isNotEmpty()) IssueList("won't be touched", plan.blocked, TeColors.Dim)
            if (plan.clashes.isNotEmpty()) MacroClashList(plan.clashes, choices)
            plan.phases.forEachIndexed { i, ph ->
                if (ph.steps.isEmpty() && plan.phases.size == 1) return@forEachIndexed
                TeLabel(if (plan.phases.size > 1) "${i + 1} · ${ph.name}" else "will do", color = TeColors.White)
                Spacer(Modifier.height(4.dp))
                if (ph.steps.isEmpty()) TeLabel("nothing")
                ph.steps.take(40).forEach { s -> Text(stepLine(s), style = TeType.body.copy(fontSize = 12.sp), color = TeColors.Dim, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                if (ph.steps.size > 40) TeLabel("+ ${ph.steps.size - 40} more")
                Spacer(Modifier.height(12.dp))
            }
            plan.stopped?.let { TeLabel("then stops: $it", color = TeColors.Signal); Spacer(Modifier.height(12.dp)) }
            if (plan.steps == 0) TeLabel("nothing to do now")
        }
        Spacer(Modifier.height(12.dp))
        if (p.canRun) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BigKey(
                    if (plan.warnings.isNotEmpty()) "run anyway" else "run",
                    if (plan.warnings.isNotEmpty()) TeColors.Signal else TeColors.White,
                    { p.onRun(Answers(choices.toMap(), plan.warnings.map { it.path }.toSet())) },
                    Modifier.weight(1f),
                    sub = "✕ puts everything back",
                )
                BigKey("cancel", TeColors.Dim, p.onClose, Modifier.weight(1f), filled = false)
            }
        } else {
            BigKey("close", TeColors.Dim, p.onClose, Modifier.fillMaxWidth(), filled = false)
        }
    }
}

private fun short(path: String) = path.substringAfterLast('/')

private fun stepLine(s: PlanStep): String = when (s) {
    is PlanStep.Transfer -> {
        val dests = s.entries.map { it.dstDir }.distinct()
        "${s.label}: " + s.entries.take(3).joinToString(", ") { short(it.src) } + (if (s.entries.size > 3) "…" else "") +
            " → " + (if (dests.size == 1) dests[0].substringAfterLast('/') else "${dests.size} folders")
    }
    is PlanStep.Trash -> "${s.label}: " + s.paths.take(3).joinToString(", ") { short(it) } + if (s.paths.size > 3) "…" else ""
    is PlanStep.Rename -> s.label
    is PlanStep.Mkdir -> s.label
}

@Composable
private fun MacroClashList(clashes: List<MacroClash>, choices: MutableMap<String, Choice>) {
    TeLabel("name taken · ${clashes.size}", color = TeColors.White)
    Spacer(Modifier.height(8.dp))
    val files = clashes.filter { !it.clash.srcIsDir && !it.clash.dstIsDir && !it.rename }
    val folders = clashes.filter { it.clash.srcIsDir && it.clash.dstIsDir && !it.rename }
    val renames = clashes.filter { it.rename }
    if (files.size > 1) ApplyAll("all files", listOf(Choice.KEEP_BOTH, Choice.SKIP, Choice.REPLACE)) { c -> files.forEach { choices[it.key] = c } }
    if (folders.size > 1) ApplyAll("all folders", listOf(Choice.MERGE, Choice.KEEP_BOTH, Choice.SKIP)) { c -> folders.forEach { choices[it.key] = c } }
    if (renames.size > 1) ApplyAll("all renames", listOf(Choice.KEEP_BOTH, Choice.SKIP)) { c -> renames.forEach { choices[it.key] = c } }
    clashes.take(60).forEach { mc ->
        val c = mc.clash
        Column(Modifier.padding(vertical = 6.dp)) {
            Text(
                (if (c.nested) "  └ " else "") + short(c.src) + if (mc.rename) " → " + short(c.dst) else "",
                style = TeType.body,
                color = TeColors.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            TeLabel(if (mc.rename) "renaming: that name is taken" else "there: " + c.dst.substringBeforeLast('/').substringAfterLast('/') + if (c.dstIsDir) " · folder" else "")
            Spacer(Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                mc.options.forEach { o -> Chip(o.label, choices[mc.key] == o, if (o == Choice.REPLACE) TeColors.Signal else TeColors.White) { choices[mc.key] = o } }
            }
        }
    }
    if (clashes.size > 60) TeLabel("+ ${clashes.size - 60} more: they follow “apply to all”, or keep both")
    if (choices.values.any { it == Choice.REPLACE }) TeLabel("replaced files go to the trash, not away", color = TeColors.Signal)
    Spacer(Modifier.height(12.dp))
}

@Composable
fun ChoosePanel(p: Prompt.Choose, onDismiss: () -> Unit) {
    Panel(p.title, onDismiss) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            p.options.forEachIndexed { i, o -> BigKey(o, TeColors.White, { p.onPick(i) }, Modifier.fillMaxWidth()) }
        }
    }
}

/** A time of day, set like a TE clock: big digits, keys to step the hours and minutes. */
@Composable
fun TimePanel(p: Prompt.Time, onDismiss: () -> Unit) {
    var minute by remember { mutableIntStateOf(p.minute) }
    fun step(by: Int) { minute = Math.floorMod(minute + by, 24 * 60) }
    Panel(p.title, onDismiss) {
        Text(
            "%02d:%02d".format(minute / 60, minute % 60),
            style = TeType.displayLarge,
            color = TeColors.White,
            modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BigKey("− 1 h", TeColors.White, { step(-60) }, Modifier.weight(1f), filled = false)
            BigKey("+ 1 h", TeColors.White, { step(60) }, Modifier.weight(1f), filled = false)
            BigKey("− 5 m", TeColors.White, { step(-5) }, Modifier.weight(1f), filled = false)
            BigKey("+ 5 m", TeColors.White, { step(5) }, Modifier.weight(1f), filled = false)
        }
        Spacer(Modifier.height(10.dp))
        BigKey("ok", TeColors.White, { p.onDone(minute) }, Modifier.fillMaxWidth())
    }
}

// ------------------------------------------------------------ manual

object Manual {
    @Volatile private var cached: String? = null
    fun text(context: Context): String = cached ?: context.assets.open("macros.md").bufferedReader().use { it.readText() }.also { cached = it }
}

/** The macro manual, rendered from its markdown. */
@Composable
fun ManualScreen(vm: ExploreViewModel) {
    val context = LocalContext.current
    val blocks = remember { Markdown.blocks(Manual.text(context)) }
    Column(Modifier.fillMaxSize()) {
        ScreenTitle("macro manual", { vm.back() })
        LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 40.dp)) {
            items(blocks) { b -> MdBlock(b) }
        }
    }
}

@Composable
internal fun MdBlock(b: Markdown.Block) {
    when (b) {
        is Markdown.Block.Heading -> Text(
            b.text.uppercase(),
            style = if (b.level == 1) TeType.display else TeType.title,
            color = TeColors.White,
            modifier = Modifier.padding(top = if (b.level == 1) 8.dp else 20.dp, bottom = 6.dp),
        )
        is Markdown.Block.Para -> Text(inline(b.text), style = TeType.body, color = TeColors.White, modifier = Modifier.padding(vertical = 4.dp))
        is Markdown.Block.Bullet -> Row(Modifier.padding(vertical = 2.dp)) {
            Text(if (b.number != null) "${b.number}." else "–", style = TeType.body, color = TeColors.Dim, modifier = Modifier.width(22.dp))
            Text(inline(b.text), style = TeType.body, color = TeColors.White)
        }
        is Markdown.Block.Code -> Box(
            Modifier.fillMaxWidth().padding(vertical = 6.dp).background(Color(0xFF111111), TeShape).border(1.dp, TeColors.Line, TeShape)
                .horizontalScroll(rememberScrollState()).padding(10.dp),
        ) { Text(b.text, style = TeType.body.copy(fontSize = 12.sp), color = TeColors.Clear, softWrap = false) }
        is Markdown.Block.Table -> Column(Modifier.fillMaxWidth().padding(vertical = 6.dp).border(1.dp, TeColors.Line, TeShape)) {
            b.rows.forEachIndexed { i, row ->
                Row(Modifier.fillMaxWidth().background(if (i == 0) TeColors.Line else Color.Transparent).padding(horizontal = 8.dp, vertical = 5.dp)) {
                    row.forEachIndexed { j, cell ->
                        Text(
                            inline(cell),
                            style = TeType.body.copy(fontSize = 11.sp, lineHeight = 15.sp),
                            color = if (i == 0) TeColors.Dim else TeColors.White,
                            modifier = Modifier.weight(if (j == 0) 1f else 1.6f).padding(end = 6.dp),
                        )
                    }
                }
            }
        }
    }
}

/** `code` and **bold** inside a line. */
private fun inline(s: String): AnnotatedString = buildAnnotatedString {
    var i = 0
    while (i < s.length) {
        when {
            s.startsWith("**", i) -> {
                val end = s.indexOf("**", i + 2)
                if (end < 0) { append(s.substring(i)); i = s.length } else {
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(s.substring(i + 2, end)) }
                    i = end + 2
                }
            }
            s[i] == '`' -> {
                val end = s.indexOf('`', i + 1)
                if (end < 0) { append(s.substring(i)); i = s.length } else {
                    withStyle(SpanStyle(color = TeColors.Clear)) { append(s.substring(i + 1, end)) }
                    i = end + 1
                }
            }
            // *italic* or _italic_ (an underscore only at a word's edge, not in snake_case).
            (s[i] == '*' || s[i] == '_' && (i == 0 || !s[i - 1].isLetterOrDigit())) && i + 1 < s.length && s[i + 1] != ' ' -> {
                val end = s.indexOf(s[i], i + 1)
                if (end < 0 || s[end - 1] == ' ' || s[i] == '_' && end + 1 < s.length && s[end + 1].isLetterOrDigit()) { append(s[i]); i++ } else {
                    withStyle(SpanStyle(fontStyle = androidx.compose.ui.text.font.FontStyle.Italic, color = TeColors.White)) { append(s.substring(i + 1, end)) }
                    i = end + 1
                }
            }
            // [text](link): the text, in blue.
            s[i] == '[' && s.indexOf("](", i) > i && s.indexOf(')', s.indexOf("](", i)) > 0 -> {
                val mid = s.indexOf("](", i)
                val end = s.indexOf(')', mid)
                withStyle(SpanStyle(color = TeColors.Rest)) { append(s.substring(i + 1, mid)) }
                i = end + 1
            }
            else -> { append(s[i]); i++ }
        }
    }
}

/** Just enough markdown for the manual: headings, paragraphs, lists, code, tables. */
object Markdown {
    sealed interface Block {
        data class Heading(val level: Int, val text: String) : Block
        data class Para(val text: String) : Block
        data class Bullet(val text: String, val number: Int?) : Block
        data class Code(val text: String) : Block
        data class Table(val rows: List<List<String>>) : Block
    }

    fun blocks(md: String): List<Block> {
        val out = ArrayList<Block>()
        val lines = md.lines()
        var i = 0
        val para = StringBuilder()
        fun flush() { if (para.isNotBlank()) out += Block.Para(para.toString().trim()); para.clear() }
        while (i < lines.size) {
            val l = lines[i]
            val t = l.trim()
            when {
                t.startsWith("```") -> {
                    flush()
                    val code = StringBuilder()
                    i++
                    while (i < lines.size && !lines[i].trim().startsWith("```")) { code.appendLine(lines[i]); i++ }
                    out += Block.Code(code.toString().trimEnd())
                }
                t.startsWith("#") -> { flush(); out += Block.Heading(t.takeWhile { it == '#' }.length, t.trimStart('#').trim()) }
                t.startsWith("|") -> {
                    flush()
                    val rows = ArrayList<List<String>>()
                    while (i < lines.size && lines[i].trim().startsWith("|")) {
                        val cells = splitRow(lines[i].trim())
                        if (!cells.all { c -> c.isNotEmpty() && c.all { it == '-' || it == ':' } }) rows += cells
                        i++
                    }
                    i--
                    out += Block.Table(rows)
                }
                t.startsWith("- ") -> { flush(); out += Block.Bullet(t.substring(2), null) }
                Regex("""^\d+\. """).containsMatchIn(t) -> { flush(); out += Block.Bullet(t.substringAfter(". "), t.substringBefore('.').toInt()) }
                t.isEmpty() -> flush()
                else -> {
                    // A continuation line of a list item joins it.
                    val last = out.lastOrNull()
                    if (para.isEmpty() && last is Block.Bullet && l.startsWith("  ")) out[out.size - 1] = last.copy(text = last.text + " " + t)
                    else para.append(t).append(' ')
                }
            }
            i++
        }
        flush()
        return out
    }

    /** Cells of a table row; a | inside `code` doesn't split. */
    private fun splitRow(row: String): List<String> {
        val cells = ArrayList<String>()
        val cur = StringBuilder()
        var code = false
        for (ch in row.trim().removePrefix("|").removeSuffix("|")) {
            if (ch == '`') code = !code
            if (ch == '|' && !code) { cells += cur.toString().trim(); cur.clear() } else cur.append(ch)
        }
        cells += cur.toString().trim()
        return cells
    }
}
