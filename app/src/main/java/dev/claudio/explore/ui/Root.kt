package dev.claudio.explore.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.claudio.design.TeColors
import dev.claudio.design.TeType
import dev.claudio.explore.data.ExploreSettings
import dev.claudio.explore.data.PinEntity
import dev.claudio.explore.domain.FileKind
import dev.claudio.explore.domain.Format
import dev.claudio.explore.domain.Scope
import dev.claudio.explore.domain.VolumeKind
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

val LocalThumbnails = staticCompositionLocalOf<Thumbnails> { error("no thumbnails") }
val LocalSizes = staticCompositionLocalOf<dev.claudio.explore.fs.FolderSizes> { error("no sizes") }

/** The vault arrives in a later milestone: until then its pad isn't shown. */
const val VAULT_READY = true

@Composable
fun ExploreRoot(vm: ExploreViewModel, granted: Boolean, onGrant: () -> Unit, onExit: () -> Unit) {
    val s by vm.settings.collectAsState()
    CompositionLocalProvider(LocalSides provides SidePalette.from(s), LocalThumbnails provides vm.c.thumbnails, LocalSizes provides vm.c.sizes) {
        Box(
            Modifier.fillMaxSize().background(TeColors.Black).windowInsetsPadding(WindowInsets.systemBars),
        ) {
            if (!granted) PermissionScreen(onGrant) else Main(vm, s, onExit)
        }
    }
}

@Composable
private fun PermissionScreen(onGrant: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center) {
        Text("ALL", style = TeType.displayLarge, color = TeColors.White)
        Text("FILES", style = TeType.displayLarge, color = TeColors.White)
        Spacer(Modifier.height(20.dp))
        Text(
            "Explore needs access to all files to show and move them, on the phone and on the SD card. " +
                "It has no internet access: nothing ever leaves the phone.",
            style = TeType.body,
            color = TeColors.Dim,
        )
        Spacer(Modifier.height(24.dp))
        BigKey("grant access", TeColors.White, onGrant, Modifier.fillMaxWidth(), sub = "opens android settings")
    }
}

