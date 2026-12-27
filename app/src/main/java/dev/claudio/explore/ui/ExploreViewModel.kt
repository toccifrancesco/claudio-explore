package dev.claudio.explore.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.claudio.explore.Container
import dev.claudio.explore.data.BasketEntity
import dev.claudio.explore.data.FolderViewEntity
import dev.claudio.explore.data.PinEntity
import dev.claudio.explore.data.TreeSides
import dev.claudio.explore.domain.Copy
import dev.claudio.explore.domain.Format
import dev.claudio.explore.domain.Item
import dev.claudio.explore.domain.Merge
import dev.claudio.explore.domain.Place
import dev.claudio.explore.domain.Rel
import dev.claudio.explore.domain.Scope
import dev.claudio.explore.domain.Sorting
import dev.claudio.explore.domain.ViewOptions
import dev.claudio.explore.domain.Volume
import dev.claudio.explore.domain.VolumeKind
import dev.claudio.explore.fs.Lister
import dev.claudio.explore.ops.Choice
import dev.claudio.explore.ops.Entry
import dev.claudio.explore.ops.Issue
import dev.claudio.explore.ops.Mode
import dev.claudio.explore.ops.OpRecord
import dev.claudio.explore.ops.OpState
import dev.claudio.explore.ops.Outcome
import dev.claudio.explore.ops.Preflight
import dev.claudio.explore.ops.Tree
import dev.claudio.explore.text.Drafts
import dev.claudio.explore.text.TextFile
import dev.claudio.explore.vault.VaultEntry
import dev.claudio.explore.vault.WrongPassword
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Screens on top of the browser. */
enum class Screen { BROWSE, SETTINGS, TRASH, RECENT, VAULT, MACRO, MANUAL, TEXT }

/** What the user is asked, shown as a panel over the browser. */
sealed interface Prompt {
    data class ChooseSide(val title: String, val volumes: List<Volume>, val onPick: (Volume) -> Unit) : Prompt
    data class Review(val title: String, val pre: Preflight, val onRun: (Map<String, Choice>) -> Unit) : Prompt
    data class Confirm(val title: String, val lines: List<String>, val action: String, val danger: Boolean, val dismiss: String = "cancel", val onConfirm: () -> Unit) : Prompt
    data class Name(val title: String, val initial: String, val note: String? = null, val number: Boolean = false, val onDone: (String) -> String?) : Prompt
    /** [here]: the open folder itself, from the toolbar. */
    data class Info(val item: Item, val here: Boolean = false) : Prompt
    data object Swap : Prompt
    data object Stats : Prompt
    data object View : Prompt
    data object More : Prompt
    data object Basket : Prompt
    data class Issues(val title: String, val issues: List<Issue>) : Prompt
    /** Asks for the vault password; [onDone] returns an error to show, or null when done. */
    data class Password(val title: String, val action: String, val onDone: suspend (CharArray) -> String?) : Prompt
    /** A macro's plan and questions; [canRun] false for a preview or when it can't run. */
    data class MacroReview(
        val title: String,
        val plan: dev.claudio.explore.macro.Plan,
        val canRun: Boolean,
        val onRun: (dev.claudio.explore.macro.Answers) -> Unit,
        val onClose: () -> Unit,
    ) : Prompt
    /** One of a few options, as big keys. */
    data class Choose(val title: String, val options: List<String>, val onPick: (Int) -> Unit) : Prompt
    /** A time of day, in minutes after midnight. */
    data class Time(val title: String, val minute: Int, val onDone: (Int) -> Unit) : Prompt
}

/** A short report after an operation, with Undo when possible. */
data class Notice(val text: String, val undoOp: Long?, val error: Boolean, val issues: List<Issue> = emptyList())

data class Listing(val place: Place, val items: List<Item>, val sidesHere: List<Volume>)

class ExploreViewModel(val c: Container) : ViewModel() {
    private val engine get() = c.engine

    private val _screen = MutableStateFlow(Screen.BROWSE)
    val screen = _screen.asStateFlow()

    private val _place = MutableStateFlow(Place(Scope.Merged))
    val place = _place.asStateFlow()

    val settings = c.settings
    val volumes = c.volumes

