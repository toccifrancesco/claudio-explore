package dev.claudio.explore.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.claudio.design.TeColors
import dev.claudio.explore.domain.FileKind
import dev.claudio.explore.domain.Rel
import dev.claudio.explore.domain.VolumeKind

/*
 * Explore's icon family. Everything sits on a 24-unit grid: flat color tiles and folders with
 * a black glyph punched on top, the way TE devices print a symbol on a colored key.
 * Path data uses SVG syntax, so the set can be previewed outside the app.
 */

object IconPaths {
    /** A sheet of paper with the top-right corner cut. */
    const val FILE = "M5,2h10l6,6v12a2,2 0 0 1 -2,2h-14a2,2 0 0 1 -2,-2v-16a2,2 0 0 1 2,-2z"
    const val FILE_FOLD = "M15,2v4a2,2 0 0 0 2,2h4z"
    const val FOLDER_BACK = "M2,6a2,2 0 0 1 2,-2h5.5l2,2.5h8.5a2,2 0 0 1 2,2v9.5a2,2 0 0 1 -2,2h-16a2,2 0 0 1 -2,-2z"
    const val FOLDER_FRONT = "M2,10a1.5,1.5 0 0 1 1.5,-1.5h17a1.5,1.5 0 0 1 1.5,1.5v8a2,2 0 0 1 -2,2h-16a2,2 0 0 1 -2,-2z"
    const val TILE = "M4,2h16a2,2 0 0 1 2,2v16a2,2 0 0 1 -2,2h-16a2,2 0 0 1 -2,-2v-16a2,2 0 0 1 2,-2z"

    // File glyphs: drawn on the sheet, roughly inside x 7..17, y 9..20.
    const val IMAGE = "M6.5,19.5l3.7,-5l2.8,3l1.8,-2.2l3.7,4.2z M9.6,11.6a1.6,1.6 0 1 1 0.01,0z"
    const val VIDEO = "M9.5,10.5v8l6.5,-4z"
    const val AUDIO = "M11,10h5v2.4h-3v6.1a2.4,2.4 0 1 1 -2,-2.4z"
    const val PDF = "M8,10h4.5a3,3 0 0 1 0,6h-2.5v3.5h-2z M10,12v2h2.5a1,1 0 0 0 0,-2z"
    const val DOC = "M7,10h10v1.8h-10z M7,13.4h10v1.8h-10z M7,16.8h10v1.8h-10z"
    const val SHEET = "M7,10h4.2v3h-4.2z M12.8,10h4.2v3h-4.2z M7,14.4h4.2v3h-4.2z M12.8,14.4h4.2v3h-4.2z M7,18.8h4.2v1.4h-4.2z M12.8,18.8h4.2v1.4h-4.2z"
    const val SLIDES = "M6.5,10h11v7h-11z M11.2,17h1.6v2.4h2v1.4h-5.6v-1.4h2z"
    const val TEXT = "M7,10h10v2.2h-3.9v8h-2.2v-8h-3.9z"
    const val CODE = "M10.2,11l1.3,1.3l-2.2,2.2l2.2,2.2l-1.3,1.3l-3.5,-3.5z M13.8,11l3.5,3.5l-3.5,3.5l-1.3,-1.3l2.2,-2.2l-2.2,-2.2z"
    const val EBOOK = "M6.5,11c2,-1.2 3.8,-1.2 5,0v8.5c-1.2,-1 -3,-1 -5,0z M17.5,11c-2,-1.2 -3.8,-1.2 -5,0v8.5c1.2,-1 3,-1 5,0z"
    const val ARCHIVE = "M11,9h2v1.6h-2z M11,11.6h2v1.6h-2z M11,14.2h2v1.6h-2z M10,16.8h4v3.4h-4z"
    const val APK = "M7,18.5a5,5 0 0 1 10,0z M9.6,11.2l1.2,1.8 M14.4,11.2l-1.2,1.8"
    const val FONT = "M11,10h2l4,10h-2.2l-0.9,-2.4h-3.8l-0.9,2.4h-2.2z M10.8,15.6h2.4l-1.2,-3.2z"
    const val CONTACT = "M12,10a2.6,2.6 0 1 1 -0.01,0z M7,20.5a5,4.2 0 0 1 10,0z"
    const val CALENDAR = "M7,10.5h10v2.6h-10z M7,14.2h2.4v2.2h-2.4z M10.8,14.2h2.4v2.2h-2.4z M14.6,14.2h2.4v2.2h-2.4z M7,17.6h2.4v2.2h-2.4z M10.8,17.6h2.4v2.2h-2.4z"
    const val TORRENT = "M11,9.5h2v5.5h3l-4,4l-4,-4h3z M7,19.8h10v1.4h-10z"
    const val UNKNOWN = "M8,14h2.2v2.2h-2.2z M10.9,14h2.2v2.2h-2.2z M13.8,14h2.2v2.2h-2.2z"

