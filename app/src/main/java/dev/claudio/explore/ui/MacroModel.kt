package dev.claudio.explore.ui

import androidx.lifecycle.viewModelScope
import dev.claudio.explore.data.MacroEntity
import dev.claudio.explore.domain.Place
import dev.claudio.explore.domain.Rel
import dev.claudio.explore.domain.Scope
import dev.claudio.explore.domain.VolumeKind
import dev.claudio.explore.macro.Answers
import dev.claudio.explore.macro.GAction
import dev.claudio.explore.macro.GMacro
import dev.claudio.explore.macro.GPhase
import dev.claudio.explore.macro.GVerb
import dev.claudio.explore.macro.Graph
import dev.claudio.explore.macro.MPath
import dev.claudio.explore.macro.Parser
import dev.claudio.explore.macro.Plan
import dev.claudio.explore.macro.Planner
import dev.claudio.explore.macro.RunRecord
import dev.claudio.explore.macro.Script
import dev.claudio.explore.macro.ScriptError
import dev.claudio.explore.macro.Side
import dev.claudio.explore.macro.Trigger
import dev.claudio.explore.macro.Triggers
import dev.claudio.explore.MacroUi
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class EditMode { BLOCKS, SCRIPT }

/** The macro being edited. [script] is always what gets saved; [graph] is its block view. */
data class Draft(
    val id: Long?,
    val name: String,
    val icon: String,
    val description: String,
    val script: String,
    val graph: GMacro?,
    val mode: EditMode,
    val error: ScriptError?,
    /** What's saved now, to tell whether anything changed. */
    val saved: Saved,
    /** When it runs on its own; empty = only by hand. */
    val triggers: List<Trigger> = emptyList(),
) {
    data class Saved(val name: String, val icon: String, val description: String, val script: String, val triggers: String = "")

    val changed get() = Saved(name, icon, description, script, Triggers.encode(triggers)) != saved
}

/**
 * Browsing for action [action] of phase [phase]: for its source folder, its destination, or
 * ([except]) for files and folders to leave out.
 */
data class Pick(val phase: Int, val action: Int, val source: Boolean, val except: Boolean = false, val trigger: Boolean = false)

/**
 * Macros on the home screen: the list, the editor, the folder picker, and running them
 * (one at a time, never next to another operation).
 */
class MacroModel(private val vm: ExploreViewModel) : MacroUi {
    private val c = vm.c
    private val scope = vm.viewModelScope

    val list: StateFlow<List<MacroEntity>> = c.db.macros().observe().stateIn(scope, SharingStarted.Eagerly, emptyList())

    /** The macro running now, if any. */
    val runningId: StateFlow<Long?> = c.operations.running.map { it?.macroId }.stateIn(scope, SharingStarted.Eagerly, null)

    /** Runs the app was killed in: put back, or keep. */
    private val _interrupted = MutableStateFlow<List<RunRecord>>(emptyList())
    val interrupted = _interrupted.asStateFlow()

    private val _draft = MutableStateFlow<Draft?>(null)
    val draft = _draft.asStateFlow()

    private val _picking = MutableStateFlow<Pick?>(null)
    val picking = _picking.asStateFlow()

    /** The editor's scroll position, kept while browsing for a folder. */
    var listState = androidx.compose.foundation.lazy.LazyListState()
        private set

    /** Where the browser was when the editor opened: it goes back there after. */
    private var returnTo: Place? = null

    /** A question asked while a macro runs; answered from the review panel. */
    @Volatile private var pendingAsk: CompletableDeferred<Answers?>? = null

    init {
        scope.launch(Dispatchers.IO) {
            c.recovered.await()
            _interrupted.value = c.runLog.unfinished()
        }
        c.autoRuns.ui = this
    }

    /** The view model is going away: automatic runs stop asking this screen. */
    fun detach() {
        if (c.autoRuns.ui === this) c.autoRuns.ui = null
    }

    // ------------------------------------------------------------ automatic runs

    override fun review(m: MacroEntity) = run(m)

    override suspend fun ask(name: String, plan: Plan): Answers? = askDuring(plan, "$name needs an answer")

    /** From a notification: show what macro [id] would do. */
    fun reviewById(id: Long) {
        scope.launch {
            val m = withContext(Dispatchers.IO) { c.db.macros().get(id) } ?: return@launch
            run(m)
        }
    }