    private val folderViews: StateFlow<Map<String, ViewOptions>> = c.db.views().observe()
        .map { list -> list.associate { "${it.scope}|${it.rel}" to (ViewOptions.decode(it.options) ?: ViewOptions()) } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    /** The view options of the open folder, and whether they're its own (not the global ones). */
    val options: StateFlow<Pair<ViewOptions, Boolean>> = combine(_place, folderViews, settings) { p, views, s ->
        val own = views[viewKey(p)]
        (own ?: s.global) to (own != null)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, ViewOptions() to false)

    private val _listing = MutableStateFlow<Listing?>(null)
    val listing = _listing.asStateFlow()
    private val reload = MutableStateFlow(0)

    val rows: StateFlow<List<Item>> = combine(_listing, options) { l, (o, _) ->
        if (l == null) emptyList() else Sorting.sort(Sorting.visible(l.items, o), o)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _selection = MutableStateFlow<Set<String>>(emptySet())
    val selection = _selection.asStateFlow()

    /** SELECT was pressed: taps select instead of opening, even before anything is selected. */
    private val _selecting = MutableStateFlow(false)
    val selecting = _selecting.asStateFlow()

    val basket: StateFlow<List<String>> = c.db.basket().observe(MOVE_LIST).map { l -> l.map { it.path } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val clipboard: StateFlow<List<String>> = c.db.basket().observe(COPY_LIST).map { l -> l.map { it.path } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _basketBytes = MutableStateFlow<Long?>(null)
    val basketBytes = _basketBytes.asStateFlow()

    val pins: StateFlow<List<PinEntity>> = c.db.pins().observe().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val running = c.operations.running

    private val _prompt = MutableStateFlow<Prompt?>(null)
    val prompt = _prompt.asStateFlow()

    private val _notice = MutableStateFlow<Notice?>(null)
    val notice = _notice.asStateFlow()

    private val _interrupted = MutableStateFlow<List<OpRecord>>(emptyList())
    val interrupted = _interrupted.asStateFlow()

    val search = SearchModel(this)
    val macros = MacroModel(this)

    companion object {
        const val MOVE_LIST = "move"
        const val COPY_LIST = "copy"
        fun scopeKey(s: Scope) = when (s) {
            Scope.Merged -> "merged"
            is Scope.Drive -> s.volumeId
        }
        fun viewKey(p: Place) = "${scopeKey(p.scope)}|${Rel.key(p.rel)}"

        fun factory(c: Container) = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = ExploreViewModel(c) as T
        }
    }

    override fun onCleared() {
        macros.detach()
        super.onCleared()
    }

    private val _vaultEntries = MutableStateFlow<List<VaultEntry>>(emptyList())
    val vaultEntries = _vaultEntries.asStateFlow()

    init {
        viewModelScope.launch { c.vaultOpen.collect { refreshVault() } }
        viewModelScope.launch {
            combine(_place, settings.map { it.sides }.distinctUntilChanged(), volumes, reload) { p, sides, vols, _ ->
                Triple(p, sides, vols)
            }.collectLatest { (p, sides, vols) ->
                val l = withContext(Dispatchers.IO) { load(p, sides, vols) }
                if (l == null) {
                    // The folder vanished (removed elsewhere, or a drive was unplugged).
                    val up = p.parent() ?: Place(Scope.Merged)
                    _place.value = if (p.scope is Scope.Drive && vols.none { it.id == (p.scope as Scope.Drive).volumeId }) Place(Scope.Merged) else up
                } else {
                    _listing.value = l
                }
            }
        }
        viewModelScope.launch {
            basket.collectLatest { paths ->
                _basketBytes.value = null
                if (paths.isNotEmpty()) {
                    _basketBytes.value = withContext(Dispatchers.IO) {
                        paths.sumOf { p -> File(p).let { if (it.isDirectory && !Tree.isLink(it)) Tree.bytes(it) else it.length() } }
                    }
                }
            }
        }
        viewModelScope.launch {
            c.operations.results.collect { r -> onResult(r.label, r.outcome, r.message) }
        }
        viewModelScope.launch {
            c.operations.refused.collect { text -> _notice.value = Notice(text, null, true) }
        }
        viewModelScope.launch(Dispatchers.IO) {
            // Recovery runs at launch: reading earlier would miss the operation just killed.
            c.recovered.await()
            // A macro's own operations are put back (or kept) with the whole macro.
            val ofMacros = c.runLog.opsOfUnfinished()
            _interrupted.value = c.journal.interrupted().filter { it.id !in ofMacros }
        }
    }

    /** Volumes the merged tree shows, per settings. */
    fun mergedVolumes(vols: List<Volume> = volumes.value, sides: TreeSides = settings.value.sides): List<Volume> =
        vols.filter {
            when (it.kind) {
                VolumeKind.INTERNAL -> sides != TreeSides.SD
                VolumeKind.SD -> sides != TreeSides.INTERNAL
                VolumeKind.USB -> false
            }
        }

    private fun load(p: Place, sides: TreeSides, vols: List<Volume>): Listing? {
        val candidates = when (val s = p.scope) {
            Scope.Merged -> mergedVolumes(vols, sides)
            is Scope.Drive -> vols.filter { it.id == s.volumeId }
        }
        val t0 = System.nanoTime()
        val listings = candidates.mapNotNull { v -> Lister.list(File(v.abs(p.rel)))?.let { v to it } }
        if (listings.isEmpty() && !(p.isRoot && p.scope == Scope.Merged)) return null
        val merged = Merge.merge(p.rel, listings)
        android.util.Log.i("ExploreTiming", "list ${p.rel}: ${merged.size} items, ${(System.nanoTime() - t0) / 1_000_000} ms")
        return Listing(p, merged, listings.map { it.first })
    }

    fun refresh() {
        c.rescanVolumes()
        reload.value++
    }

    // ------------------------------------------------------------ navigation

    fun show(s: Screen) { _screen.value = s }

    /** The file the text viewer shows, and the screen to go back to. */
    data class Viewing(val path: String, val from: Screen)
    private val _viewing = MutableStateFlow<Viewing?>(null)
    val viewing = _viewing.asStateFlow()

    /** Opens [path] in the built-in viewer if it's text, otherwise in another app; false if nothing can. */
    fun openFile(context: android.content.Context, path: String): Boolean {
        val ext = dev.claudio.explore.domain.Names.extension(path.substringAfterLast('/'))
        if (ext in dev.claudio.explore.domain.FileKind.WRITABLE) {
            openText(path)
            // Writing left behind when Android closed the app: back to it.
            if (drafts.has(path)) startEdit(0)
            return true
        }
        return Opener.open(context, path)
    }

    private fun openText(path: String) {
        keepDraft()
        _editing.value = null
        textLine = 0
        _viewing.value = Viewing(path, _screen.value)
        _screen.value = Screen.TEXT
    }

    fun closeText() {
        _editing.value = null
        _screen.value = _viewing.value?.from ?: Screen.BROWSE
        _viewing.value = null
    }

    // ------------------------------------------------------------ writing in a text file

    private val _editing = MutableStateFlow<Editing?>(null)
    val editing = _editing.asStateFlow()
    private val drafts = Drafts(File(c.app.noBackupFilesDir, "drafts"))

    /** Goes up when the open file changed on disk: the viewer reads it again. */
    private val _textVersion = MutableStateFlow(0)
    val textVersion = _textVersion.asStateFlow()

    /** The line the viewer opens at: where the writing was. */
    var textLine = 0
        private set

    /** Opens the shown file for writing, with the caret at [line]; [source] skips a CSV's table. */
    fun startEdit(line: Int, source: Boolean = false) {
        val path = _viewing.value?.path ?: return
        viewModelScope.launch {
            val file = File(path)
            if (file.length() > TextFile.MAX_SIZE) return@launch notify("over 1 MB: too big to write in here", true)
            val (text, draft) = withContext(Dispatchers.IO) { runCatching { TextFile.read(file) }.getOrNull() to drafts.read(path) }
            if (_viewing.value?.path != path) return@launch
            if (text == null) return@launch notify("this isn't plain text: it can only be shown", true)
            val e = Editing(path, text, source)
            if (draft != null && draft.text != text.text) {
                e.buffer.replace(0, e.buffer.length, draft.text)
                e.sha = draft.sha
                notify("your unsaved writing is back · undo returns to the saved file")
            } else _notice.value = null // it would cover the bar where cells are written
            e.caret = e.offsetOfLine(line)
            _editing.value = e
        }
    }

    /** Saves and goes back to the viewer; asks first if another app changed the file meanwhile. */
    fun saveEdit() {
        val e = _editing.value ?: return
        if (e.saving.value) return
        if (!e.buffer.changed) return endEdit()
        e.saving.value = true
        viewModelScope.launch {
            val now = withContext(Dispatchers.IO) { runCatching { TextFile.sha(File(e.path).readBytes()) }.getOrNull() }
            if (now == e.sha) return@launch writeEdit(e)
            e.saving.value = false
            _prompt.value = Prompt.Confirm(
                if (now == null) "the file is gone" else "the file changed meanwhile",
                listOf(
                    if (now == null) "It was moved or deleted while you were writing. Saving makes it again here."
                    else "Something else wrote in it while you were writing. Saving puts your text in its place; the other version goes to the trash.",
                ),
                "save mine",
                danger = now != null,
                dismiss = "keep writing",
            ) {
                _prompt.value = null
                e.saving.value = true
                writeEdit(e)
            }
        }
    }

    private fun writeEdit(e: Editing) {
        val out = e.file.encode(e.buffer.text)
        val name = e.path.substringAfterLast('/')
        val queued = c.operations.submit("save $name" + if (out.nowUtf8) " as utf-8" else "") { _, _ ->
            save(e.path, out.bytes).also { r ->
                if (r.state == OpState.DONE) drafts.drop(e.path)
                viewModelScope.launch {
                    e.saving.value = false
                    if (r.state == OpState.DONE && _editing.value === e) endEdit()
                }
            }
        }
        if (!queued) e.saving.value = false
    }

    /** Leaves the editor for the viewer; asks what to do with unsaved writing. */
    fun leaveEdit() {
        val e = _editing.value ?: return
        if (e.saving.value) return
        if (!e.buffer.changed) return endEdit()
        _prompt.value = Prompt.Choose("not saved yet", listOf("save", "discard", "keep writing")) { i ->
            _prompt.value = null
            when (i) {
                0 -> saveEdit()
                1 -> endEdit()
            }
        }
    }

    private fun endEdit() {
        val e = _editing.value ?: return
        viewModelScope.launch(Dispatchers.IO) { drafts.drop(e.path) }
        textLine = (e.lineOfCaret() - 4).coerceAtLeast(0)
        _editing.value = null
        _textVersion.value++
    }

    /** The app is leaving the screen, and Android may close it: unsaved writing is put aside. */
    fun keepDraft() {
        val e = _editing.value ?: return
        val text = if (e.buffer.changed) e.buffer.text else null
        c.scope.launch(Dispatchers.IO) {
            runCatching { if (text == null) drafts.drop(e.path) else drafts.write(e.path, e.sha, text) }
        }
    }

    fun go(p: Place) {
        unselect()
        search.clear()
        _place.value = p
        _screen.value = Screen.BROWSE
    }

    fun enter(item: Item) {
        if (!item.isDir) return
        val p = _place.value
        go(p.child(item.name))
    }

    /** Back: closes what's open, then clears the selection, then goes up. Returns false at the top. */
    fun back(): Boolean {
        when {
            _prompt.value != null -> {
                val p = _prompt.value
                if (p is Prompt.MacroReview) p.onClose() else _prompt.value = null
            }
            macros.picking.value != null -> macros.cancelPick()
            _screen.value == Screen.MACRO -> macros.back()
            _screen.value == Screen.MANUAL -> _screen.value = if (macros.draft.value != null) Screen.MACRO else Screen.BROWSE
            _screen.value == Screen.TEXT -> if (_editing.value != null) leaveEdit() else closeText()
            _screen.value != Screen.BROWSE -> _screen.value = Screen.BROWSE
            search.active -> search.clear()
            _selection.value.isNotEmpty() || _selecting.value -> unselect()
            else -> {
                val up = _place.value.parent() ?: if (_place.value.scope is Scope.Drive) Place(Scope.Merged) else return false
                go(up)
            }
        }
        return true
    }

    // ------------------------------------------------------------ view options

    fun setFolderOptions(o: ViewOptions) = viewModelScope.launch {
        val p = _place.value
        c.db.views().put(FolderViewEntity(scopeKey(p.scope), Rel.key(p.rel), o.encode()))
    }

    /** Global options become every folder's default, and wipe the folders' own options. */
    fun setGlobalOptions(o: ViewOptions) = viewModelScope.launch {
        c.db.views().clear()
        c.settingsRepo.setGlobal(o)
    }

    // ------------------------------------------------------------ selection

    fun toggle(item: Item) {
        val k = item.key
        _selection.value = _selection.value.let { if (k in it) it - k else it + k }
    }

    fun select(keys: Collection<String>) { _selection.value = _selection.value + keys }
    fun setSelection(keys: Set<String>) { _selection.value = keys }
    fun selectAll() { _selection.value = rows.value.map { it.key }.toSet() }
    fun unselect() {
        _selection.value = emptySet()
        _selecting.value = false
    }

    fun startSelecting() { _selecting.value = !_selecting.value }

    fun selectedItems(): List<Item> {
        val keys = _selection.value
        val pool = if (search.active) search.results.value + search.inside.value + rows.value else rows.value
        return pool.filter { it.key in keys }.distinctBy { it.key }
    }

    private fun selectedPaths() = selectedItems().flatMap { it.copies }.map { it.path }

    // ------------------------------------------------------------ move, copy, paste

    fun addToMove() = viewModelScope.launch {
        val now = System.currentTimeMillis()
        c.db.basket().add(selectedPaths().map { BasketEntity(MOVE_LIST, it, now) })
        unselect()
    }

    fun removeFromMove(path: String) = viewModelScope.launch { c.db.basket().remove(MOVE_LIST, path) }
    fun cancelMove() = viewModelScope.launch { c.db.basket().clear(MOVE_LIST) }

    fun copy() = viewModelScope.launch {
        val now = System.currentTimeMillis()
        c.db.basket().clear(COPY_LIST)
        c.db.basket().add(selectedPaths().map { BasketEntity(COPY_LIST, it, now) })
        unselect()
        _notice.value = Notice("${Format.count(clipboard.value.size.coerceAtLeast(1), "item")} copied · paste where you want them", null, false)
    }

    fun clearClipboard() = viewModelScope.launch { c.db.basket().clear(COPY_LIST) }

    /** Moves the batch into the open folder; asks for the side when the folder is on both. */
    fun moveHere() = withDestination("move here") { dst ->
        val paths = basket.value
        transfer(Mode.MOVE, paths.map { Entry(it, dst) }, "move ${Format.count(paths.size, "item")}") {
            viewModelScope.launch { c.db.basket().clear(MOVE_LIST) }
        }
    }

    fun paste() = withDestination("paste here") { dst ->
        val paths = clipboard.value
        transfer(Mode.COPY, paths.map { Entry(it, dst) }, "copy ${Format.count(paths.size, "item")}") {}
    }

    /** Every batch item to the same folder on the [target] side. Items already there stay. */
    fun moveToSide(target: VolumeKind) {
        _prompt.value = null
        val vol = volumes.value.firstOrNull { it.kind == target } ?: return
        val holder = dev.claudio.explore.ops.Volumes(volumes.value)
        val entries = ArrayList<Entry>()
        var already = 0
        for (p in basket.value) {
            val from = holder.of(p) ?: continue
            if (from.kind == target) { already++; continue }
            val rel = from.relOf(p) ?: continue
            entries += Entry(p, vol.abs(Rel.parent(rel)))
        }
        if (entries.isEmpty()) {
            _notice.value = Notice("everything is already on ${vol.label}", null, false)
            viewModelScope.launch { c.db.basket().clear(MOVE_LIST) }
            return
        }
        val label = "move ${Format.count(entries.size, "item")} to ${vol.label}" + if (already > 0) " · $already already there" else ""
        transfer(Mode.MOVE, entries, label) { viewModelScope.launch { c.db.basket().clear(MOVE_LIST) } }
    }

    private fun withDestination(title: String, then: (String) -> Unit) {
        val l = _listing.value ?: return
        val here = l.sidesHere
        when {
            here.isEmpty() -> _notice.value = Notice("this folder isn't on any drive", null, true)
            here.size == 1 -> then(here[0].abs(l.place.rel))
            else -> _prompt.value = Prompt.ChooseSide(title, here) { v -> _prompt.value = null; then(v.abs(l.place.rel)) }
        }
    }

    private fun transfer(mode: Mode, entries: List<Entry>, label: String, onStarted: () -> Unit) {
        viewModelScope.launch {
            val pre = withContext(Dispatchers.IO) { engine.preflight(mode, entries) }
            val needsReview = pre.clashes.isNotEmpty() || pre.warnings.isNotEmpty() || pre.blocked.isNotEmpty() ||
                pre.noSpace.isNotEmpty() || pre.skips.isNotEmpty()
            when {
                !needsReview && pre.entries.isEmpty() -> {
                    _notice.value = Notice(if (pre.alreadyThere.isNotEmpty()) "already here" else "nothing to do", null, false)
                    onStarted()
                }
                !needsReview -> {
                    onStarted()
                    start(pre, emptyMap(), label)
                }
                else -> _prompt.value = Prompt.Review(label, pre) { choices ->
                    _prompt.value = null
                    onStarted()
                    start(pre, choices, label)
                }
            }
        }
    }

    private fun start(pre: Preflight, choices: Map<String, Choice>, label: String) {
        // The folders a move takes things out of: one may be left empty on its side.
        val sources = if (pre.mode == Mode.MOVE) pre.entries.map { it.src.substringBeforeLast('/') }.distinct() else emptyList()
        c.operations.submit(label) { progress, cancelled ->
            run(pre, choices, label, progress, cancelled).also { out ->
                if (sources.isNotEmpty() && out.state == OpState.DONE) {
                    val emptied = emptiedHalves(sources)
                    if (emptied.isNotEmpty()) viewModelScope.launch { offerRemoval(emptied) }
                }
            }
        }
    }

    /**
     * Folders among [dirs] now empty on their side while the same folder still exists on the
     * other side: what's left of a two-sided folder whose contents all moved across. Top-level
     * and protected folders don't count.
     */
    private fun emptiedHalves(dirs: List<String>): List<String> {
        val holder = dev.claudio.explore.ops.Volumes(volumes.value)
        val sides = mergedVolumes()
        return dirs.filter { dir ->
            val v = holder.of(dir) ?: return@filter false
            val rel = v.relOf(dir)?.takeIf { it.isNotEmpty() } ?: return@filter false
            if (v.kind == VolumeKind.USB) return@filter false
            val f = File(dir)
            f.isDirectory && f.list()?.isEmpty() == true &&
                sides.any { it.id != v.id && File(it.abs(rel)).isDirectory } &&
                dev.claudio.explore.domain.Protection.check(v.kind, rel, true) == null
        }
    }

    private fun offerRemoval(dirs: List<String>) {
        val lines = dirs.map { d ->
            val v = volumeOf(d)
            "${v?.relOf(d) ?: d} · ${v?.let(::sideName) ?: ""}"
        }
        _prompt.value = Prompt.Confirm(
            if (dirs.size == 1) "empty folder left" else "empty folders left",
            lines + "" + "Everything in it is on the other side now. The folder there stays.",
            if (dirs.size == 1) "remove it" else "remove them",
            danger = false,
            // Not "cancel": the move is done either way, this only keeps the empty folder.
            dismiss = if (dirs.size == 1) "keep it" else "keep them",
        ) {
            _prompt.value = null
            viewModelScope.launch(Dispatchers.IO) {
                // Only while still empty: something may have arrived meanwhile.
                val gone = dirs.count { d -> File(d).let { it.list()?.isEmpty() == true && it.delete() } }
                withContext(Dispatchers.Main) {
                    refresh()
                    _notice.value = Notice(if (gone == dirs.size) "removed" else "$gone of ${dirs.size} removed", null, false)
                }
            }
        }
    }

    fun cancelRunning() = c.operations.cancel()

    // ------------------------------------------------------------ trash, rename, new folder, pins

    fun trashSelection() {
        val all = selectedPaths()
        if (all.isEmpty()) return
        withoutBlocked(all, "trash") { paths -> viewModelScope.launch {
            val warnings = withContext(Dispatchers.IO) { engine.trashWarnings(paths) }
            val go = { confirmed: Boolean ->
                unselect()
                c.operations.submit("trash ${Format.count(paths.size, "item")}") { _, _ -> trash(paths, confirmed) }
            }
            if (warnings.isEmpty()) go(false)
            else _prompt.value = Prompt.Confirm(
                "protected items",
                warnings.map { "${it.path.substringAfterLast('/')}: ${it.reason}" },
                "trash anyway",
                danger = true,
            ) { _prompt.value = null; go(true) }
        } }
    }

    /**
     * Says up front which items are protected and stay put, then continues with the others
     * (after the user agrees). Nothing happens if every item is protected.
     */
    private fun withoutBlocked(paths: List<String>, verb: String, then: (List<String>) -> Unit) {
        viewModelScope.launch {
            val blocked = withContext(Dispatchers.IO) { engine.blocked(paths) }
            val rest = paths - blocked.map { it.path }.toSet()
            when {
                blocked.isEmpty() -> then(paths)
                rest.isEmpty() -> _prompt.value = Prompt.Confirm(
                    "protected: can't $verb",
                    blockedLines(blocked) + "" + "Protection can be changed in settings.",
                    "ok",
                    danger = false,
                ) { _prompt.value = null }
                else -> _prompt.value = Prompt.Confirm(
                    "some items are protected",
                    blockedLines(blocked) + "" + "These stay where they are.",
                    "$verb the other ${rest.size}",
                    danger = false,
                ) { _prompt.value = null; then(rest) }
            }
        }
    }

    /** "Android · internal, sd card: a standard Android folder", one line per name. */
    private fun blockedLines(blocked: List<Issue>): List<String> =
        blocked.groupBy { it.path.substringAfterLast('/') to it.reason }.map { (k, list) ->
            val sides = list.mapNotNull { volumeOf(it.path)?.let(::sideName) }.distinct().joinToString(", ")
            "${k.first} · $sides: ${k.second}"
        }

    fun askRename() {
        val item = selectedItems().singleOrNull() ?: return
        _prompt.value = Prompt.Name("rename", item.name) { name ->
            if (name == item.name) return@Name null
            dev.claudio.explore.domain.Names.problem(name)?.let { return@Name it }
            _prompt.value = null
            unselect()
            item.copies.forEach { copy ->
                c.operations.submit("rename ${item.name}") { _, _ -> rename(copy.path, name) }
            }
            null
        }
    }

    fun askNewFolder() = withDestination("new folder on") { dir ->
        _prompt.value = Prompt.Name("new folder", "") { name ->
            dev.claudio.explore.domain.Names.problem(name)?.let { return@Name it }
            if (Tree.childNamed(File(dir), name) != null) return@Name "$name is already there"
            _prompt.value = null
            c.operations.submit("new folder $name") { _, _ -> newFolder(dir, name) }
            null
        }
    }

    /** An empty file in the open folder, of a kind Explore can show itself. */
    fun askNewFile() = withDestination("new file on") { dir ->
        val kinds = dev.claudio.explore.domain.FileKind.WRITABLE
        _prompt.value = Prompt.Name("new file", "", note = "name.ext · " + kinds.take(8).joinToString(" ") + " …") { name ->
            dev.claudio.explore.domain.Names.problem(name)?.let { return@Name it }
            val ext = dev.claudio.explore.domain.Names.extension(name)
            if (ext.isEmpty()) return@Name "add an extension, like notes.txt"
            if (ext !in kinds) return@Name ".$ext isn't a text file Explore reads: try txt, md, csv, json…"
            if (Tree.childNamed(File(dir), name) != null) return@Name "$name is already there"
            _prompt.value = null
            c.operations.submit("new file $name") { _, _ ->
                newFile(dir, name).also { out ->
                    // A new file is made to write in it.
                    if (out.state == OpState.DONE) viewModelScope.launch {
                        openText(out.destinations.single())
                        startEdit(0, source = true)
                    }
                }
            }
            null
        }
    }

    /** Info about the open folder, as if it were picked from the folder above. */
    fun folderInfo() {
        val l = _listing.value ?: return
        if (l.place.isRoot && l.place.scope == Scope.Merged) return
        val copies = l.sidesHere.mapNotNull { v -> copyOf(v.abs(l.place.rel)) }
        if (copies.isEmpty()) return
        _prompt.value = Prompt.Info(Item(l.place.name.ifEmpty { driveLabelOf(l.place) }, true, copies), here = true)
    }

    private fun driveLabelOf(p: Place) = (p.scope as? Scope.Drive)?.let { s -> volumes.value.firstOrNull { it.id == s.volumeId }?.label } ?: "drive"

    fun pinSelection() = viewModelScope.launch {
        val p = _place.value
        val start = pins.value.size
        selectedItems().filter { it.isDir }.forEachIndexed { i, item ->
            c.db.pins().insert(PinEntity(scopeKey(p.scope), Rel.join(p.rel, item.name), start + i))
        }
        unselect()
    }

    fun unpin(pin: PinEntity) = viewModelScope.launch { c.db.pins().delete(pin.scope, pin.rel) }

    fun reorderPins(order: List<PinEntity>) = viewModelScope.launch {
        c.db.pins().replaceAll(order.mapIndexed { i, p -> p.copy(position = i) })
    }

    fun openPin(pin: PinEntity) {
        val scope = if (pin.scope == "merged") Scope.Merged else Scope.Drive(pin.scope)
        go(Place(scope, pin.rel))
    }

    /** Opens the folder that holds [path], in the merged tree or on its drive. */
    fun reveal(path: String) {
        val v = volumeOf(path) ?: return
        val rel = v.relOf(path) ?: return
        val scope = if (v.kind == VolumeKind.USB) Scope.Drive(v.id) else Scope.Merged
        go(Place(scope, Rel.parent(rel)))
    }

    /** Opens folder [path] itself. */
    fun openFolder(path: String) {
        val v = volumeOf(path) ?: return
        val rel = v.relOf(path) ?: return
        go(Place(if (v.kind == VolumeKind.USB) Scope.Drive(v.id) else Scope.Merged, rel))
    }

    fun zipSelection() {
        val items = selectedItems()
        val first = items.firstOrNull()?.copies?.firstOrNull() ?: return
        val dir = first.path.substringBeforeLast('/')
        val name = (if (items.size == 1) items[0].name else (dir.substringAfterLast('/').ifEmpty { "archive" })) + ".zip"
        val paths = selectedPaths()
        _prompt.value = null
        unselect()
        c.operations.submit("zip ${Format.count(paths.size, "item")}") { progress, cancelled -> zip(paths, dir, name, progress, cancelled) }
    }

    fun unzipSelection() {
        val copy = selectedItems().singleOrNull()?.copies?.singleOrNull() ?: return
        _prompt.value = null
        unselect()
        c.operations.submit("unzip ${copy.path.substringAfterLast('/')}") { progress, cancelled -> unzip(copy.path, progress, cancelled) }
    }

    fun shareablePaths(): List<String> = selectedItems().filter { !it.isDir }.map { it.copies.single().path }

    fun info() { selectedItems().singleOrNull()?.let { _prompt.value = Prompt.Info(it) } }
    fun prompt(p: Prompt?) { _prompt.value = p }
    fun dismissNotice() { _notice.value = null }
    fun notify(text: String, error: Boolean = false) { _notice.value = Notice(text, null, error) }

    // ------------------------------------------------------------ vault

    fun refreshVault() = viewModelScope.launch(Dispatchers.IO) {
        _vaultEntries.value = if (c.vaultStore.unlocked) c.vaultStore.list() else emptyList()
    }

    /** Returns an error to show, or null once the vault exists and is open. */
    suspend fun createVault(password: CharArray, repeat: CharArray): String? {
        if (password.size < 6) return "at least 6 characters"
        if (!password.contentEquals(repeat)) return "the two passwords differ"
        repeat.fill(' ')
        return try {
            c.createVault(password)
            null
        } catch (e: Exception) {
            e.message ?: "couldn't create the vault"
        }
    }

    suspend fun unlockVault(password: CharArray): String? = try {
        c.unlockVault(password)
        null
    } catch (_: WrongPassword) {
        "wrong password"
    } catch (e: Exception) {
        e.message ?: "couldn't open the vault"
    }

    fun lockVault() = c.lockVault()

    /** Selected files and folders go into the vault: encrypted, checked, then the originals deleted. */
    fun addSelectionToVault() {
        val all = selectedPaths()
        if (all.isEmpty()) return
        _prompt.value = null
        if (!c.vaultStore.exists) {
            show(Screen.VAULT)
            notify("make the vault first, then add files to it")
            return
        }
        val go: () -> Unit = {
            withoutBlocked(all, "vault") { paths -> viewModelScope.launch {
                val warnings = withContext(Dispatchers.IO) { engine.trashWarnings(paths) }
                val run = { confirmed: Boolean ->
                    unselect()
                    c.operations.submit("vault ${Format.count(paths.size, "item")}") { progress, cancelled ->
                        c.vault.add(paths, confirmed, progress, cancelled)
                    }
                }
                if (warnings.isEmpty()) run(false)
                else _prompt.value = Prompt.Confirm(
                    "protected items",
                    warnings.map { "${it.path.substringAfterLast('/')}: ${it.reason}" },
                    "lock them anyway",
                    danger = true,
                ) { _prompt.value = null; run(true) }
            } }
        }
        if (c.vaultStore.unlocked) go()
        else _prompt.value = Prompt.Password("unlock the vault", "unlock & add") { pw ->
            unlockVault(pw)?.let { return@Password it }
            _prompt.value = null
            go()
            null
        }
    }

    fun vaultTakeOut(ids: List<String>) {
        c.operations.submit("take out ${Format.count(ids.size, "file")}") { progress, cancelled -> c.vault.takeOut(ids, progress, cancelled) }
    }

    fun vaultDelete(ids: List<String>) {
        _prompt.value = Prompt.Confirm(
            "delete from the vault",
            listOf("${Format.count(ids.size, "file")} will be deleted for good. The vault has no trash: this can't be undone."),
            "delete",
            danger = true,
        ) {
            _prompt.value = null
            c.operations.submit("delete ${Format.count(ids.size, "file")}") { _, _ -> c.vault.delete(ids) }
        }
    }

    // ------------------------------------------------------------ results, undo, recovery

    private fun onResult(label: String, out: Outcome, message: String? = null) {
        refresh()
        // An undo may have brought back the version before the one on screen.
        if (_screen.value == Screen.TEXT && _editing.value == null) _textVersion.value++
        refreshVault()
        if (out.opId < 0) {
            // A macro: one notice for all of it, and undo puts the whole run back.
            val runId = -out.opId
            val text = buildString {
                append(label)
                append(" · ")
                append(message ?: if (out.done > 0) "done · ${out.done} changed" else "nothing changed")
                if (out.skipped.isNotEmpty()) append(" · ${out.skipped.size} skipped")
                if (out.failed.isNotEmpty()) append(" · ${out.failed.size} failed")
            }
            val undoable = out.state == OpState.DONE || out.state == OpState.FAILED && message == null
            _notice.value = Notice(text, if (undoable && out.done > 0) out.opId else null, out.failed.isNotEmpty(), out.failed + out.skipped)
            return
        }
        val parts = ArrayList<String>()
        when (out.state) {
            OpState.CANCELED -> parts += "canceled after ${out.done}"
            OpState.FAILED -> parts += "$label · ${out.failed.size} failed"
            else -> parts += if (out.done > 0) "$label · done" else "$label · nothing changed"
        }
        if (out.skipped.isNotEmpty()) parts += "${out.skipped.size} skipped"
        if (out.alreadyThere > 0) parts += "${out.alreadyThere} already there"
        viewModelScope.launch {
            val undoable = out.opId > 0 && out.state != OpState.ROLLED_BACK &&
                withContext(Dispatchers.IO) { c.journal.steps(out.opId).isNotEmpty() }
            _notice.value = Notice(parts.joinToString(" · "), if (undoable) out.opId else null, out.failed.isNotEmpty(), out.failed + out.skipped)
        }
    }

    fun undo(opId: Long) {
        _notice.value = null
        if (opId < 0) return macros.undoRun(-opId)
        c.operations.submit("undo") { progress, cancelled ->
            val op = c.journal.op(opId) ?: return@submit Outcome(0, OpState.FAILED, 0, emptyList(), listOf(Issue("", "nothing to undo")), 0, emptyList())
            undo(op, progress, cancelled)
        }
    }

    fun resume(op: OpRecord) {
        _interrupted.value = _interrupted.value - op
        c.operations.submit("resume ${op.label}") { progress, cancelled -> resume(op, progress, cancelled) }
    }

    fun rollback(op: OpRecord) {
        _interrupted.value = _interrupted.value - op
        c.operations.submit("roll back ${op.label}") { progress, cancelled -> undo(op, progress, cancelled) }
    }

    fun dismissInterrupted(op: OpRecord) {
        _interrupted.value = _interrupted.value - op
        viewModelScope.launch(Dispatchers.IO) { c.journal.finish(op.id, OpState.FAILED) }
    }

    /** The volume (and its kind) a path is on. */
    fun volumeOf(path: String): Volume? = dev.claudio.explore.ops.Volumes(volumes.value).of(path)

    fun copyOf(path: String): Copy? {
        val v = volumeOf(path) ?: return null
        val e = Lister.entry(File(path)) ?: return null
        return Copy(v, path, e.size, e.modified, e.created, e.isSymlink)
    }
}