    // Special-folder glyphs: drawn on the folder's front panel, around y 10..19.
    const val G_CAMERA = "M7.5,12h2.2l1,-1.3h2.6l1,1.3h2.2v6h-9z M12,13.4a1.6,1.6 0 1 0 0.01,0z"
    const val G_PICTURES = "M7,18l3,-4l2.3,2.4l1.5,-1.8l3.2,3.4z M9.7,11.9a1.2,1.2 0 1 1 0.01,0z"
    const val G_DOWNLOAD = "M11,10.5h2v4h2.5l-3.5,3.6l-3.5,-3.6h2.5z"
    const val G_DOCUMENTS = "M8,11.2h8v1.5h-8z M8,14.1h8v1.5h-8z M8,17h5v1.5h-5z"
    const val G_MUSIC = "M11.2,10.6h4.3v2h-2.6v4.8a2,2 0 1 1 -1.7,-2z"
    const val G_MOVIES = "M10,11v7l5.6,-3.5z"
    const val G_APP = "M8.5,11h3v3h-3z M12.5,11h3v3h-3z M8.5,15h3v3h-3z M12.5,15h3v3h-3z"
    const val G_ANDROID = "M7.5,17.5a4.5,4.5 0 0 1 9,0z"
    const val G_AUDIO_SET = "M8,13h1.6v5h-1.6z M10.4,11h1.6v7h-1.6z M12.8,14h1.6v4h-1.6z M15.2,12h1.6v6h-1.6z"

    // Tiles for things that aren't plain folders.
    const val G_CLOCK = "M12,6.5a5.5,5.5 0 1 1 -0.01,0z M11.2,9h1.6v3.6l2.6,1.6l-0.8,1.3l-3.4,-2.1z"
    const val G_SAFE = "M6,7h12v10h-12z M12,9.2a2.8,2.8 0 1 0 0.01,0z M12,10.6a1.4,1.4 0 1 1 -0.01,0z M7.5,17h2v1.5h-2z M14.5,17h2v1.5h-2z"
    const val G_TRASH = "M8,8h8l-0.8,10h-6.4z M7,6h10v1.2h-10z M10.5,4.8h3v1.2h-3z"
    const val G_USB = "M10,4h4v4h-4z M8.5,8h7v9a3.5,3.5 0 0 1 -7,0z"

    // UI glyphs (stroked, on the 24 grid).
    const val SORT = "M4,7h16 M4,12h10 M4,17h5"
    const val GRID = "M4,4h7v7h-7z M13,4h7v7h-7z M4,13h7v7h-7z M13,13h7v7h-7z"
    const val LIST = "M4,6h16 M4,12h16 M4,18h16"
    const val STATS = "M5,20v-6 M10,20v-12 M15,20v-9 M20,20v-15"
    const val SWAP = "M4,8h14 M14,4l4,4l-4,4 M20,16h-14 M10,12l-4,4l4,4"
    const val MORE = "M5,12h0.01 M12,12h0.01 M19,12h0.01"
    const val EYE = "M2,12c3,-6 17,-6 20,0c-3,6 -17,6 -20,0z M12,9.5a2.5,2.5 0 1 1 -0.01,0z"

