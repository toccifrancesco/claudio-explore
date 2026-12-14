package dev.claudio.explore.fs

import android.content.Context
import android.provider.MediaStore
import dev.claudio.explore.domain.FileKind
import dev.claudio.explore.domain.Protection
import dev.claudio.explore.domain.StatGroup
import dev.claudio.explore.domain.Volume
import java.io.File

/** Fast answers from Android's media index (it covers both internal storage and the SD card). */
class MediaQueries(private val context: Context) {
    data class Recent(val path: String, val size: Long, val modified: Long)

    /** The most recently modified files, newest first, skipping hidden and trash/vault folders. */
    fun recent(limit: Int = 300): List<Recent> {
        val out = ArrayList<Recent>()
        val uri = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val cols = arrayOf(MediaStore.MediaColumns.DATA, MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_MODIFIED)
        val where = "${MediaStore.Files.FileColumns.MEDIA_TYPE} != ${MediaStore.Files.FileColumns.MEDIA_TYPE_NONE} OR " +
            "${MediaStore.MediaColumns.MIME_TYPE} IS NOT NULL"
        runCatching {
            context.contentResolver.query(uri, cols, where, null, "${MediaStore.MediaColumns.DATE_MODIFIED} DESC")?.use { c ->
                while (c.moveToNext() && out.size < limit) {
                    val path = c.getString(0) ?: continue
                    if (path.contains("/.")) continue // hidden folders and files, trash, vault
                    val f = File(path)
                    if (!f.isFile) continue
                    out += Recent(path, c.getLong(1), c.getLong(2) * 1000)
                }
            }
        }
        return out
    }

    data class Breakdown(val bytes: Map<StatGroup, Long>)

    /** Bytes per kind of file on [volume], from the media index; a walk for drives it doesn't index. */
    fun breakdown(volume: Volume): Breakdown {
        val sums = HashMap<StatGroup, Long>()
        var indexed = false
        val uri = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val cols = arrayOf(MediaStore.MediaColumns.DATA, MediaStore.MediaColumns.SIZE)
        runCatching {
            context.contentResolver.query(
                uri, cols, "${MediaStore.MediaColumns.DATA} LIKE ?", arrayOf(volume.root + "/%"), null,
            )?.use { c ->
                while (c.moveToNext()) {
                    val path = c.getString(0) ?: continue
                    val size = c.getLong(1)
                    if (size <= 0) continue
                    indexed = true
                    val g = FileKind.of(path.substringAfterLast('/')).group
                    sums[g] = (sums[g] ?: 0L) + size
                }
            }
        }
        if (!indexed) walk(File(volume.root), sums)
        return Breakdown(sums)
    }

    private fun walk(dir: File, sums: HashMap<StatGroup, Long>) {
        val children = dir.listFiles() ?: return
        for (f in children) {
            if (f.name == Protection.TRASH_DIR) continue
            if (java.nio.file.Files.isSymbolicLink(f.toPath())) continue
            if (f.isDirectory) walk(f, sums)
            else {
                val g = FileKind.of(f.name).group
                sums[g] = (sums[g] ?: 0L) + f.length()
            }
        }
    }
}