    private fun refuseIfBusy(): Boolean {
        if (!c.operations.busy) return false
        vm.notify("wait for the running operation to finish")
        return true
    }

    // ------------------------------------------------------------ editor

    fun create() {
        if (refuseIfBusy()) return
        val icon = MacroIcon.SHELL.name
        open(Draft(null, "", icon, "", "", GMacro(listOf(GPhase())), EditMode.BLOCKS, null, Draft.Saved("", icon, "", "")))
    }

    fun edit(m: MacroEntity) {
        if (refuseIfBusy()) return
        val g = Graph.fromScript(m.script)
        open(
            Draft(
                m.id, m.name, m.icon, m.description, m.script, g, if (g != null) EditMode.BLOCKS else EditMode.SCRIPT,
                Parser.check(m.script), Draft.Saved(m.name, m.icon, m.description, m.script, Triggers.encode(Triggers.decode(m.triggers))),
                Triggers.decode(m.triggers),
            ),
        )
    }

    private fun open(d: Draft) {
        c.editingMacro = true
        listState = androidx.compose.foundation.lazy.LazyListState()
        returnTo = vm.place.value
        _draft.value = d
        vm.show(Screen.MACRO)
    }

    fun close() {
        _draft.value = null
        _picking.value = null
        c.editingMacro = false
        returnTo?.let { vm.go(it) } ?: vm.show(Screen.BROWSE)
        returnTo = null
    }

    /** Back from the editor: asks before throwing changes away. */
    fun back() {
        val d = _draft.value ?: return close()
        if (!d.changed) return close()
        vm.prompt(Prompt.Confirm("discard changes?", listOf("The macro keeps its last saved version."), "discard", danger = true) {
            vm.prompt(null)
            close()
        })
    }

    fun update(f: (Draft) -> Draft) { _draft.value = _draft.value?.let(f) }

    fun setMode(mode: EditMode) = update { d ->
        when {
            mode == EditMode.SCRIPT -> d.copy(mode = mode, script = if (d.mode == EditMode.BLOCKS) d.graph?.let(Graph::toScript) ?: d.script else d.script, error = null)
                .let { it.copy(error = if (it.script.isBlank()) null else Parser.check(it.script)) }
            mode == EditMode.BLOCKS && d.script.isNotBlank() -> {
                val g = Graph.fromScript(d.script)
                if (g == null) {
                    vm.notify("this script uses things only the script editor shows (loops, conditions…)")
                    d
                } else d.copy(mode = mode, graph = g)
            }
            else -> d.copy(mode = mode, graph = d.graph ?: GMacro(listOf(GPhase())))
        }
    }

    // ------------------------------------------------------------ triggers

    fun removeTrigger(t: Trigger) = update { it.copy(triggers = it.triggers - t) }

    private fun addTrigger(t: Trigger) {
        update { d -> if (t in d.triggers) d else d.copy(triggers = d.triggers + t) }
        _askNotifications.value = true
    }

    /** Set when a trigger is added: the screen asks for the notification permission once. */
    private val _askNotifications = MutableStateFlow(false)
    val askNotifications = _askNotifications.asStateFlow()
    fun notificationsAsked() { _askNotifications.value = false }

    /** "+ runs on its own": which kind. */
    fun newTrigger() {
        vm.prompt(Prompt.Choose("runs on its own…", listOf("when Explore opens", "while charging", "every day at…", "when a folder fills up")) { i ->
            vm.prompt(null)
            when (i) {
                0 -> addTrigger(Trigger.Open)
                1 -> addTrigger(Trigger.Charging)
                2 -> editTime(null)
                else -> pick(Pick(-1, -1, source = true, trigger = true))
            }
        })
    }

    /** A new daily time, or a change to [old]. */
    fun editTime(old: Trigger.Daily?) {
        vm.prompt(Prompt.Time("every day at", old?.minute ?: (21 * 60)) { minute ->
            vm.prompt(null)
            if (old != null) update { d -> d.copy(triggers = d.triggers - old) }
            addTrigger(Trigger.Daily(minute))
        })
    }

