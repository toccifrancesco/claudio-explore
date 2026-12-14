package dev.claudio.explore.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.claudio.design.BackGlyph
import dev.claudio.design.TeButton
import dev.claudio.design.TeColors
import dev.claudio.design.TeLabel
import dev.claudio.design.TeShape
import dev.claudio.design.TeType
import dev.claudio.design.quietClickable
import dev.claudio.explore.data.ExploreSettings
import dev.claudio.explore.data.TreeSides
import dev.claudio.explore.data.toRecord
import dev.claudio.explore.domain.Copy
import dev.claudio.explore.domain.FileKind
import dev.claudio.explore.domain.Format
import dev.claudio.explore.domain.Item
import dev.claudio.explore.domain.ProtectionMode
import dev.claudio.explore.domain.VolumeKind
import dev.claudio.explore.fs.MediaQueries
import dev.claudio.explore.ops.Trash
import dev.claudio.explore.ops.TrashRecord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun ScreenTitle(title: String, onBack: () -> Unit, right: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().height(BarHeight), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(BarHeight).quietClickable(onBack), contentAlignment = Alignment.Center) { BackGlyph() }
        Text(title.uppercase(), style = TeType.title, color = TeColors.White, modifier = Modifier.weight(1f))
        right()
    }
}

// ------------------------------------------------------------ settings

@Composable
fun SettingsScreen(vm: ExploreViewModel, s: ExploreSettings) {
    val scope = rememberCoroutineScope()
    val repo = vm.c.settingsRepo
    val context = LocalContext.current
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 40.dp)) {
        ScreenTitle("settings", { vm.show(Screen.BROWSE) })

        Section("internal storage color")
        ColorPicker(s.internalColor) { scope.launch { repo.setColors(it, null) } }
        Section("sd card color")
        ColorPicker(s.sdColor) { scope.launch { repo.setColors(null, it) } }
        Spacer(Modifier.height(10.dp))
        TeButton("reset colors", { scope.launch { repo.resetColors() } })

        Section("the tree shows")
        Choices(TreeSides.entries.map { it.label }, TreeSides.entries.indexOf(s.sides)) { scope.launch { repo.setSides(TreeSides.entries[it]) } }

        Section("global view · every folder")
        Text(
            "Applying these replaces every folder's own view options.",
            style = TeType.body,
            color = TeColors.Dim,
        )
        Spacer(Modifier.height(8.dp))
        ViewOptionsEditor(s.global) { vm.setGlobalOptions(it) }

        Section("grid columns")
        Choices(listOf("2", "3", "4", "5"), s.gridColumns - 2) { scope.launch { repo.setGridColumns(it + 2) } }

        Section("pinned extras")
        Toggle("recent files", s.showRecent) { scope.launch { repo.setShowRecent(it) } }
        Toggle("vault", s.showVault) { scope.launch { repo.setShowVault(it) } }
        Toggle("trash", s.showTrash) { scope.launch { repo.setShowTrash(it) } }

        Section("protected folders")
        Text(
            "Android's own folders, apps' folders and chat backups, the drive roots and the standard folders themselves. Their contents you put there (photos, downloads, documents) are always free.",
            style = TeType.body,
            color = TeColors.Dim,
        )
        Spacer(Modifier.height(8.dp))
        Choices(ProtectionMode.entries.map { it.label }, ProtectionMode.entries.indexOf(s.protection)) {
            scope.launch { repo.setProtection(ProtectionMode.entries[it]) }
        }

        Section("safety")
        Toggle("check every copy (sha-256) before deleting the original", s.verifyCopies) { scope.launch { repo.setVerify(it) } }

        Section("previews")
        var used by remember { mutableLongStateOf(0L) }
        LaunchedEffect(Unit) { used = withContext(Dispatchers.IO) { vm.c.thumbnails.diskBytes() } }
        Text("Cache: ${Format.size(used)} of ${s.thumbCacheMb} MB", style = TeType.body, color = TeColors.Dim)
        Spacer(Modifier.height(8.dp))
        Choices(listOf("50 MB", "200 MB", "500 MB", "1 GB"), listOf(50, 200, 500, 1000).indexOf(s.thumbCacheMb)) {
            scope.launch { repo.setThumbCacheMb(listOf(50, 200, 500, 1000)[it]) }
        }
        Spacer(Modifier.height(8.dp))
        TeButton("clear cache", {
            scope.launch {
                withContext(Dispatchers.IO) { vm.c.thumbnails.clear() }
                used = 0
            }
        })

        Section("about")
        val version = remember { context.packageManager.getPackageInfo(context.packageName, 0).versionName }
        Text(
            "Explore $version — part of claudio. Works offline: no internet access at all.\nType: Space Mono & Doto, SIL Open Font License.",
            style = TeType.body,
            color = TeColors.Dim,
        )
    }
}

