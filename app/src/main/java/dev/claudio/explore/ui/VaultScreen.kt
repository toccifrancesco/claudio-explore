package dev.claudio.explore.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.claudio.design.TeColors
import dev.claudio.design.TeLabel
import dev.claudio.design.TeShape
import dev.claudio.design.TeType
import dev.claudio.design.quietClickable
import dev.claudio.explore.domain.FileKind
import dev.claudio.explore.domain.Format
import dev.claudio.explore.vault.VaultEntry
import kotlinx.coroutines.launch

private const val LOCK_GLYPH = "M6,11h12v10h-12z M8,11v-3a4,4 0 0 1 8,0v3 M12,15v2"

@Composable
fun VaultScreen(vm: ExploreViewModel) {
    val open by vm.c.vaultOpen.collectAsState()
    if (open) VaultRoom(vm) else VaultDoor(vm)
}

/** The closed vault: a big safe, a password, and (the first time) the warning that counts. */
@Composable
private fun VaultDoor(vm: ExploreViewModel) {
    val exists = remember { vm.c.vaultStore.exists }
    val scope = rememberCoroutineScope()
    var pw by remember { mutableStateOf("") }
    var repeat by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val submit: () -> Unit = {
        if (!busy) {
            busy = true
            scope.launch {
                error = if (exists) vm.unlockVault(pw.toCharArray()) else vm.createVault(pw.toCharArray(), repeat.toCharArray())
                busy = false
                if (error == null) { pw = ""; repeat = "" }
            }
        }
    }
    Column(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState())) {
        ScreenTitle("vault", { vm.show(Screen.BROWSE) })
        Spacer(Modifier.height(28.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            TileIcon(Tile.VAULT, size = 88.dp)
            Spacer(Modifier.width(18.dp))
            Column {
                Text(if (exists) "LOCKED" else "NEW", style = TeType.displayLarge, color = TeColors.White)
                TeLabel(if (exists) "aes-256 · password" else "no vault yet")
            }
        }
        Spacer(Modifier.height(24.dp))
        Text(
            if (exists) "Type the password to open it. It locks again as soon as you leave Explore."
            else "Files you put in the vault are encrypted with your password, names included, and their originals deleted. Only Explore with this password can open them.",
            style = TeType.body,
            color = TeColors.Dim,
        )
        Spacer(Modifier.height(18.dp))
        PasswordField(pw, { pw = it; error = null }, if (exists) "password" else "new password", autofocus = true, onDone = if (exists) submit else null)
        if (!exists) {
            Spacer(Modifier.height(8.dp))
            PasswordField(repeat, { repeat = it; error = null }, "again", onDone = submit)
            Spacer(Modifier.height(16.dp))
            Column(Modifier.fillMaxWidth().border(1.dp, TeColors.Signal, TeShape).padding(12.dp)) {
                TeLabel("no password, no files", color = TeColors.Signal)
                Spacer(Modifier.height(4.dp))
                Text(
                    "A forgotten password can't be recovered by anyone. Deleting an original doesn't wipe flash memory securely.",
                    style = TeType.body,
                    color = TeColors.White,
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        TeLabel(error ?: " ", color = TeColors.Signal)
        Spacer(Modifier.height(10.dp))
        BigKey(
            if (busy) "…" else if (exists) "open" else "make the vault",
            TeColors.White,
            submit,
            Modifier.fillMaxWidth(),
        )
    }
}

@Composable
fun PasswordField(value: String, onChange: (String) -> Unit, hint: String, autofocus: Boolean = false, onDone: (() -> Unit)? = null) {
    val focus = remember { FocusRequester() }
    if (autofocus) LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    Box(Modifier.fillMaxWidth().border(1.dp, TeColors.Dim, TeShape).padding(12.dp)) {
        if (value.isEmpty()) Text(hint, style = TeType.input, color = TeColors.Faint)
        BasicTextField(
            value = value,
            onValueChange = onChange,
            modifier = Modifier.fillMaxWidth().focusRequester(focus),
            singleLine = true,
            textStyle = TeType.input.copy(color = TeColors.White),
            cursorBrush = SolidColor(TeColors.White),
            visualTransformation = PasswordVisualTransformation('●'),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = if (onDone != null) ImeAction.Done else ImeAction.Next),
            keyboardActions = KeyboardActions(onDone = { onDone?.invoke() }),
        )
    }
}

/** A password prompt over the current screen (used when adding files to a locked vault). */
@Composable
fun PasswordPanel(title: String, action: String, onDone: suspend (CharArray) -> String?, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var pw by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val submit: () -> Unit = {
        if (!busy) {
            busy = true
            scope.launch {
                error = onDone(pw.toCharArray())
                busy = false
            }
        }
    }
    Panel(title, onDismiss) {
        PasswordField(pw, { pw = it; error = null }, "password", autofocus = true, onDone = submit)
        Spacer(Modifier.height(6.dp))
        TeLabel(error ?: " ", color = TeColors.Signal)
        Spacer(Modifier.height(8.dp))
        BigKey(if (busy) "…" else action, TeColors.White, submit, Modifier.fillMaxWidth())
    }
}

/** The open vault. Tap opens a file in another app (decrypted on the fly); hold picks. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun VaultRoom(vm: ExploreViewModel) {
    val context = LocalContext.current
    val entries by vm.vaultEntries.collectAsState()
    var picked by remember { mutableStateOf(setOf<String>()) }
    Column(Modifier.fillMaxSize()) {
        ScreenTitle("vault", { vm.show(Screen.BROWSE) }) {
            Row(
                Modifier.height(BarHeight).quietClickable { vm.lockVault(); vm.show(Screen.BROWSE) }.padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LineGlyph(LOCK_GLYPH, size = 16.dp)
                Spacer(Modifier.width(6.dp))
                TeLabel("lock", color = TeColors.White)
            }
        }
        Row(verticalAlignment = Alignment.Bottom, modifier = Modifier.padding(vertical = 6.dp)) {
            Text("${entries.size}", style = TeType.displayLarge, color = TeColors.White)
            TeLabel(if (entries.size == 1) "file" else "files", Modifier.padding(start = 6.dp, bottom = 6.dp))
            Spacer(Modifier.weight(1f))
            Text(Format.size(entries.sumOf { it.size }), style = TeType.display, color = TeColors.Dim)
        }
        Spacer(Modifier.height(6.dp))
        if (entries.isEmpty()) {
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    TeLabel("the vault is empty", color = TeColors.Faint)
                    Spacer(Modifier.height(6.dp))
                    TeLabel("select files, then ⋯ → vault", color = TeColors.Faint)
                }
            }
        } else {
            LazyColumn(Modifier.weight(1f)) {
                items(entries, key = { it.id }) { e ->
                    val on = e.id in picked
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .height(60.dp)
                            .background(if (on) Color(0xFF161616) else TeColors.Black)
                            .combinedClickable(
                                interactionSource = null,
                                indication = null,
                                onLongClick = { picked = if (on) picked - e.id else picked + e.id },
                            ) {
                                when {
                                    picked.isNotEmpty() -> picked = if (on) picked - e.id else picked + e.id
                                    else -> {
                                        vm.c.vaultGrace()
                                        if (!Opener.openVault(context, e.id, e.name)) vm.notify("no app opens this kind of file")
                                    }
                                }
                            },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.width(3.dp).height(60.dp).background(if (on) TeColors.White else TeColors.Black))
                        Spacer(Modifier.width(9.dp))
                        VaultIcon(vm, e, 40.dp)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(e.name.substringAfterLast('/'), style = TeType.body, color = TeColors.White, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                            val folder = e.name.substringBeforeLast('/', "")
                            Text(
                                listOfNotNull(Format.size(e.size), folder.ifEmpty { null }, "in " + Format.date(e.addedAt)).joinToString(" · ").uppercase(),
                                style = TeType.label,
                                color = TeColors.Dim,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
            if (picked.isNotEmpty()) {
                Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    BigKey("take out ${picked.size}", TeColors.White, {
                        vm.vaultTakeOut(picked.toList())
                        picked = emptySet()
                    }, Modifier.weight(1f), sub = "back where they were")
                    BigKey("delete ${picked.size}", TeColors.Signal, {
                        vm.vaultDelete(picked.toList())
                        picked = emptySet()
                    }, Modifier.weight(1f), sub = "for good")
                }
            }
        }
    }
}

@Composable
private fun VaultIcon(vm: ExploreViewModel, e: VaultEntry, size: Dp) {
    val kind = FileKind.of(e.name)
    val thumbs = vm.c.thumbnails
    val bmp by produceState<ImageBitmap?>(thumbs.cachedVault(e.id), e.id) {
        if (value == null && kind == FileKind.IMAGE) value = thumbs.loadVault(e.id) { vm.c.vaultStore.readSmall(e) }
    }
    val b = bmp
    if (b != null) {
        Image(b, null, Modifier.size(size).clip(TeShape), contentScale = ContentScale.Crop)
    } else {
        FileIcon(kind, size = size)
    }
}