@Composable
private fun Main(vm: ExploreViewModel, s: ExploreSettings, onExit: () -> Unit) {
    val screen by vm.screen.collectAsState()
    val prompt by vm.prompt.collectAsState()
    val notice by vm.notice.collectAsState()
    val running by vm.running.collectAsState()
    val basket by vm.basket.collectAsState()
    val basketBytes by vm.basketBytes.collectAsState()
    val selection by vm.selection.collectAsState()
    val selecting by vm.selecting.collectAsState()
    val clipboard by vm.clipboard.collectAsState()
    val volumes by vm.volumes.collectAsState()
    val context = LocalContext.current

    BackHandler { if (!vm.back()) onExit() }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                when (screen) {
                    Screen.BROWSE -> Browse(vm, s)
                    Screen.SETTINGS -> SettingsScreen(vm, s)
                    Screen.TRASH -> TrashScreen(vm)
                    Screen.RECENT -> RecentScreen(vm, vm.c.thumbnails)
                    Screen.VAULT -> VaultScreen(vm)
                    Screen.MACRO -> MacroEditor(vm)
                    Screen.MANUAL -> ManualScreen(vm)
                    Screen.TEXT -> TextViewer(vm)
                }
            }
            val picking by vm.macros.picking.collectAsState()
            val place by vm.place.collectAsState()
            val listing by vm.listing.collectAsState()
            val pick = picking
            if (screen == Screen.BROWSE && pick != null && pick.except) {
                val draft by vm.macros.draft.collectAsState()
                ExceptBar(remember(draft, pick) { vm.macros.exceptCount() }, vm.macros::cancelPick)
            } else if (screen == Screen.BROWSE && pick != null) {
                val sides = listing?.sidesHere.orEmpty().joinToString("+") { sideName(it) }
                PickBar(if (pick.trigger) "folder to watch" else if (pick.source) "files from" else "destination", (if (place.rel.isEmpty()) "top" else place.rel) + if (sides.isNotEmpty()) " · $sides" else "", vm.macros::selectHere, vm.macros::cancelPick)
            } else if (screen == Screen.BROWSE) {
                BottomBar(
                    selecting = selecting,
                    selected = selection.size,
                    canPaste = clipboard.isNotEmpty(),
                    onSelect = vm::startSelecting,
                    onUnselect = vm::unselect,
                    onAll = vm::selectAll,
                    onCopy = { vm.copy() },
                    onMove = { vm.addToMove() },
                    onTrash = vm::trashSelection,
                    onMore = { vm.prompt(Prompt.More) },
                    onNewFolder = { vm.askNewFolder() },
                    onNewFile = { vm.askNewFile() },
                    onPaste = { vm.paste() },
                    onStats = { vm.prompt(Prompt.Stats) },
                    // Away from the top, the corner key tells about the folder you're in.
                    onInfo = if (place.isRoot && place.scope == Scope.Merged) null else ({ vm.folderInfo() }),
                    onMacro = if (place.isRoot && place.scope == Scope.Merged && !selecting) ({ vm.macros.create() }) else null,
                )
            }
        }

        // Floating above the toolbar: results, the running operation, the move batch.
        Column(Modifier.align(Alignment.BottomCenter).padding(bottom = if (screen == Screen.BROWSE) 57.dp else 0.dp)) {
            notice?.let { n ->
                NoticeBar(
                    n,
                    onUndo = { n.undoOp?.let(vm::undo) },
                    onDetails = { vm.prompt(Prompt.Issues("details", n.issues)) },
                    onDismiss = vm::dismissNotice,
                )
            }
            running?.let { ProgressPanel(it, vm::cancelRunning) }
            AnimatedVisibility(
                visible = basket.isNotEmpty() && screen == Screen.BROWSE,
                enter = slideInVertically(tween(180)) { it },
                exit = slideOutVertically(tween(140)) { it },
            ) {
                MoveBar(
                    count = basket.size,
                    bytes = basketBytes,
                    onHere = { vm.moveHere() },
                    onSwap = { vm.prompt(Prompt.Swap) },
                    onCancel = { vm.cancelMove() },
                    onList = { vm.prompt(Prompt.Basket) },
                )
            }
        }

        when (val p = prompt) {
            null -> Unit
            is Prompt.ChooseSide -> SidePanel(p.title, p.volumes, p.onPick) { vm.prompt(null) }
            is Prompt.Review -> ReviewPanel(p.title, p.pre, p.onRun) { vm.prompt(null) }
            is Prompt.Confirm -> ConfirmPanel(p.title, p.lines, p.action, p.danger, p.onConfirm, p.dismiss) { vm.prompt(null) }
            is Prompt.Name -> NamePanel(p.title, p.initial, p.onDone, { vm.prompt(null) }, p.note, p.number)
            is Prompt.Info -> InfoPanel(p.item, p.here) { vm.prompt(null) }
            is Prompt.Issues -> IssuesPanel(p.title, p.issues) { vm.prompt(null) }
            is Prompt.Password -> PasswordPanel(p.title, p.action, p.onDone) { vm.prompt(null) }
            is Prompt.MacroReview -> MacroReviewPanel(p)
            is Prompt.Choose -> ChoosePanel(p) { vm.prompt(null) }
            is Prompt.Time -> TimePanel(p) { vm.prompt(null) }
            Prompt.Swap -> SwapPanel(basket, volumes, { vm.moveToSide(it) }) { vm.prompt(null) }
            Prompt.Stats -> StatsPanel(volumes) { vm.prompt(null) }
            Prompt.Basket -> BasketPanel(basket, volumes, { vm.removeFromMove(it) }) { vm.prompt(null) }
            Prompt.View -> {
                val (o, local) = vm.options.collectAsState().value
                ViewPanel(o, local, { vm.setFolderOptions(it) }) { vm.prompt(null) }
            }
            Prompt.More -> {
                val items = vm.selectedItems()
                MorePanel(
                    count = items.size,
                    hasFolders = items.any { it.isDir },
                    hasFiles = items.any { !it.isDir },
                    singleZip = items.size == 1 && !items[0].isDir && FileKind.of(items[0].name) == FileKind.ARCHIVE && items[0].extension == "zip",
                    onRename = { vm.prompt(null); vm.askRename() },
                    onShare = { vm.prompt(null); Opener.share(context, vm.shareablePaths()); vm.unselect() },
                    onInfo = { vm.info() },
                    onPin = { vm.prompt(null); vm.pinSelection() },
                    onZip = { vm.zipSelection() },
                    onUnzip = { vm.unzipSelection() },
                    onVault = { vm.addSelectionToVault() },
                ) { vm.prompt(null) }
            }
        }
    }
}