@Composable
private fun Choices(labels: List<String>, selected: Int, onPick: (Int) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        labels.forEachIndexed { i, l -> Chip(l, i == selected, TeColors.White) { onPick(i) } }
    }
}

@Composable
private fun Toggle(label: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(44.dp).quietClickable { onChange(!on) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = TeType.input, color = TeColors.White, modifier = Modifier.weight(1f))
        Box(
            Modifier.width(44.dp).height(22.dp).border(1.dp, if (on) TeColors.White else TeColors.Dim, TeShape).padding(3.dp),
            contentAlignment = if (on) Alignment.CenterEnd else Alignment.CenterStart,
        ) {
            Box(Modifier.size(16.dp).background(if (on) TeColors.White else TeColors.Dim, TeShape))
        }
    }
}

@Composable
private fun ColorPicker(current: Long, onPick: (Long) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        PresetColors.forEach { argb ->
            val on = argb == current
            Box(
                Modifier
                    .size(32.dp)
                    .border(if (on) 2.dp else 0.dp, if (on) TeColors.White else Color.Transparent, TeShape)
                    .padding(if (on) 4.dp else 0.dp)
                    .background(Color(argb), TeShape)
                    .quietClickable { onPick(argb) },
            )
        }
    }
    Spacer(Modifier.height(10.dp))
    val formatted = "#%06X".format(current and 0xFFFFFF)
    var text by remember(current) { mutableStateOf(formatted) }
    val valid = Regex("#?[0-9A-Fa-f]{6}").matches(text)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(20.dp).background(Color(current), TeShape))
        Spacer(Modifier.width(10.dp))
        BasicTextField(
            value = text,
            onValueChange = { v ->
                text = v.take(7).uppercase()
                if (Regex("#?[0-9A-Fa-f]{6}").matches(text)) onPick(0xFF000000 or text.removePrefix("#").toLong(16))
            },
            modifier = Modifier.width(120.dp).border(1.dp, if (valid) TeColors.Line else TeColors.Signal, TeShape).padding(horizontal = 10.dp, vertical = 8.dp),
            singleLine = true,
            textStyle = TeType.input.copy(color = TeColors.White),
            cursorBrush = SolidColor(TeColors.White),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, imeAction = ImeAction.Done),
        )
    }
}

// ------------------------------------------------------------ trash