    /** The folder for "when a folder fills up" was picked: how full is full. */
    private fun askFill(path: MPath, old: Trigger.Fills? = null) {
        vm.prompt(Prompt.Name("more than how many files?", (old?.over ?: 20).toString(), "files right inside $path", number = true) { text ->
            val n = text.toIntOrNull()
            when {
                n == null || n < 0 -> "a number, like 20"
                else -> {
                    vm.prompt(null)
                    if (old != null) update { d -> d.copy(triggers = d.triggers - old) }
                    addTrigger(Trigger.Fills(path, n))
                    null
                }
            }
        })
    }

    fun editFill(t: Trigger.Fills) = askFill(t.folder, t)

    fun setGraph(g: GMacro) = update { it.copy(graph = g, script = Graph.toScript(g), error = null) }

    fun setScript(text: String) = update { it.copy(script = text, error = if (text.isBlank()) null else Parser.check(text)) }

    fun changeAction(phase: Int, action: Int, f: (GAction) -> GAction) {
        val g = _draft.value?.graph ?: return
        setGraph(g.copy(phases = g.phases.mapIndexed { i, p -> if (i != phase) p else p.copy(actions = p.actions.mapIndexed { j, a -> if (j == action) f(a) else a }) }))
    }

    /** Checks the draft; returns the parsed script, or says what's wrong. */
    private fun ready(d: Draft): Script? {
        if (d.mode == EditMode.BLOCKS) {
            val g = d.graph ?: return null
            if (g.phases.all { it.actions.isEmpty() }) { vm.notify("add an action first"); return null }
            g.phases.forEachIndexed { i, p ->
                p.actions.forEachIndexed { j, a ->
                    a.missing()?.let { vm.notify("phase ${i + 1}, action ${j + 1}: $it", error = true); return null }
                }
            }
        }
        return try {
            Parser.parse(d.script)
        } catch (e: ScriptError) {
            vm.notify(e.toString(), error = true)
            null
        }
    }

    fun save() {
        val d = _draft.value ?: return
        ready(d) ?: return
        val name = d.name.trim().ifEmpty { "macro" }
        scope.launch {
            val dao = c.db.macros()
            val now = System.currentTimeMillis()
            val description = d.description.trim()
            val triggers = Triggers.encode(d.triggers)
            val before = d.id?.let { dao.get(it) }?.let { Triggers.decode(it.triggers) }.orEmpty()
            val id = if (d.id == null) dao.insert(MacroEntity(name = name, icon = d.icon, script = d.script, position = dao.nextPosition(), updatedAt = now, description = description, triggers = triggers))
            else d.id.also { id -> dao.get(id)?.let { dao.update(it.copy(name = name, icon = d.icon, script = d.script, updatedAt = now, description = description, triggers = triggers)) } }
            c.autoRuns.armed(id, before, d.triggers)
            close()
            vm.notify("saved $name")
        }
    }

    fun delete() {
        val d = _draft.value ?: return
        val id = d.id ?: return close()
        vm.prompt(Prompt.Confirm("delete macro", listOf("Delete ${d.name}? Files aren't touched."), "delete", danger = true) {
            vm.prompt(null)
            scope.launch { c.db.macros().delete(id); c.autoRuns.schedule(); close() }
        })
    }

    /** Shows what the draft would do now, without doing it. */
    fun preview() {
        val d = _draft.value ?: return
        val script = ready(d) ?: return
        scope.launch {
            val plan = plan(script) ?: return@launch
            vm.prompt(Prompt.MacroReview(d.name.ifBlank { "macro" } + " · preview", plan, canRun = false, onRun = {}, onClose = { vm.prompt(null) }))
        }
    }

    private suspend fun plan(script: Script): Plan? = withContext(Dispatchers.IO) {
        try {
            Planner(c.macroEnv).planAll(script)
        } catch (e: ScriptError) {
            withContext(Dispatchers.Main) { vm.notify(e.toString(), error = true) }
            null
        }
    }

    // ------------------------------------------------------------ folder picker

    fun pick(p: Pick) {
        _picking.value = p
        if (p.except) {
            // Leaving things out starts in the folder the files come from.
            val from = _draft.value?.graph?.phases?.getOrNull(p.phase)?.actions?.getOrNull(p.action)?.from
            if (from != null && from.side != Side.USB) vm.go(Place(Scope.Merged, from.rel))
            else if (from != null) vm.volumes.value.firstOrNull { it.kind == VolumeKind.USB }?.let { vm.go(Place(Scope.Drive(it.id), from.rel)) }
        }
        vm.show(Screen.BROWSE)
    }