@Composable
private fun Browse(vm: ExploreViewModel, s: ExploreSettings) {
    val context = LocalContext.current
    val place by vm.place.collectAsState()
    val listing by vm.listing.collectAsState()
    val rows by vm.rows.collectAsState()
    val (options, local) = vm.options.collectAsState().value
    val selection by vm.selection.collectAsState()
    val selecting by vm.selecting.collectAsState()
    val volumes by vm.volumes.collectAsState()
    val pins by vm.pins.collectAsState()
    val interrupted by vm.interrupted.collectAsState()
    val query by vm.search.query.collectAsState()
    val deeper by vm.search.results.collectAsState()
    val walking by vm.search.walking.collectAsState()
    val walked by vm.search.folders.collectAsState()
    val inside by vm.search.inside.collectAsState()
    val reading by vm.search.reading.collectAsState()
    val trash by remember { vm.c.db.trash().observe() }.collectAsState(emptyList())
    val macroList by vm.macros.list.collectAsState()
    val macroRunning by vm.macros.runningId.collectAsState()
    val macroRuns by vm.macros.interrupted.collectAsState()
    val picking by vm.macros.picking.collectAsState()

    val pinSides by produceState(emptyMap<PinEntity, List<dev.claudio.explore.domain.Copy>>(), pins, volumes, s.sides) {
        value = withContext(Dispatchers.IO) {
            val merged = vm.mergedVolumes(volumes, s.sides)
            pins.associateWith { pin ->
                val vols = if (pin.scope == "merged") merged else volumes.filter { it.id == pin.scope }
                vols.filter { File(it.abs(pin.rel)).isDirectory }.map { dev.claudio.explore.domain.Copy(it, it.abs(pin.rel), 0, 0, null) }
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        Spacer(Modifier.height(8.dp))
        TopBar(query, vm.search::set, { vm.prompt(Prompt.View) }, { vm.show(Screen.SETTINGS) }, local)
        val atTop = place.isRoot && place.scope == Scope.Merged
        if (!atTop) {
            Breadcrumb(place, listing?.sidesHere.orEmpty(), driveLabel(place.scope, volumes), { vm.back() }, vm::go)
        } else {
            Spacer(Modifier.height(4.dp))
        }
        val searching = query.isNotBlank()
        val shown = if (searching) rows.filter { it.name.contains(query.trim(), ignoreCase = true) } else rows
        val header: (@Composable () -> Unit)? = if (atTop && !searching) {
            {
                BrowserHeader(
                    Header(interrupted, volumes.filter { it.kind == VolumeKind.USB }, pins, pinSides, s.copy(showVault = s.showVault && VAULT_READY), trash.size),
                    onResume = vm::resume,
                    onRollback = vm::rollback,
                    onDismissOp = vm::dismissInterrupted,
                    onDrive = { vm.go(dev.claudio.explore.domain.Place(Scope.Drive(it.id))) },
                    onPin = vm::openPin,
                    onUnpin = { pin ->
                        vm.prompt(Prompt.Confirm("unpin", listOf("Remove ${pin.rel.substringAfterLast('/')} from pinned? The folder stays where it is."), "unpin", false) {
                            vm.prompt(null)
                            vm.unpin(pin)
                        })
                    },
                    onReorder = vm::reorderPins,
                    onRecent = { vm.show(Screen.RECENT) },
                    onVault = { vm.show(Screen.VAULT) },
                    onTrash = { vm.show(Screen.TRASH) },
                    showPads = true,
                    banners = { macroRuns.forEach { r -> MacroRunBanner(r, { vm.macros.putBack(r) }, { vm.macros.keep(r) }) } },
                    macros = {
                        if (picking == null) MacroSection(macroList, macroRunning, vm.macros::run, vm.macros::stop, vm.macros::edit)
                    },
                )
            }
        } else if (interrupted.isNotEmpty() && !searching) {
            { BrowserHeader(Header(interrupted, emptyList(), emptyList(), emptyMap(), s, 0), vm::resume, vm::rollback, vm::dismissInterrupted, {}, {}, {}, {}, {}, {}, {}, showPads = false) }
        } else null

        val leaving = picking?.except == true
        val draft by vm.macros.draft.collectAsState()
        val leftOut = if (leaving) remember(shown, draft, picking) { vm.macros.exceptKeys(shown) } else emptySet()
        FolderView(
            rows = shown,
            deeper = if (searching) deeper else null,
            deeperLabel = if (searching) {
                (if (walking) "searching subfolders · $walked" else "in subfolders · $walked folders") + " · ${deeper.size} found"
            } else null,
            options = options,
            selection = if (leaving) leftOut else selection,
            selecting = selecting && !leaving,
            gridColumns = s.gridColumns,
            header = header,
            actions = if (leaving) RowActions(
                onOpen = { item -> if (item.isDir) vm.enter(item) else vm.macros.toggleExcept(item) },
                onToggle = { item -> if (item.isDir) vm.enter(item) else vm.macros.toggleExcept(item) },
                onSelection = { keys -> vm.macros.setExceptHere(shown.filter { it.key in keys }, shown) },
            ) else RowActions(
                onOpen = { item ->
                    if (item.isDir) {
                        if (searching && item in deeper) vm.openFolder(item.copies.first().path) else vm.enter(item)
                    } else if (!vm.openFile(context, item.copies.single().path)) {
                        vm.notify("no app opens this kind of file")
                    }
                },
                onToggle = vm::toggle,
                onSelection = vm::setSelection,
            ),
            thumbnails = vm.c.thumbnails,
            modifier = Modifier.weight(1f),
            inside = if (searching) inside else null,
            insideLabel = if (!searching) null else reading?.let { (d, t) -> "reading inside files · $d / $t · ${inside.size} found" }
                ?: if (inside.isNotEmpty()) "inside files · ${inside.size} found" else null,
            rowSubtitle = if (searching) { item ->
                val excerpt = vm.search.excerpts[item.key]
                if (excerpt != null && item in inside) excerpt
                else if (item in deeper) {
                    val c = item.copies.first()
                    (if (item.isDir) "" else Format.size(c.size) + " · ") + (c.volume.relOf(c.path.substringBeforeLast('/')) ?: "")
                } else null
            } else null,
        )
    }
}