    // Toolbar keys (stroked).
    const val K_SELECT = "M4,4h16v16h-16z M8,12l3,3l5,-6"
    const val K_UNSELECT = "M4,4h16v16h-16z M9,9l6,6 M15,9l-6,6"
    const val K_ALL = "M4,4h6v6h-6z M14,4h6v6h-6z M4,14h6v6h-6z M14,14h6v6h-6z"
    const val K_COPY = "M9,9h11v11h-11z M5,15v-11h11"
    const val K_MOVE = "M3,12h11 M10,8l4,4l-4,4 M17,4h3v16h-3"
    const val K_TRASH = "M5,7h14 M10,4h4 M7,7l1,13h8l1,-13"
    const val K_NEW_FOLDER = "M3,6h6l2,2h10v12h-18z M12,11v6 M9,14h6"
    const val K_NEW_FILE = "M6,3h8l5,5v13h-13z M14,3v5h5 M12.5,11v7 M9,14.5h7"
    const val K_INFO = "M12,3a9,9 0 1 1 -0.01,0z M12,10.5v6.5 M12,7.2v0.01"
    const val K_PASTE = "M6,5h12v16h-12z M9,3h6v3h-6z M9,12h6 M9,16h4"
    const val K_HERE = "M12,3v12 M7,10l5,5l5,-5 M4,20h16"
    const val K_CLOSE = "M6,6l12,12 M18,6l-12,12"
    const val K_UP = "M6,15l6,-6l6,6"
    const val K_DOWN = "M6,9l6,6l6,-6"

    // Side marks, on a 12-unit grid.
    /** A memory chip: internal storage. */
    const val SIDE_INTERNAL = "M3,3h6v6h-6z M4,1h1v2h-1z M7,1h1v2h-1z M4,9h1v2h-1z M7,9h1v2h-1z M1,4h2v1h-2z M1,7h2v1h-2z M9,4h2v1h-2z M9,7h2v1h-2z"
    /** An SD card with its cut corner and contacts. */
    const val SIDE_SD = "M2.5,1h5l2.5,2.5v7.5h-7.5z M4,2v2h0.9v-2z M5.6,2v2h0.9v-2z"
    /** A USB plug. */
    const val SIDE_USB = "M4,1h4v3h-4z M3,4h6v4.5a3,3 0 0 1 -6,0z"
}

private val parsed = HashMap<String, Path>()

/** Parses SVG path data once and keeps it. */
fun pathOf(d: String): Path = parsed.getOrPut(d) { PathParser().parsePathString(d).toPath() }

/** Draws [d] (a [grid]-unit path) scaled to this canvas. */
fun DrawScope.drawGlyph(d: String, color: Color, grid: Float = 24f, evenOdd: Boolean = false) {
    scale(size.width / grid, size.height / grid, pivot = Offset.Zero) {
        val p = pathOf(d)
        p.fillType = if (evenOdd) PathFillType.EvenOdd else PathFillType.NonZero
        drawPath(p, color)
    }
}