    // ------------------------------------------------------------ leaving things out

    private fun exceptOf(p: Pick): List<MPath> =
        _draft.value?.graph?.phases?.getOrNull(p.phase)?.actions?.getOrNull(p.action)?.except.orEmpty()

    /** The paths an item stands for in a macro: one per side it's on. */
    private fun pathsOf(item: dev.claudio.explore.domain.Item): List<MPath> = item.copies.mapNotNull { c ->
        val rel = c.volume.relOf(c.path) ?: return@mapNotNull null
        MPath(sideOf(c.volume.kind), Rel.segments(rel))
    }

    private fun same(a: MPath, b: MPath) =
        (a.side == b.side || a.side == Side.BOTH && b.side != Side.USB || b.side == Side.BOTH && a.side != Side.USB) &&
            Rel.key(a.rel) == Rel.key(b.rel)

    fun isExcluded(item: dev.claudio.explore.domain.Item, except: List<MPath>): Boolean =
        pathsOf(item).any { p -> except.any { same(it, p) } }

    /** Items of [rows] the action being picked for leaves out, as selection keys. */
    fun exceptKeys(rows: List<dev.claudio.explore.domain.Item>): Set<String> {
        val p = _picking.value?.takeIf { it.except } ?: return emptySet()
        val ex = exceptOf(p)
        if (ex.isEmpty()) return emptySet()
        return rows.filter { isExcluded(it, ex) }.mapTo(HashSet()) { it.key }
    }

    fun toggleExcept(item: dev.claudio.explore.domain.Item) {
        val p = _picking.value?.takeIf { it.except } ?: return
        val ex = exceptOf(p)
        val mine = pathsOf(item)
        val next = if (isExcluded(item, ex)) ex.filter { e -> mine.none { same(e, it) } }
        else ex + (if (mine.size > 1) listOf(MPath(Side.BOTH, mine[0].segments)) else mine)
        changeAction(p.phase, p.action) { it.copy(except = next) }
    }

    /** A drag over the rows: [picked] of [here] are left out, the rest of [here] isn't. */
    fun setExceptHere(picked: List<dev.claudio.explore.domain.Item>, here: List<dev.claudio.explore.domain.Item>) {
        val p = _picking.value?.takeIf { it.except } ?: return
        val hereKeys = here.flatMap(::pathsOf)
        val kept = exceptOf(p).filter { e -> hereKeys.none { same(e, it) } }
        val added = picked.map { item -> pathsOf(item).let { if (it.size > 1) MPath(Side.BOTH, it[0].segments) else it.first() } }
        changeAction(p.phase, p.action) { it.copy(except = kept + added) }
    }

    fun exceptCount(): Int = _picking.value?.takeIf { it.except }?.let { exceptOf(it).size } ?: 0

    fun removeExcept(phase: Int, action: Int, path: MPath) =
        changeAction(phase, action) { a -> a.copy(except = a.except.filter { it != path }) }

    fun cancelPick() {
        _picking.value = null
        vm.show(Screen.MACRO)
    }

    /** "Select here": the folder on screen becomes the action's source or destination. */
    fun selectHere() {
        val p = _picking.value ?: return
        val l = vm.listing.value ?: return
        val place: Place = l.place
        val segs = Rel.segments(place.rel)
        fun done(side: Side) {
            val path = MPath(side, segs)
            if (p.trigger) {
                _picking.value = null
                vm.show(Screen.MACRO)
                askFill(path)
                return
            }
            changeAction(p.phase, p.action) { a ->
                when {
                    p.source -> a.copy(from = path, fromPrev = false)
                    a.verb == GVerb.MKDIR -> a.copy(to = MPath(side, segs + (a.to?.segments?.lastOrNull() ?: "new folder")))
                    else -> a.copy(to = path)
                }
            }
            _picking.value = null
            vm.show(Screen.MACRO)
        }
        if (place.scope is Scope.Drive) return done(Side.USB)
        val sides = l.sidesHere.map { it.kind }.filter { it != VolumeKind.USB }.toSet()
        val bothOk = p.source && sides.size > 1
        val options = buildList {
            if (VolumeKind.INTERNAL in sides || place.isRoot) add(Side.INTERNAL)
            if (VolumeKind.SD in sides || (place.isRoot && vm.volumes.value.any { it.kind == VolumeKind.SD })) add(Side.SD)
            if (bothOk) add(Side.BOTH)
        }
        when (options.size) {
            0 -> vm.notify("this folder isn't on a drive")
            1 -> done(options[0])
            else -> vm.prompt(Prompt.Choose(if (p.trigger) "watch it on" else if (p.source) "take files from" else "put them on", options.map(::sideLabel)) { i ->
                vm.prompt(null)
                done(options[i])
            })
        }
    }

