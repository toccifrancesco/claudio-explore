package dev.claudio.explore.vault

import dev.claudio.explore.domain.VolumeKind
import dev.claudio.explore.ops.Canceled
import dev.claudio.explore.ops.Engine
import dev.claudio.explore.ops.Env
import dev.claudio.explore.ops.Issue
import dev.claudio.explore.ops.OpState
import dev.claudio.explore.ops.Outcome
import dev.claudio.explore.ops.Progress
import dev.claudio.explore.ops.Tree
import java.io.File
import java.io.IOException

/**
 * Moves files into and out of the [store]. A file's original is deleted only after its
 * encrypted copy was read back and matched; a file taken out is removed from the vault only
 * after its plaintext copy is in place with the right size. Folders are added file by file
 * and keep their structure ("Trip/day 1/a.jpg"); an emptied folder is then removed.
 */
class Vault(val store: VaultStore, private val engine: Engine, private val env: Env) {
    companion object {
        private const val MARGIN = 200L * 1000 * 1000
    }

    fun add(paths: List<String>, confirmedWarnings: Boolean, progress: (Progress) -> Unit = {}, cancelled: () -> Boolean = { false }): Outcome {
        val skipped = ArrayList<Issue>()
        val failed = ArrayList<Issue>()
        val jobs = ArrayList<Triple<File, String, String>>() // file, name in vault, original folder
        val tops = ArrayList<File>()
        for (p in paths.distinct()) {
            val f = File(p)
            if (Tree.isLink(f) || !f.exists()) { skipped += Issue(p, "not a regular file"); continue }
            engine.guard(p, confirmedWarnings)?.let { skipped += it; continue }
            tops += f
            collect(f, f.name, f.parent ?: "", jobs, skipped)
        }
        val need = jobs.sumOf { it.first.length() }
        val internal = env.volumes.all.firstOrNull { it.kind == VolumeKind.INTERNAL }
        if (internal != null && env.freeBytes(internal) - MARGIN - need / 100 < need) {
            return Outcome(0, OpState.FAILED, 0, skipped, listOf(Issue(internal.label, "not enough space for the encrypted copies")), 0, emptyList())
        }
        var done = 0
        var bytes = 0L
        val changed = ArrayList<String>()
        try {
            jobs.forEachIndexed { i, (file, name, from) ->
                if (cancelled()) throw Canceled()
                if (env.busyWindowMs > 0 && env.clock() - file.lastModified() in 0 until env.busyWindowMs) {
                    skipped += Issue(file.path, "still being written")
                    return@forEachIndexed
                }
                progress(Progress(i, jobs.size, bytes, need, file.name))
                try {
                    store.add(file, name, from, cancelled)
                    if (!file.delete()) failed += Issue(file.path, "locked in the vault, but the original couldn't be deleted")
                    changed += file.path
                    done++
                } catch (e: IOException) {
                    failed += Issue(file.path, e.message ?: "couldn't encrypt")
                }
                bytes += file.length().coerceAtLeast(0)
            }
        } catch (_: Canceled) {
            tops.filter { it.isDirectory }.forEach(::pruneEmpty)
            env.onChanged(changed)
            return Outcome(0, OpState.CANCELED, done, skipped, failed, 0, emptyList())
        }
        tops.filter { it.isDirectory }.forEach(::pruneEmpty)
        env.onChanged(changed)
        return Outcome(0, if (failed.isEmpty()) OpState.DONE else OpState.FAILED, done, skipped, failed, 0, emptyList())
    }

    private fun collect(f: File, name: String, from: String, out: MutableList<Triple<File, String, String>>, skipped: MutableList<Issue>) {
        if (Tree.isLink(f)) { skipped += Issue(f.path, "link: not followed"); return }
        if (f.isDirectory) {
            f.listFiles()?.sortedBy { it.name }?.forEach { collect(it, "$name/${it.name}", from, out, skipped) }
        } else if (f.isFile) {
            out += Triple(f, name, from)
        }
    }

    /** Removes [dir] and folders inside it that are now empty; never a folder with anything in it. */
    private fun pruneEmpty(dir: File) {
        if (!dir.isDirectory || Tree.isLink(dir)) return
        dir.listFiles()?.forEach { if (it.isDirectory) pruneEmpty(it) }
        if (dir.list()?.isEmpty() == true) dir.delete()
    }

    /** Decrypts entries back to the folder they came from (keeping their sub-folders). */
    fun takeOut(ids: List<String>, progress: (Progress) -> Unit = {}, cancelled: () -> Boolean = { false }): Outcome {
        val entries = ids.mapNotNull(store::entry)
        val failed = ArrayList<Issue>()
        val dests = ArrayList<String>()
        var done = 0
        val total = entries.sumOf { it.size }
        var bytes = 0L
        for ((i, e) in entries.withIndex()) {
            if (cancelled()) return Outcome(0, OpState.CANCELED, done, emptyList(), failed, 0, dests)
            progress(Progress(i, entries.size, bytes, total, e.name.substringAfterLast('/')))
            val sub = e.name.substringBeforeLast('/', "")
            val dir = File(e.from.ifEmpty { "/" }, sub)
            if (env.volumes.of(dir.path) == null) {
                failed += Issue(e.name, "its folder's drive isn't here: ${e.from}")
                continue
            }
            try {
                val out = store.export(e, dir)
                store.remove(e)
                dests += out.path
                done++
            } catch (x: IOException) {
                failed += Issue(e.name, x.message ?: "couldn't decrypt")
            }
            bytes += e.size
        }
        env.onChanged(dests)
        return Outcome(0, if (failed.isEmpty()) OpState.DONE else OpState.FAILED, done, emptyList(), failed, 0, dests)
    }

    fun delete(ids: List<String>): Outcome {
        var done = 0
        ids.mapNotNull(store::entry).forEach { store.remove(it); done++ }
        return Outcome(0, OpState.DONE, done, emptyList(), emptyList(), 0, emptyList())
    }
}