fun DrawScope.strokeGlyph(d: String, color: Color, width: Float = 1.8f, grid: Float = 24f) {
    scale(size.width / grid, size.height / grid, pivot = Offset.Zero) {
        drawPath(pathOf(d), color, style = Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

/** The color of each file kind: one strong color per kind, used on its icon only. */
fun kindColor(kind: FileKind): Color = when (kind) {
    FileKind.IMAGE -> Color(0xFFFFD400)
    FileKind.VIDEO -> Color(0xFFFF2E2E)
    FileKind.AUDIO -> Color(0xFF8A5CFF)
    FileKind.PDF -> Color(0xFFFF5A3C)
    FileKind.DOC -> Color(0xFFF2F2F2)
    FileKind.SHEET -> Color(0xFF00C27A)
    FileKind.SLIDES -> Color(0xFFFF9500)
    FileKind.TEXT -> Color(0xFFB8B8B8)
    FileKind.CODE -> Color(0xFF00B4FF)
    FileKind.EBOOK -> Color(0xFFC9A0FF)
    FileKind.ARCHIVE -> Color(0xFFC8955A)
    FileKind.APK -> Color(0xFF3DDC84)
    FileKind.FONT -> Color(0xFFE8E8E8)
    FileKind.CONTACT -> Color(0xFFFF8FC8)
    FileKind.CALENDAR -> Color(0xFFFF6B6B)
    FileKind.TORRENT -> Color(0xFF6B7CFF)
    FileKind.UNKNOWN -> Color(0xFF5A5A5A)
}

private fun glyphOf(kind: FileKind): String = when (kind) {
    FileKind.IMAGE -> IconPaths.IMAGE
    FileKind.VIDEO -> IconPaths.VIDEO
    FileKind.AUDIO -> IconPaths.AUDIO
    FileKind.PDF -> IconPaths.PDF
    FileKind.DOC -> IconPaths.DOC
    FileKind.SHEET -> IconPaths.SHEET
    FileKind.SLIDES -> IconPaths.SLIDES
    FileKind.TEXT -> IconPaths.TEXT
    FileKind.CODE -> IconPaths.CODE
    FileKind.EBOOK -> IconPaths.EBOOK
    FileKind.ARCHIVE -> IconPaths.ARCHIVE
    FileKind.APK -> IconPaths.APK
    FileKind.FONT -> IconPaths.FONT
    FileKind.CONTACT -> IconPaths.CONTACT
    FileKind.CALENDAR -> IconPaths.CALENDAR
    FileKind.TORRENT -> IconPaths.TORRENT
    FileKind.UNKNOWN -> IconPaths.UNKNOWN
}

@Composable
fun FileIcon(kind: FileKind, modifier: Modifier = Modifier, size: Dp = 40.dp) {
    Canvas(modifier.size(size)) {
        val c = kindColor(kind)
        drawGlyph(IconPaths.FILE, c)
        drawGlyph(IconPaths.FILE_FOLD, lerp(c, Color.Black, 0.35f))
        if (kind == FileKind.APK) {
            drawGlyph("M7,18.5a5,5 0 0 1 10,0z", Color.Black)
            strokeGlyph("M9.6,11.6l1.1,1.7 M14.4,11.6l-1.1,1.7", Color.Black, 1.1f)
        } else {
            drawGlyph(glyphOf(kind), Color.Black, evenOdd = kind == FileKind.PDF || kind == FileKind.FONT || kind == FileKind.IMAGE)
        }
    }
}

/** Folders that get their own glyph. */
enum class Special { CAMERA, PICTURES, DOWNLOAD, DOCUMENTS, MUSIC, MOVIES, APP, ANDROID, SOUNDS }

fun specialOf(rel: String): Special? {
    val parts = Rel.segments(Rel.key(rel))
    return when {
        parts.size == 1 -> when (parts[0]) {
            "dcim" -> Special.CAMERA
            "pictures" -> Special.PICTURES
            "download" -> Special.DOWNLOAD
            "documents" -> Special.DOCUMENTS
            "music", "audiobooks", "podcasts", "recordings" -> Special.MUSIC
            "movies" -> Special.MOVIES
            "android" -> Special.ANDROID
            "alarms", "notifications", "ringtones" -> Special.SOUNDS
            else -> null
        }
        parts.size == 2 && parts[0] == "dcim" && parts[1] == "camera" -> Special.CAMERA
        parts.size == 3 && parts[0] == "android" && parts[1] == "media" -> Special.APP
        else -> null
    }
}

private fun glyphOf(s: Special): String = when (s) {
    Special.CAMERA -> IconPaths.G_CAMERA
    Special.PICTURES -> IconPaths.G_PICTURES
    Special.DOWNLOAD -> IconPaths.G_DOWNLOAD
    Special.DOCUMENTS -> IconPaths.G_DOCUMENTS
    Special.MUSIC -> IconPaths.G_MUSIC
    Special.MOVIES -> IconPaths.G_MOVIES
    Special.APP -> IconPaths.G_APP
    Special.ANDROID -> IconPaths.G_ANDROID
    Special.SOUNDS -> IconPaths.G_AUDIO_SET
}

/**
 * A folder colored by where it lives: internal blue, SD magenta, white on a USB drive. On
 * both sides it's split by how much each side holds ([split]: the internal share, 0..1),
 * down the middle until that's known. A thin slice always stays, so both sides show.
 */
@Composable
fun FolderIcon(kinds: Set<VolumeKind>, palette: SidePalette, special: Special?, modifier: Modifier = Modifier, size: Dp = 40.dp, split: Float? = null) {
    Canvas(modifier.size(size)) {
        val colors = palette.colorsOf(kinds)
        val back = lerp(colors.first(), Color.Black, 0.45f)
        drawGlyph(IconPaths.FOLDER_BACK, back)
        if (colors.size == 1) {
            drawGlyph(IconPaths.FOLDER_FRONT, colors[0])
        } else {
            // The front panel spans x 2..22 of the 24 grid: the split is measured across it.
            val share = (split ?: 0.5f).coerceIn(0.08f, 0.92f)
            val x = this.size.width * (2f + 20f * share) / 24f
            clipRect(right = x) { drawGlyph(IconPaths.FOLDER_FRONT, colors[0]) }
            clipRect(left = x) { drawGlyph(IconPaths.FOLDER_FRONT, colors[1]) }
        }
        if (special != null) drawGlyph(glyphOf(special), Color.Black, evenOdd = special == Special.CAMERA || special == Special.PICTURES)
    }
}

/** Signature tiles for Recent, Vault, Trash and USB drives. */
enum class Tile(val color: Color, val glyph: String) {
    RECENT(Color(0xFFFFD400), IconPaths.G_CLOCK),
    VAULT(Color(0xFFE6E6E6), IconPaths.G_SAFE),
    TRASH(TeColors.Signal, IconPaths.G_TRASH),
    USB(Color(0xFFE6E6E6), IconPaths.G_USB),
}

@Composable
fun TileIcon(tile: Tile, modifier: Modifier = Modifier, size: Dp = 40.dp) {
    Canvas(modifier.size(size)) {
        drawGlyph(IconPaths.TILE, tile.color)
        // The glyphs are drawn on a 24 grid, centered a little higher than the tile.
        scale(0.78f, 0.78f, pivot = Offset(this.size.width / 2, this.size.height * 0.52f)) {
            drawGlyph(tile.glyph, Color.Black, evenOdd = true)
        }
    }
}

/** The small side marks before a name: chip for internal, card for SD, plug for USB. */
@Composable
fun SideMark(kind: VolumeKind, palette: SidePalette, modifier: Modifier = Modifier, size: Dp = 11.dp) {
    Canvas(modifier.size(size)) {
        val d = when (kind) {
            VolumeKind.INTERNAL -> IconPaths.SIDE_INTERNAL
            VolumeKind.SD -> IconPaths.SIDE_SD
            VolumeKind.USB -> IconPaths.SIDE_USB
        }
        drawGlyph(d, palette.of(kind), grid = 12f, evenOdd = kind == VolumeKind.SD)
    }
}

@Composable
fun LineGlyph(d: String, modifier: Modifier = Modifier, color: Color = TeColors.White, size: Dp = 18.dp, width: Float = 1.8f) {
    Canvas(modifier.size(size)) { strokeGlyph(d, color, width) }
}