@Composable
fun TrashScreen(vm: ExploreViewModel) {
    val records by remember { vm.c.db.trash().observe() }.collectAsState(emptyList())
    var picked by remember { mutableStateOf(setOf<String>()) }
    val sides = LocalSides.current
    val now = System.currentTimeMillis()
    Column(Modifier.fillMaxSize()) {
        ScreenTitle("trash", { vm.show(Screen.BROWSE) }) {
            if (records.isNotEmpty()) TeLabel(Format.size(records.sumOf { it.size }), Modifier.padding(end = 12.dp))
        }
        Text(
            "Items stay here 30 days, then they're deleted for good. Each drive keeps its own trash, so trashing is instant.",
            style = TeType.body,
            color = TeColors.Dim,
        )
        Spacer(Modifier.height(10.dp))
        if (records.isEmpty()) {
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) { TeLabel("the trash is empty", color = TeColors.Faint) }
        } else {
            LazyColumn(Modifier.weight(1f)) {
                items(records.map(::toRecord), key = { it.id }) { r ->
                    val on = r.id in picked
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .height(56.dp)
                            .background(if (on) Color(0xFF161616) else TeColors.Black)
                            .clickable(interactionSource = null, indication = null) { picked = if (on) picked - r.id else picked + r.id },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.width(3.dp).height(56.dp).background(if (on) TeColors.White else TeColors.Black))
                        Spacer(Modifier.width(9.dp))
                        if (r.isDir) FolderIcon(setOf(kindOf(vm, r)), sides, null, size = 36.dp) else FileIcon(FileKind.of(r.name), size = 36.dp)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                SideMark(kindOf(vm, r), sides, Modifier.padding(end = 6.dp))
                                Text(r.name, style = TeType.body, color = TeColors.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            TeLabel("${Format.size(r.size)} · ${daysLeft(r, now)} days left · from ${fromLabel(vm, r)}")
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val targets = if (picked.isEmpty()) records.map { it.id } else picked.toList()
                BigKey(if (picked.isEmpty()) "restore all" else "restore ${picked.size}", TeColors.White, {
                    vm.c.operations.submit("restore ${Format.count(targets.size, "item")}") { _, _ -> restore(targets) }
                    picked = emptySet()
                }, Modifier.weight(1f))
                BigKey(if (picked.isEmpty()) "empty trash" else "delete ${picked.size}", TeColors.Signal, {
                    vm.prompt(
                        Prompt.Confirm(
                            "delete for good",
                            listOf("${Format.count(targets.size, "item")} will be deleted for good. This can't be undone."),
                            "delete",
                            danger = true,
                        ) {
                            vm.prompt(null)
                            vm.c.operations.submit("delete ${Format.count(targets.size, "item")}") { _, _ ->
                                targets.forEach { runCatching { vm.c.env.trash.deleteForever(it) } }
                                dev.claudio.explore.ops.Outcome(0, dev.claudio.explore.ops.OpState.DONE, targets.size, emptyList(), emptyList(), 0, emptyList())
                            }
                            picked = emptySet()
                        },
                    )
                }, Modifier.weight(1f))
            }
        }
    }
}

private fun fromLabel(vm: ExploreViewModel, r: TrashRecord): String {
    val v = vm.volumes.value.firstOrNull { it.id == r.volumeId }
    val parent = v?.relOf(r.originalPath.substringBeforeLast('/'))
    return when {
        v == null -> r.originalPath.substringBeforeLast('/')
        parent.isNullOrEmpty() -> sideName(v)
        else -> parent.substringAfterLast('/')
    }
}

private fun kindOf(vm: ExploreViewModel, r: TrashRecord): VolumeKind =
    vm.volumes.value.firstOrNull { it.id == r.volumeId }?.kind ?: VolumeKind.USB

private fun daysLeft(r: TrashRecord, now: Long) = (Trash.KEEP_DAYS - (now - r.trashedAt) / Trash.DAY_MS).coerceAtLeast(0)

// ------------------------------------------------------------ recent

@Composable
fun RecentScreen(vm: ExploreViewModel, thumbnails: Thumbnails) {
    val context = LocalContext.current
    val items by produceState<List<Item>?>(null) {
        value = withContext(Dispatchers.IO) {
            MediaQueries(context).recent().mapNotNull { r ->
                val v = vm.volumeOf(r.path) ?: return@mapNotNull null
                Item(r.path.substringAfterLast('/'), false, listOf(Copy(v, r.path, r.size, r.modified, null)))
            }
        }
    }
    val selection by vm.selection.collectAsState()
    Column(Modifier.fillMaxSize()) {
        ScreenTitle("recent", { vm.show(Screen.BROWSE) })
        val list = items
        if (list == null) {
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) { TeLabel("looking…") }
        } else {
            FolderView(
                rows = list,
                deeper = null,
                deeperLabel = null,
                options = dev.claudio.explore.domain.ViewOptions(),
                selection = selection,
                selecting = false,
                gridColumns = 3,
                header = null,
                actions = RowActions(
                    onOpen = { if (!vm.openFile(context, it.copies.single().path)) vm.notify("no app opens this file") },
                    onToggle = { vm.reveal(it.copies.single().path) },
                    // Holding a recent file opens the folder it's in.
                    onSelection = { keys -> list.firstOrNull { it.key in keys }?.let { vm.reveal(it.copies.single().path) } },
                ),
                thumbnails = thumbnails,
                modifier = Modifier.weight(1f),
                rowSubtitle = { item ->
                    val c = item.copies.single()
                    Format.date(c.modified) + " · " + (c.volume.relOf(c.path.substringBeforeLast('/'))?.ifEmpty { "/" } ?: "")
                },
            )
        }
    }
}