    // ------------------------------------------------------------ running

    fun run(m: MacroEntity) {
        if (refuseIfBusy()) return
        val script = try { Parser.parse(m.script) } catch (e: ScriptError) {
            vm.notify("${m.name}: $e", error = true)
            return
        }
        scope.launch {
            val plan = plan(script) ?: return@launch
            when {
                plan.steps == 0 && plan.blocked.isEmpty() -> vm.notify(plan.stopped?.let { "${m.name}: $it" } ?: "${m.name}: nothing to do")
                plan.questions || plan.noSpace.isNotEmpty() || plan.blocked.isNotEmpty() ->
                    vm.prompt(Prompt.MacroReview(m.name, plan, canRun = plan.noSpace.isEmpty() && plan.steps > 0, onRun = { a ->
                        vm.prompt(null)
                        start(m, script, a)
                    }, onClose = { vm.prompt(null) }))
                else -> start(m, script, Answers())
            }
        }
    }

    private fun start(m: MacroEntity, script: Script, answers: Answers) {
        c.operations.submitMacro(m.id, m.name) { status, cancelled ->
            val r = c.macros.run(m.id, m.name, script, answers, { p -> askDuring(p) }, status, cancelled)
            r.toOutcome() to r.message
        }
    }

    /** Something changed since the review: ask again, and the macro waits. */
    private suspend fun askDuring(plan: Plan, title: String = "the macro needs an answer"): Answers? = withContext(Dispatchers.Main) {
        val d = CompletableDeferred<Answers?>()
        pendingAsk = d
        vm.prompt(Prompt.MacroReview(title, plan, canRun = true, onRun = { a ->
            vm.prompt(null)
            d.complete(a)
        }, onClose = {
            vm.prompt(null)
            d.complete(null)
        }))
        try { d.await() } finally { pendingAsk = null }
    }

    /** ✕: stop, and put back what the macro did. */
    fun stop() {
        c.operations.cancel()
        pendingAsk?.let { vm.prompt(null); it.complete(null) }
    }

    /** Undo a finished macro as a whole. */
    fun undoRun(runId: Long, name: String? = null) {
        if (refuseIfBusy()) return
        if (name == null) {
            scope.launch {
                val known = withContext(Dispatchers.IO) { c.runLog.get(runId)?.name }
                undoRun(runId, known ?: "macro")
            }
            return
        }
        c.operations.submitMacro(-runId, name) { status, _ ->
            val r = c.macros.rollback(runId) { s, p -> status("putting back · $s", p) }
            c.runLog.get(runId)?.let { c.autoRuns.putBack(it.macroId) }
            r.toOutcome() to if (r.failed.isEmpty()) "put back: everything is as before" else "put back, but ${r.failed.size} items couldn't go back"
        }
    }

    /** From a notification: put back the run [runId] (the app shows how it went). */
    fun putBack(runId: Long) {
        _interrupted.value = _interrupted.value.filter { it.id != runId }
        undoRun(runId)
    }

    fun putBack(r: RunRecord) {
        _interrupted.value = _interrupted.value - r
        undoRun(r.id, r.name)
    }

    fun keep(r: RunRecord) {
        _interrupted.value = _interrupted.value - r
        scope.launch(Dispatchers.IO) { c.macros.keep(r.id) }
    }

    companion object {
        fun sideOf(k: VolumeKind) = when (k) {
            VolumeKind.INTERNAL -> Side.INTERNAL
            VolumeKind.SD -> Side.SD
            VolumeKind.USB -> Side.USB
        }

        fun sideLabel(s: Side) = when (s) {
            Side.INTERNAL -> "internal"
            Side.SD -> "SD card"
            Side.USB -> "USB"
            Side.BOTH -> "both"
        }
    }
}
