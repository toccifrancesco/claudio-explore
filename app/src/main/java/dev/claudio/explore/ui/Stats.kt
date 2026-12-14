package dev.claudio.explore.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.claudio.design.TeColors
import dev.claudio.design.TeLabel
import dev.claudio.design.TeShape
import dev.claudio.design.TeType
import dev.claudio.explore.domain.Blocks
import dev.claudio.explore.domain.Format
import dev.claudio.explore.domain.StatGroup
import dev.claudio.explore.domain.Volume
import dev.claudio.explore.domain.VolumeKind
import dev.claudio.explore.fs.MediaQueries
import dev.claudio.explore.fs.Space
import dev.claudio.explore.fs.spaceOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Stats colors: the same hues as the file icons of each group. */
fun groupColor(g: StatGroup): Color = when (g) {
    StatGroup.IMAGES -> Color(0xFFFFD400)
    StatGroup.VIDEOS -> Color(0xFFFF2E2E)
    StatGroup.AUDIO -> Color(0xFF8A5CFF)
    StatGroup.DOCS -> Color(0xFFF2F2F2)
    StatGroup.ARCHIVES -> Color(0xFFC8955A)
    StatGroup.OTHER -> Color(0xFF5A5A5A)
}

@Composable
fun StatsPanel(volumes: List<Volume>, onDismiss: () -> Unit) {
    Panel("disks", onDismiss) {
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            volumes.sortedBy { it.kind.ordinal }.forEach { DiskPanel(it) }
        }
    }
}

/** One disk, drawn like the display of a TE device: big dot-matrix figure, a thick segmented bar, a legend. */
@Composable
private fun DiskPanel(v: Volume) {
    val context = LocalContext.current
    val sides = LocalSides.current
    val accent = sides.of(v.kind)
    val space by produceState<Space?>(null, v.root) { value = withContext(Dispatchers.IO) { spaceOf(v) } }
    val parts by produceState<Map<StatGroup, Long>?>(null, v.root) {
        value = withContext(Dispatchers.IO) { MediaQueries(context).breakdown(v).bytes }
    }
    Column(Modifier.fillMaxWidth().border(1.dp, TeColors.Line, TeShape).padding(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SideMark(v.kind, sides, size = 12.dp)
            Spacer(Modifier.width(8.dp))
            TeLabel(sideName(v), color = accent)
            Spacer(Modifier.weight(1f))
            TeLabel(v.fsType)
        }
        Spacer(Modifier.height(10.dp))
        val s = space
        Row(verticalAlignment = Alignment.Bottom) {
            val pct = if (s != null && s.total > 0) (s.used * 100 / s.total).toInt() else null
            Text(pct?.let { "$it" } ?: "--", style = TeType.displayLarge, color = TeColors.White)
            TeLabel("% used", Modifier.padding(start = 6.dp, bottom = 6.dp))
            Spacer(Modifier.weight(1f))
            Column(horizontalAlignment = Alignment.End) {
                Text(s?.let { Format.size(it.free) } ?: "…", style = TeType.display, color = accent)
                TeLabel("free of ${s?.let { Format.size(it.total) } ?: "…"}")
            }
        }
        Spacer(Modifier.height(12.dp))
        SegmentBar(v, s, parts, Modifier.fillMaxWidth().height(22.dp))
        Spacer(Modifier.height(12.dp))
        val p = parts
        if (p == null || s == null) {
            TeLabel("counting files…")
        } else {
            // Two columns; each part reads its name, then "share · size" under it, so long names fit.
            statParts(v, s, p).chunked(2).forEach { row ->
                Row(Modifier.padding(vertical = 4.dp)) {
                    row.forEach { part ->
                        Row(Modifier.weight(1f), verticalAlignment = Alignment.Top) {
                            Box(Modifier.padding(top = 3.dp).size(8.dp).border(4.dp, part.color, TeShape))
                            Spacer(Modifier.width(8.dp))
                            Column {
                                TeLabel(part.label, color = TeColors.White)
                                val pct = if (s.total > 0) part.bytes * 100.0 / s.total else 0.0
                                val share = if (pct < 1 && part.bytes > 0) "<1%" else "${pct.toInt()}%"
                                TeLabel("$share · ${Format.size(part.bytes)}")
                            }
                        }
                    }
                    if (row.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

private class StatPart(val label: String, val color: Color, val bytes: Long)

private val SystemColor = TeColors.Faint

/**
 * The kinds of used space on [v]. What the media index can't see is, on internal storage,
 * Android itself and the installed apps with their data, so it shows as "system & apps"
 * (an app can't measure other apps without the usage-access permission); elsewhere it's
 * files the index skipped, so it joins "other".
 */
private fun statParts(v: Volume, s: Space, p: Map<StatGroup, Long>): List<StatPart> {
    val unseen = (s.used - p.values.sum()).coerceAtLeast(0)
    val internal = v.kind == VolumeKind.INTERNAL
    val list = StatGroup.entries.map { g ->
        val bytes = (p[g] ?: 0L) + if (g == StatGroup.OTHER && !internal) unseen else 0L
        StatPart(g.label, groupColor(g), bytes)
    }
    return if (internal) list + StatPart("system & apps", SystemColor, unseen) else list
}

/** Used space split by kind, then free space as dark blocks: the bar is drawn in steps. */
@Composable
private fun SegmentBar(volume: Volume, s: Space?, parts: Map<StatGroup, Long>?, modifier: Modifier) {
    Canvas(modifier) {
        val blocks = 48
        val gap = 2.dp.toPx()
        val w = (size.width - gap * (blocks - 1)) / blocks
        val colors = ArrayList<Color>(blocks)
        if (s != null && s.total > 0 && parts != null) {
            val list = statParts(volume, s, parts)
            Blocks.split(list.map { it.bytes }, s.total, blocks).forEachIndexed { i, n -> repeat(n) { colors += list[i].color } }
        } else if (s != null && s.total > 0) {
            repeat((s.used.toDouble() / s.total * blocks).toInt()) { colors += TeColors.Dim }
        }
        for (i in 0 until blocks) {
            drawRect(colors.getOrElse(i) { TeColors.Line }, Offset(i * (w + gap), 0f), Size(w, size.height))
        }
    }
}
