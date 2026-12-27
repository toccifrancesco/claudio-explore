package dev.claudio.explore.ops

import dev.claudio.explore.domain.Format
import dev.claudio.explore.domain.Names
import dev.claudio.explore.domain.Protection
import dev.claudio.explore.domain.ProtectionMode
import dev.claudio.explore.domain.Rel
import dev.claudio.explore.domain.Volume
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest

/** A name clash found before running: [dst] already exists (or another entry lands there). */
data class Clash(val src: String, val dst: String, val srcIsDir: Boolean, val dstIsDir: Boolean, val nested: Boolean) {
    val options: List<Choice>
        get() = when {
            srcIsDir && dstIsDir -> listOf(Choice.MERGE, Choice.KEEP_BOTH, Choice.SKIP)
            srcIsDir != dstIsDir -> listOf(Choice.KEEP_BOTH, Choice.SKIP)
            else -> listOf(Choice.KEEP_BOTH, Choice.SKIP, Choice.REPLACE)
        }
}

/** Everything known before a transfer touches the disk. */
data class Preflight(
    val mode: Mode,
    /** The entries that will run (blocked, missing and already-there ones removed). */
    val entries: List<Entry>,
    val items: Int,
    /** Bytes that will be written (copies, and moves across volumes). */
    val bytes: Long,
    /** Bytes per top-level entry, for the move bar's total. */
    val blocked: List<Issue>,
    /** Protected items the user must confirm (protection mode WARN). */
    val warnings: List<Issue>,
    val clashes: List<Clash>,
    val alreadyThere: List<String>,
    /** Not enough free space: the whole operation can't run. */
    val noSpace: List<Issue>,
    /** Files that will be skipped (too big for FAT32, still being written, links). */
    val skips: List<Issue>,
) {
    val canRun get() = noSpace.isEmpty() && entries.isNotEmpty()
}

/**
 * The only way Explore changes files. Every operation is planned and checked first
 * ([preflight]), then runs step by step with each step written to the [Journal]:
 *
 * - a move within one volume is an atomic rename;
 * - anything crossing volumes is copied to a hidden part file, synced, checked (size, and
 *   SHA-256 read back by default), renamed into place, logged, and only then is the source
 *   deleted;
 * - an existing item is never overwritten: "replace" trashes the old one first;
 * - a source folder is removed only once it's empty.
 *
 * After a crash, [recover] cleans the part file and finishes half-done moves; the operation
 * can then be resumed ([resume]) or rolled back ([undo]).
 */
class Engine(private val env: Env) {
    companion object {
        private const val CHUNK = 1 shl 20
        private const val MARGIN_BYTES = 200L * 1000 * 1000
        private const val SAVE_MARGIN_BYTES = 5L * 1000 * 1000
        private val partRegex = Regex("""\.explore-\d+-\d+\.part""")
        private val unzipRegex = Regex("""\.explore-\d+-unzip""")
        /** Files up to this size are copied several at a time; bigger ones one by one. */
        private const val BATCH_MAX_BYTES = 8L * 1024 * 1024
        private val copyPool = java.util.concurrent.Executors.newCachedThreadPool { r ->
            Thread(r, "explore-copy").apply { isDaemon = true }
        }
        private val busyNames = listOf(".crdownload", ".part", ".partial", ".download", ".tmp", ".temp")
    }

    private val journal get() = env.journal

    // ---------------------------------------------------------------- preflight

    fun preflight(mode: Mode, entries: List<Entry>): Preflight {
        val runnable = ArrayList<Entry>()
        val blocked = ArrayList<Issue>()
        val warnings = ArrayList<Issue>()
        val clashes = ArrayList<Clash>()
        val already = ArrayList<String>()
        val skips = ArrayList<Issue>()
        val needByVolume = LinkedHashMap<Volume, Long>()
        // Names each destination folder will hold once earlier entries ran: key → isDir.
        val planned = HashMap<String, HashMap<String, Boolean>>()
        var items = 0
        var bytes = 0L
        val protection = env.protection()
        // Destination folders listed once each: listing per entry is quadratic on big folders.
        val listed = HashMap<String, Map<String, String>>()

        for (e in entries.distinct()) {
            val src = File(e.src)
            val srcVol = env.volumes.of(e.src)
            val dstVol = env.volumes.of(e.dstDir)
            if (srcVol == null || dstVol == null) { blocked += Issue(e.src, "not on a known drive"); continue }
            if (!Tree.exists(src)) { blocked += Issue(e.src, "no longer exists"); continue }
            val isLink = Tree.isLink(src)
            val isDir = !isLink && src.isDirectory
            if (isDir && Rel.isWithin(e.dstDir, e.src)) { blocked += Issue(e.src, "can't go inside itself"); continue }
            val sameParent = srcVol == dstVol && Rel.key(src.parent ?: "") == Rel.key(e.dstDir)
            if (mode == Mode.MOVE && sameParent) { already += e.src; continue }
            if (mode == Mode.MOVE) {
                val guard = Protection.check(srcVol.kind, srcVol.relOf(e.src) ?: "", isDir)
                if (guard != null) when (protection) {
                    ProtectionMode.BLOCK -> { blocked += Issue(e.src, guard.reason); continue }
                    ProtectionMode.WARN -> warnings += Issue(e.src, guard.reason)
                    ProtectionMode.OFF -> Unit
                }
            }
            if (isLink && (srcVol != dstVol || mode == Mode.COPY)) { skips += Issue(e.src, "a link: links aren't copied"); continue }

            if (mode == Mode.MOVE && srcVol == dstVol) {
                items += 1
            } else {
                val walk = walk(src, dstVol, skips)
                items += walk.first
                bytes += walk.second
                needByVolume[dstVol] = (needByVolume[dstVol] ?: 0L) + walk.second
            }

            val name = Names.sanitize(src.name)
            val dirKey = Rel.key(e.dstDir)
            val names = planned.getOrPut(dirKey) { HashMap() }
            val real = if (sameParent) null else {
                val there = listed.getOrPut(e.dstDir) { Tree.namesByKey(File(e.dstDir)) }
                there[Rel.key(name)]?.let { File(e.dstDir, it) }
            }
            val plannedIsDir = names[Rel.key(name)]
            when {
                real != null -> {
                    val realIsDir = real.isDirectory && !Tree.isLink(real)
                    clashes += Clash(e.src, real.path, isDir, realIsDir, nested = false)
                    if (isDir && realIsDir) nestedClashes(src, real, clashes)
                }
                plannedIsDir != null && !(isDir && plannedIsDir) ->
                    clashes += Clash(e.src, File(e.dstDir, name).path, isDir, plannedIsDir, nested = false)
            }
            names[Rel.key(name)] = isDir
            runnable += e
        }

        val noSpace = needByVolume.mapNotNull { (vol, need) ->
            val free = env.freeBytes(vol)
            val margin = MARGIN_BYTES + need / 100
            if (need > 0 && need + margin > free) {
                Issue(vol.label, "needs ${Format.size(need)}; ${Format.size((free - MARGIN_BYTES).coerceAtLeast(0))} usable (200 MB stay free)")
            } else null
        }
        return Preflight(mode, runnable, items, bytes, blocked, warnings, clashes, already, noSpace, skips)
    }

    /** Counts the files under [src] and their bytes; notes files that will be skipped. */
    private fun walk(src: File, dstVol: Volume, skips: MutableList<Issue>): Pair<Int, Long> {
        var count = 0
        var bytes = 0L
        fun visit(f: File) {
            if (Tree.isLink(f)) { skips += Issue(f.path, "a link: links aren't copied"); return }
            if (f.isDirectory) {
                f.listFiles()?.forEach(::visit)
                return
            }
            val len = f.length()
            when {
                len > dstVol.maxFileSize -> skips += Issue(f.path, "over 4 GB: ${dstVol.label} (FAT32) can't hold it")
                busy(f) -> skips += Issue(f.path, "still being written")
                else -> { count++; bytes += len }
            }
        }
        visit(src)
        return count to bytes
    }

    private fun nestedClashes(srcDir: File, dstDir: File, out: MutableList<Clash>) {
        val children = srcDir.listFiles() ?: return
        val there = Tree.namesByKey(dstDir)
        for (c in children) {
            val existing = there[Rel.key(Names.sanitize(c.name))]?.let { File(dstDir, it) } ?: continue
            val cIsDir = c.isDirectory && !Tree.isLink(c)
            val eIsDir = existing.isDirectory && !Tree.isLink(existing)
            out += Clash(c.path, existing.path, cIsDir, eIsDir, nested = true)
            if (cIsDir && eIsDir) nestedClashes(c, existing, out)
        }
    }

    private fun busy(f: File): Boolean {
        val n = f.name.lowercase()
        if (busyNames.any { n.endsWith(it) } || n.startsWith(".pending-") || n.startsWith(".trashed-")) return true
        return env.busyWindowMs > 0 && env.clock() - f.lastModified() in 0 until env.busyWindowMs
    }

    // ---------------------------------------------------------------- transfer

    fun run(
        pre: Preflight,
        choices: Map<String, Choice> = emptyMap(),
        label: String = "",
        progress: (Progress) -> Unit = {},
        cancelled: () -> Boolean = { false },
    ): Outcome {
        val opId = journal.begin(OpKind.TRANSFER, pre.mode, pre.entries, choices, label, env.clock())
        val run = Run(opId, pre.mode, choices, resume = false, pre.items, pre.bytes, progress, cancelled)
        return run.execute(pre.entries)
    }

    /** Continues an interrupted transfer under the same id (call [recover] first). */
    fun resume(op: OpRecord, progress: (Progress) -> Unit = {}, cancelled: () -> Boolean = { false }): Outcome {
        require(op.kind == OpKind.TRANSFER && op.mode != null)
        journal.reopen(op.id)
        val pre = preflight(op.mode, op.entries)
        val run = Run(op.id, op.mode, op.choices, resume = true, pre.items, pre.bytes, progress, cancelled)
        return run.execute(op.entries)
    }

    private class Abort(message: String) : Exception(message)

    private inner class Run(
        val opId: Long,
        val mode: Mode,
        val choices: Map<String, Choice>,
        val resume: Boolean,
        val itemsTotal: Int,
        val bytesTotal: Long,
        val progress: (Progress) -> Unit,
        val cancelled: () -> Boolean,
        /** Undo moves files back even if they were modified seconds ago. */
        val checkBusy: Boolean = true,
    ) {
        var itemsDone = 0
        var bytesDone = 0L
        var done = 0
        var already = 0
        val partSeq = java.util.concurrent.atomic.AtomicInteger()
        /** Guards what parallel copies share: counters, lists and the name cache. */
        private val lock = Any()
        /** Set when one parallel copy fails hard, so the others stop at their next chunk. */
        @Volatile private var stop = false
        val skipped = ArrayList<Issue>()
        val failed = ArrayList<Issue>()
        val changed = ArrayList<String>()
        val destinations = ArrayList<String>()

        /**
         * The names in each destination folder, listed once per run and kept up to date as this
         * run adds and removes entries. Listing the folder for every file made a 9000-file move
         * crawl (each listing goes through FUSE). Before anything is renamed into place the
         * disk is still asked directly, so a file another app added meanwhile is never overwritten.
         */
        private val names = HashMap<String, HashMap<String, String>>()

        private fun namesIn(dir: File) = synchronized(lock) { names.getOrPut(dir.path) { HashMap(Tree.namesByKey(dir)) } }
        fun childNamed(dir: File, name: String): File? = synchronized(lock) { namesIn(dir)[Rel.key(name)]?.let { File(dir, it) } }
        fun taken(dir: File, name: String) = childNamed(dir, name) != null || Tree.exists(File(dir, name))
        fun added(f: File) { synchronized(lock) { names[f.parent ?: return]?.put(Rel.key(f.name), f.name) } }
        fun removed(f: File) { synchronized(lock) { names[f.parent ?: return]?.remove(Rel.key(f.name)) } }

        fun execute(entries: List<Entry>): Outcome {
            var state = OpState.DONE
            try {
                for (e in entries) {
                    checkCancel()
                    val srcVol = env.volumes.of(e.src)
                    val dstVol = env.volumes.of(e.dstDir)
                    if (srcVol == null || dstVol == null) { failed += Issue(e.src, "drive not mounted"); continue }
                    if (mode == Mode.MOVE && env.protection() == ProtectionMode.BLOCK) {
                        val src = File(e.src)
                        val guard = Protection.check(srcVol.kind, srcVol.relOf(e.src) ?: "", src.isDirectory && !Tree.isLink(src))
                        if (guard != null) { skipped += Issue(e.src, guard.reason); continue }
                    }
                    place(File(e.src), File(e.dstDir), srcVol, dstVol, top = true, asName = null)
                }
                if (failed.isNotEmpty()) state = OpState.FAILED
            } catch (c: Canceled) {
                state = OpState.CANCELED
            } catch (a: Abort) {
                failed += Issue("", a.message ?: "stopped")
                state = OpState.FAILED
            }
            journal.finish(opId, state)
            if (changed.isNotEmpty()) env.onChanged(changed.toList())
            return Outcome(opId, state, done, skipped, failed, already, destinations)
        }

        fun checkCancel() { if (stop || cancelled()) throw Canceled() }

        fun report(current: String) =
            progress(synchronized(lock) { Progress(itemsDone, itemsTotal, bytesDone, bytesTotal, current) })

        /**
         * Puts [src] into [dstDir] (as [asName] if given). Recurses into folders that must be
         * copied or merged. Problems with one item are recorded and the rest goes on; only a
         * full disk or a vanished drive stops everything.
         */
        fun place(src: File, dstDir: File, srcVol: Volume, dstVol: Volume, top: Boolean, asName: String?) {
            checkCancel()
            if (!Tree.exists(src)) {
                // On resume, a missing source was already moved before the crash.
                if (!resume) skipped += Issue(src.path, "no longer exists")
                return
            }
            val isLink = Tree.isLink(src)
            val isDir = !isLink && src.isDirectory
            if (isLink && (srcVol != dstVol || mode == Mode.COPY)) { skipped += Issue(src.path, "a link: links aren't copied"); return }
            if (!isDir && !isLink) {
                if (src.length() > dstVol.maxFileSize) { skipped += Issue(src.path, "over 4 GB: FAT32 can't hold it"); return }
                if (checkBusy && busy(src)) { skipped += Issue(src.path, "still being written"); return }
            }
            try {
                ensureDir(dstDir)
            } catch (e: IOException) {
                fail(src, dstVol, "can't create ${dstDir.name}: ${e.message}")
                return
            }

            val wanted = Names.sanitize(asName ?: src.name)
            var name = wanted
            val existing = childNamed(dstDir, wanted)
            if (existing != null) {
                val existingIsDir = existing.isDirectory && !Tree.isLink(existing)
                val asked = choices[src.path]
                if (sameFile(existing, src)) {
                    if (mode == Mode.MOVE) {
                        already++
                        return
                    }
                    // Copy into its own folder: a duplicate next to it.
                    name = Names.keepBoth(wanted) { taken(dstDir, it) }
                } else if (resume && asked == null && !isDir && !existingIsDir && identical(src, existing)) {
                    // Copied before the crash, but not yet logged: finish it.
                    if (mode == Mode.MOVE) {
                        journal.log(opId, Step(StepKind.MOVED, src.path, existing.path))
                        if (src.delete()) removed(src) else failed += Issue(src.path, "copied, but the original couldn't be deleted")
                    }
                    done++
                    return
                } else {
                val choice = when {
                    isDir && existingIsDir -> if (asked == Choice.KEEP_BOTH || asked == Choice.SKIP) asked else Choice.MERGE
                    !isDir && !existingIsDir -> asked ?: Choice.KEEP_BOTH
                    else -> if (asked == Choice.SKIP) Choice.SKIP else Choice.KEEP_BOTH
                }
                when (choice) {
                    Choice.SKIP -> { skipped += Issue(src.path, "skipped: ${existing.name} is already there"); return }
                    Choice.MERGE -> {
                        if (top) destinations += existing.path
                        mergeInto(src, existing, srcVol, dstVol)
                        return
                    }
                    Choice.REPLACE -> try {
                        val record = env.trash.trash(existing.path)
                        journal.log(opId, Step(StepKind.TRASHED, existing.path, record.trashPath, record.id))
                        removed(existing)
                    } catch (e: IOException) {
                        fail(src, dstVol, "couldn't move the old ${existing.name} to the trash: ${e.message}")
                        return
                    }
                    Choice.KEEP_BOTH -> name = Names.keepBoth(wanted) { taken(dstDir, it) }
                }
                }
            }
            val dst = File(dstDir, name)
            if (top) destinations += dst.path

            if (mode == Mode.MOVE && srcVol == dstVol) {
                try {
                    env.hooks.at(Point.BEFORE_RENAME, src.path)
                    if (Tree.exists(dst)) throw IOException("${dst.name} appeared meanwhile")
                    Files.move(src.toPath(), dst.toPath(), StandardCopyOption.ATOMIC_MOVE)
                    added(dst)
                    removed(src)
                    journal.log(opId, Step(StepKind.MOVED, src.path, dst.path))
                    changed += src.path
                    changed += dst.path
                    done++
                    itemsDone++
                    report(src.name)
                } catch (e: IOException) {
                    fail(src, dstVol, e.message ?: "couldn't move")
                }
                return
            }

            if (isDir) {
                if (!dst.mkdir()) { fail(src, dstVol, "couldn't create the folder ${dst.name}"); return }
                added(dst)
                journal.log(opId, Step(StepKind.MKDIR, "", dst.path))
                mergeInto(src, dst, srcVol, dstVol)
            } else {
                transferFile(src, dst, dstVol)
            }
        }

        fun mergeInto(srcDir: File, dstDir: File, srcVol: Volume, dstVol: Volume) {
            val children = srcDir.listFiles()?.sortedBy { it.name } ?: emptyList()
            val crossing = !(mode == Mode.MOVE && srcVol == dstVol)
            val rest = if (crossing && env.parallelCopies > 1) batch(children, dstDir, dstVol) else children
            for (c in rest) place(c, dstDir, srcVol, dstVol, top = false, asName = null)
            if (mode == Mode.MOVE) {
                // Only an empty folder is ever removed; anything left behind stays.
                if (srcDir.list()?.isEmpty() == true && srcDir.delete()) removed(srcDir)
            }
        }

        /**
         * Copies the small plain files among [children] that need no decision (no name taken
         * at the destination) [Env.parallelCopies] at a time, and returns the others for
         * [place]. Each copy still goes part file → fsync → checksum → rename → delete source;
         * only the FUSE round trips overlap, which on the SD card cost tens of ms each.
         * Their final names are reserved first, so two copies can never pick the same one.
         */
        private fun batch(children: List<File>, dstDir: File, dstVol: Volume): List<File> {
            try {
                ensureDir(dstDir)
            } catch (_: IOException) {
                return children // place() reports it
            }
            val fast = ArrayList<Pair<File, File>>()
            val rest = ArrayList<File>()
            for (c in children) {
                val attrs = runCatching {
                    Files.readAttributes(c.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
                }.getOrNull()
                val wanted = Names.sanitize(c.name)
                val plain = attrs != null && attrs.isRegularFile && attrs.size() <= BATCH_MAX_BYTES && attrs.size() <= dstVol.maxFileSize
                if (!plain || (checkBusy && busy(c)) || childNamed(dstDir, wanted) != null) {
                    rest += c
                    continue
                }
                synchronized(lock) { namesIn(dstDir)[Rel.key(wanted)] = wanted }
                fast += c to File(dstDir, wanted)
            }
            if (fast.size < 2) {
                for ((src, dst) in fast) transferFile(src, dst, dstVol)
                return rest
            }
            // One pattern names every part file of the batch, so recovery can find them all.
            journal.setPart(opId, File(dstDir, ".explore-$opId-*.part").path)
            val next = java.util.concurrent.atomic.AtomicInteger()
            var first: Throwable? = null
            val workers = (1..minOf(env.parallelCopies, fast.size)).map {
                copyPool.submit {
                    try {
                        while (!stop) {
                            val i = next.getAndIncrement()
                            if (i >= fast.size) break
                            val (src, dst) = fast[i]
                            transferFile(src, dst, dstVol, inBatch = true)
                        }
                    } catch (t: Throwable) {
                        synchronized(lock) { if (first == null || severity(t) > severity(first!!)) first = t }
                        stop = true
                    }
                }
            }
            workers.forEach { it.get() }
            first?.let { t ->
                // A crash (an Error, in tests) leaves the pattern for recovery, like a real kill.
                if (t !is Error) journal.setPart(opId, null)
                throw t
            }
            journal.setPart(opId, null)
            return rest
        }

        private fun severity(t: Throwable) = when (t) {
            is Canceled -> 0
            is Abort -> 1
            else -> 2
        }

        fun ensureDir(dir: File) {
            if (dir.isDirectory) return
            val parent = dir.parentFile ?: throw IOException("no parent")
            ensureDir(parent)
            if (!dir.mkdir() && !dir.isDirectory) throw IOException("mkdir failed")
            added(dir)
            journal.log(opId, Step(StepKind.MKDIR, "", dir.path))
        }

        fun transferFile(src: File, dst: File, dstVol: Volume, inBatch: Boolean = false) {
            val part = File(dst.parentFile, ".explore-$opId-${partSeq.getAndIncrement()}.part")
            val length = src.length()
            if (!inBatch) journal.setPart(opId, part.path)
            try {
                val digest = if (env.verifyCopies()) MessageDigest.getInstance("SHA-256") else null
                FileInputStream(src).use { input ->
                    FileOutputStream(part).use { output ->
                        val buf = ByteArray(CHUNK)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            env.hooks.at(Point.COPY_CHUNK, src.path)
                            checkCancel()
                            output.write(buf, 0, n)
                            digest?.update(buf, 0, n)
                            synchronized(lock) { bytesDone += n }
                            report(src.name)
                        }
                        output.flush()
                        output.fd.sync()
                    }
                }
                if (part.length() != length) throw IOException("size check failed")
                if (digest != null && !digest.digest().contentEquals(sha256(part))) throw IOException("checksum check failed")
                part.setLastModified(src.lastModified())
                env.hooks.at(Point.BEFORE_RENAME_PART, src.path)
                val target = synchronized(lock) {
                    if (!Tree.exists(dst)) dst
                    else File(dst.parentFile, Names.keepBoth(dst.name) { taken(dst.parentFile!!, it) }).also(::added)
                }
                Files.move(part.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
                added(target)
                if (!inBatch) journal.setPart(opId, null)
                synchronized(lock) { changed += target.path }
                if (mode == Mode.MOVE) {
                    journal.log(opId, Step(StepKind.MOVED, src.path, target.path))
                    env.hooks.at(Point.BEFORE_DELETE_SOURCE, src.path)
                    val deleted = src.delete()
                    synchronized(lock) {
                        if (deleted) changed += src.path
                        else failed += Issue(src.path, "copied, but the original couldn't be deleted")
                    }
                    if (deleted) removed(src)
                } else {
                    journal.log(opId, Step(StepKind.COPIED, src.path, target.path))
                }
                synchronized(lock) {
                    done++
                    itemsDone++
                }
                report(src.name)
            } catch (c: Canceled) {
                part.delete()
                if (!inBatch) journal.setPart(opId, null)
                throw c
            } catch (e: IOException) {
                part.delete()
                if (!inBatch) journal.setPart(opId, null)
                fail(src, dstVol, e.message ?: "copy failed")
            }
        }

        /** Records a failure; a full disk or a vanished drive stops the whole operation. */
        fun fail(src: File, dstVol: Volume, reason: String) {
            synchronized(lock) { failed += Issue(src.path, reason) }
            if (!File(dstVol.root).isDirectory) throw Abort("${dstVol.label} was removed")
            if (reason.contains("ENOSPC") || reason.contains("No space", ignoreCase = true)) throw Abort("${dstVol.label} is full")
        }
    }

    private fun sameFile(a: File, b: File): Boolean =
        runCatching { Files.isSameFile(a.toPath(), b.toPath()) }.getOrDefault(false)

    /** Same size and (within FAT's 2 s precision) same modified time. */
    private fun identical(a: File, b: File): Boolean =
        a.length() == b.length() && kotlin.math.abs(a.lastModified() - b.lastModified()) <= 2000

    private fun sha256(f: File): ByteArray {
        val d = MessageDigest.getInstance("SHA-256")
        FileInputStream(f).use { input ->
            val buf = ByteArray(CHUNK)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                d.update(buf, 0, n)
            }
        }
        return d.digest()
    }

    // ---------------------------------------------------------------- simple ops

    /** Renames [path] to [newName] in the same folder. */
    fun rename(path: String, newName: String, confirmedWarning: Boolean = false): Outcome {
        val src = File(path)
        val vol = env.volumes.of(path) ?: return single(OpKind.RENAME, Issue(path, "not on a known drive"))
        Names.problem(newName)?.let { return single(OpKind.RENAME, Issue(path, it)) }
        if (!Tree.exists(src)) return single(OpKind.RENAME, Issue(path, "no longer exists"))
        guardIssue(vol, path, src.isDirectory, confirmedWarning)?.let { return single(OpKind.RENAME, it) }
        val parent = src.parentFile ?: return single(OpKind.RENAME, Issue(path, "no parent folder"))
        val existing = Tree.childNamed(parent, newName)
        if (existing != null && !sameFile(existing, src)) return single(OpKind.RENAME, Issue(path, "$newName is already there"))
        val dst = File(parent, newName)
        val opId = journal.begin(OpKind.RENAME, null, emptyList(), emptyMap(), "rename ${src.name}", env.clock())
        return try {
            env.hooks.at(Point.BEFORE_RENAME, path)
            if (existing != null) {
                // Only the case changes: go through a temporary name, since the file
                // system sees both names as the same file.
                val temp = File(parent, ".explore-rename-$opId")
                Files.move(src.toPath(), temp.toPath(), StandardCopyOption.ATOMIC_MOVE)
                Files.move(temp.toPath(), dst.toPath(), StandardCopyOption.ATOMIC_MOVE)
            } else {
                Files.move(src.toPath(), dst.toPath(), StandardCopyOption.ATOMIC_MOVE)
            }
            journal.log(opId, Step(StepKind.MOVED, src.path, dst.path))
            journal.finish(opId, OpState.DONE)
            env.onChanged(listOf(src.path, dst.path))
            Outcome(opId, OpState.DONE, 1, emptyList(), emptyList(), 0, listOf(dst.path))
        } catch (e: IOException) {
            journal.finish(opId, OpState.FAILED)
            Outcome(opId, OpState.FAILED, 0, emptyList(), listOf(Issue(path, e.message ?: "rename failed")), 0, emptyList())
        }
    }

    /** Creates folder [name] inside [dir]. */
    fun newFolder(dir: String, name: String): Outcome {
        Names.problem(name)?.let { return single(OpKind.NEW_FOLDER, Issue(dir, it)) }
        val parent = File(dir)
        if (env.volumes.of(dir) == null) return single(OpKind.NEW_FOLDER, Issue(dir, "not on a known drive"))
        if (Tree.childNamed(parent, name) != null) return single(OpKind.NEW_FOLDER, Issue(dir, "$name is already there"))
        val dst = File(parent, name)
        val opId = journal.begin(OpKind.NEW_FOLDER, null, emptyList(), emptyMap(), "new folder $name", env.clock())
        return if ((parent.isDirectory || parent.mkdirs()) && dst.mkdir()) {
            journal.log(opId, Step(StepKind.MKDIR, "", dst.path))
            journal.finish(opId, OpState.DONE)
            Outcome(opId, OpState.DONE, 1, emptyList(), emptyList(), 0, listOf(dst.path))
        } else {
            journal.finish(opId, OpState.FAILED)
            Outcome(opId, OpState.FAILED, 0, emptyList(), listOf(Issue(dir, "couldn't create $name")), 0, emptyList())
        }
    }

    /** Makes an empty file [name] in [dir]. Undo deletes it while still empty, else trashes it. */
    fun newFile(dir: String, name: String): Outcome {
        Names.problem(name)?.let { return single(OpKind.NEW_FOLDER, Issue(dir, it)) }
        val parent = File(dir)
        if (env.volumes.of(dir) == null) return single(OpKind.NEW_FOLDER, Issue(dir, "not on a known drive"))
        if (Tree.childNamed(parent, name) != null) return single(OpKind.NEW_FOLDER, Issue(dir, "$name is already there"))
        val dst = File(parent, name)
        val opId = journal.begin(OpKind.NEW_FOLDER, null, emptyList(), emptyMap(), "new file $name", env.clock())
        val made = runCatching { parent.isDirectory && dst.createNewFile() }.getOrDefault(false)
        return if (made) {
            journal.log(opId, Step(StepKind.COPIED, "", dst.path))
            journal.finish(opId, OpState.DONE)
            env.onChanged(listOf(dst.path))
            Outcome(opId, OpState.DONE, 1, emptyList(), emptyList(), 0, listOf(dst.path))
        } else {
            journal.finish(opId, OpState.FAILED)
            Outcome(opId, OpState.FAILED, 0, emptyList(), listOf(Issue(dir, "couldn't create $name")), 0, emptyList())
        }
    }

    /**
     * Writes [bytes] as the new contents of file [path]. They go to a part file that is synced
     * and read back, then renamed over the old one in a single step: at every moment the file
     * is there, whole, old or new. The old version goes to the trash, and undo brings it back.
     */
    fun save(path: String, bytes: ByteArray): Outcome {
        val file = File(path)
        val dir = file.parentFile ?: return single(OpKind.EDIT, Issue(path, "no folder"))
        guard(path, confirmed = true)?.let { return single(OpKind.EDIT, it) }
        val vol = env.volumes.of(path)!!
        if (env.freeBytes(vol) < bytes.size + file.length() + SAVE_MARGIN_BYTES) return single(OpKind.EDIT, Issue(path, "not enough space on ${vol.label}"))
        val opId = journal.begin(OpKind.EDIT, null, emptyList(), emptyMap(), "save ${file.name}", env.clock())
        val part = File(dir, ".explore-$opId-0.part")
        var kept: TrashRecord? = null
        return try {
            journal.setPart(opId, part.path)
            FileOutputStream(part).use { it.write(bytes); it.flush(); it.fd.sync() }
            if (!part.readBytes().contentEquals(bytes)) throw IOException("the written file doesn't match")
            if (file.isFile) kept = env.trash.keepCopy(path)
            env.hooks.at(Point.BEFORE_RENAME_PART, path)
            Files.move(part.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            // On the CMF phone the swapped file came out with the old one's date.
            file.setLastModified(env.clock())
            journal.setPart(opId, null)
            kept?.let { journal.log(opId, Step(StepKind.TRASHED, path, it.trashPath, it.id)) }
            journal.log(opId, Step(StepKind.COPIED, "", path))
            journal.finish(opId, OpState.DONE)
            env.onChanged(listOf(path))
            Outcome(opId, OpState.DONE, 1, emptyList(), emptyList(), 0, listOf(path))
        } catch (e: IOException) {
            part.delete()
            kept?.let { k -> runCatching { env.trash.deleteForever(k.id) } }
            journal.finish(opId, OpState.FAILED)
            Outcome(opId, OpState.FAILED, 0, emptyList(), listOf(Issue(path, e.message ?: "couldn't save")), 0, emptyList())
        }
    }

    /** Protected items that need the user's OK before trashing (mode WARN). */
    /** Items the protection rules won't let go at all (Block mode). */
    fun blocked(paths: List<String>): List<Issue> {
        if (env.protection() != ProtectionMode.BLOCK) return emptyList()
        return paths.mapNotNull { p ->
            val vol = env.volumes.of(p) ?: return@mapNotNull null
            Protection.check(vol.kind, vol.relOf(p) ?: "", File(p).isDirectory)?.let { Issue(p, it.reason) }
        }
    }

    fun trashWarnings(paths: List<String>): List<Issue> {
        if (env.protection() != ProtectionMode.WARN) return emptyList()
        return paths.mapNotNull { p ->
            val vol = env.volumes.of(p) ?: return@mapNotNull null
            Protection.check(vol.kind, vol.relOf(p) ?: "", File(p).isDirectory)?.let { Issue(p, it.reason) }
        }
    }

    /** Moves [paths] to their volumes' trash. Protected items are skipped unless allowed. */
    fun trash(paths: List<String>, confirmedWarnings: Boolean = false): Outcome {
        val opId = journal.begin(OpKind.TRASH, null, emptyList(), emptyMap(), "trash ${paths.size}", env.clock())
        val skipped = ArrayList<Issue>()
        val failed = ArrayList<Issue>()
        var done = 0
        for (p in paths.distinct()) {
            val vol = env.volumes.of(p)
            if (vol == null) { failed += Issue(p, "not on a known drive"); continue }
            guardIssue(vol, p, File(p).isDirectory, confirmedWarnings)?.let { skipped += it; continue }
            try {
                val record = env.trash.trash(p)
                journal.log(opId, Step(StepKind.TRASHED, p, record.trashPath, record.id))
                done++
            } catch (e: IOException) {
                failed += Issue(p, e.message ?: "couldn't trash")
            }
        }
        val state = if (failed.isEmpty()) OpState.DONE else OpState.FAILED
        journal.finish(opId, state)
        if (done > 0) env.onChanged(paths)
        return Outcome(opId, state, done, skipped, failed, 0, emptyList())
    }

    /** Restores trash records [ids] to where they came from. */
    fun restore(ids: List<String>): Outcome {
        val opId = journal.begin(OpKind.RESTORE, null, emptyList(), emptyMap(), "restore ${ids.size}", env.clock())
        val failed = ArrayList<Issue>()
        val dests = ArrayList<String>()
        for (id in ids) {
            val record = env.trashIndex.get(id)
            try {
                val to = env.trash.restore(id)
                journal.log(opId, Step(StepKind.RESTORED, record?.trashPath ?: "", to, id))
                dests += to
            } catch (e: IOException) {
                failed += Issue(record?.originalPath ?: id, e.message ?: "couldn't restore")
            }
        }
        val state = if (failed.isEmpty()) OpState.DONE else OpState.FAILED
        journal.finish(opId, state)
        if (dests.isNotEmpty()) env.onChanged(dests)
        return Outcome(opId, state, dests.size, emptyList(), failed, 0, dests)
    }

    /** Why [path] can't be moved away (protection rules), or null if it can. */
    fun guard(path: String, confirmed: Boolean): Issue? {
        val vol = env.volumes.of(path) ?: return Issue(path, "not on a known drive")
        return guardIssue(vol, path, File(path).isDirectory, confirmed)
    }

    private fun guardIssue(vol: Volume, path: String, isDir: Boolean, confirmed: Boolean): Issue? {
        val guard = Protection.check(vol.kind, vol.relOf(path) ?: "", isDir) ?: return null
        return when (env.protection()) {
            ProtectionMode.BLOCK -> Issue(path, "protected: ${guard.reason}")
            ProtectionMode.WARN -> if (confirmed) null else Issue(path, "protected: ${guard.reason}")
            ProtectionMode.OFF -> null
        }
    }

    private fun single(kind: OpKind, issue: Issue): Outcome {
        val opId = journal.begin(kind, null, emptyList(), emptyMap(), kind.name.lowercase(), env.clock())
        journal.finish(opId, OpState.FAILED)
        return Outcome(opId, OpState.FAILED, 0, emptyList(), listOf(issue), 0, emptyList())
    }

    // ---------------------------------------------------------------- zip

    /**
     * Packs [paths] into a zip called [name] inside [dir]. It's written to a part file first and
     * renamed into place when complete; a taken name becomes "name (1).zip". Undo trashes it.
     */
    fun zip(paths: List<String>, dir: String, name: String, progress: (Progress) -> Unit = {}, cancelled: () -> Boolean = { false }): Outcome {
        val opId = journal.begin(OpKind.TRANSFER, Mode.COPY, emptyList(), emptyMap(), "zip $name", env.clock())
        val dstDir = File(dir)
        val part = File(dstDir, ".explore-$opId-0.part")
        journal.setPart(opId, part.path)
        val files = ArrayList<Pair<File, String>>()
        paths.forEach { collect(File(it), Names.sanitize(File(it).name), files) }
        val total = files.sumOf { if (it.first.isFile) it.first.length() else 0L }
        var done = 0L
        return try {
            FileOutputStream(part).use { fos ->
                val zos = java.util.zip.ZipOutputStream(java.io.BufferedOutputStream(fos, CHUNK))
                val buf = ByteArray(CHUNK)
                for ((f, entry) in files) {
                    if (cancelled()) throw Canceled()
                    if (f.isDirectory) {
                        zos.putNextEntry(java.util.zip.ZipEntry("$entry/"))
                        zos.closeEntry()
                        continue
                    }
                    zos.putNextEntry(java.util.zip.ZipEntry(entry).apply { time = f.lastModified() })
                    FileInputStream(f).use { input ->
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            if (cancelled()) throw Canceled()
                            zos.write(buf, 0, n)
                            done += n
                            progress(Progress(0, files.size, done, total, f.name))
                        }
                    }
                    zos.closeEntry()
                }
                zos.finish()
                zos.flush()
                fos.fd.sync()
            }
            val final = File(dstDir, Names.keepBoth(name) { Tree.childNamed(dstDir, it) != null })
            Files.move(part.toPath(), final.toPath(), StandardCopyOption.ATOMIC_MOVE)
            journal.setPart(opId, null)
            journal.log(opId, Step(StepKind.COPIED, "", final.path))
            journal.finish(opId, OpState.DONE)
            env.onChanged(listOf(final.path))
            Outcome(opId, OpState.DONE, 1, emptyList(), emptyList(), 0, listOf(final.path))
        } catch (c: Canceled) {
            part.delete()
            journal.finish(opId, OpState.CANCELED)
            Outcome(opId, OpState.CANCELED, 0, emptyList(), emptyList(), 0, emptyList())
        } catch (e: IOException) {
            part.delete()
            journal.finish(opId, OpState.FAILED)
            Outcome(opId, OpState.FAILED, 0, emptyList(), listOf(Issue(dir, e.message ?: "zip failed")), 0, emptyList())
        }
    }

    private fun collect(f: File, entry: String, out: MutableList<Pair<File, String>>) {
        if (Tree.isLink(f)) return
        out += f to entry
        if (f.isDirectory) f.listFiles()?.sortedBy { it.name }?.forEach { collect(it, "$entry/${Names.sanitize(it.name)}", out) }
    }

    /**
     * Extracts [zipPath] into a new folder next to it, named after the zip ("name (1)" if
     * taken). Everything is written into a hidden temporary folder first, then renamed into
     * place. Entries that try to escape the folder ("../") are skipped.
     */
    fun unzip(zipPath: String, progress: (Progress) -> Unit = {}, cancelled: () -> Boolean = { false }): Outcome {
        val zipFile = File(zipPath)
        val dir = zipFile.parentFile ?: return single(OpKind.TRANSFER, Issue(zipPath, "no folder"))
        val opId = journal.begin(OpKind.TRANSFER, Mode.COPY, emptyList(), emptyMap(), "unzip ${zipFile.name}", env.clock())
        val temp = File(dir, ".explore-$opId-unzip")
        journal.setPart(opId, temp.path)
        val skipped = ArrayList<Issue>()
        return try {
            if (!temp.mkdir()) throw IOException("can't create a folder here")
            val root = temp.canonicalPath + File.separator
            val zf = try {
                java.util.zip.ZipFile(zipFile)
            } catch (_: IllegalArgumentException) {
                java.util.zip.ZipFile(zipFile, charset("IBM437"))
            }
            zf.use { z ->
                val entries = z.entries().toList()
                val total = entries.sumOf { it.size.coerceAtLeast(0) }
                var done = 0L
                val buf = ByteArray(CHUNK)
                entries.forEachIndexed { i, e ->
                    if (cancelled()) throw Canceled()
                    val parts = e.name.replace('\\', '/').split('/').filter { it.isNotEmpty() && it != "." }
                    if (parts.isEmpty() || parts.any { it == ".." } || e.name.startsWith("/")) {
                        skipped += Issue(e.name, "unsafe path in the zip")
                        return@forEachIndexed
                    }
                    val target = File(temp, parts.joinToString("/") { Names.sanitize(it) })
                    if (!target.canonicalPath.startsWith(root)) {
                        skipped += Issue(e.name, "unsafe path in the zip")
                        return@forEachIndexed
                    }
                    if (e.isDirectory) {
                        target.mkdirs()
                    } else {
                        target.parentFile?.mkdirs()
                        z.getInputStream(e).use { input ->
                            FileOutputStream(target).use { out ->
                                while (true) {
                                    val n = input.read(buf)
                                    if (n < 0) break
                                    if (cancelled()) throw Canceled()
                                    out.write(buf, 0, n)
                                    done += n
                                    progress(Progress(i, entries.size, done, total, target.name))
                                }
                                out.fd.sync()
                            }
                        }
                        if (e.time > 0) target.setLastModified(e.time)
                    }
                }
            }
            val final = File(dir, Names.keepBoth(Names.stem(zipFile.name)) { Tree.childNamed(dir, it) != null })
            Files.move(temp.toPath(), final.toPath(), StandardCopyOption.ATOMIC_MOVE)
            journal.setPart(opId, null)
            journal.log(opId, Step(StepKind.COPIED, "", final.path))
            journal.finish(opId, OpState.DONE)
            env.onChanged(listOf(final.path))
            Outcome(opId, OpState.DONE, 1, skipped, emptyList(), 0, listOf(final.path))
        } catch (c: Canceled) {
            discardTemp(temp)
            journal.finish(opId, OpState.CANCELED)
            Outcome(opId, OpState.CANCELED, 0, skipped, emptyList(), 0, emptyList())
        } catch (e: Exception) {
            discardTemp(temp)
            journal.finish(opId, OpState.FAILED)
            Outcome(opId, OpState.FAILED, 0, skipped, listOf(Issue(zipPath, e.message ?: "unzip failed")), 0, emptyList())
        }
    }

    /** A half-extracted folder goes to the trash rather than being deleted outright. */
    private fun discardTemp(temp: File) {
        if (!temp.exists()) return
        if (temp.list()?.isEmpty() == true) temp.delete() else runCatching { env.trash.trash(temp.path) }
    }

    // ---------------------------------------------------------------- recovery and undo

    /**
     * Makes an interrupted operation safe: deletes its half-written part file and finishes
     * moves whose copy was complete (both copies exist with the same size). Afterwards the
     * operation is INTERRUPTED and can be resumed or rolled back.
     */
    fun recover(op: OpRecord) {
        op.part?.let { p ->
            val f = File(p)
            if (f.name == ".explore-${op.id}-*.part") {
                // A batch of parallel copies: every part file of this operation in that folder.
                f.parentFile?.listFiles()?.forEach { c ->
                    if (partRegex.matches(c.name) && c.name.startsWith(".explore-${op.id}-") && c.isFile) c.delete()
                }
            }
            if (partRegex.matches(f.name) && f.isFile) f.delete()
            if (unzipRegex.matches(f.name) && f.isDirectory) discardTemp(f)
        }
        for (s in journal.steps(op.id)) {
            if (s.kind != StepKind.MOVED) continue
            val from = File(s.from)
            val to = File(s.to)
            if (from.isFile && to.isFile && from.length() == to.length() && env.volumes.of(s.from) != env.volumes.of(s.to)) {
                from.delete()
            }
        }
        journal.setPart(op.id, null)
        // A save cut short left the old file in place: nothing to resume or roll back.
        journal.finish(op.id, if (op.kind == OpKind.EDIT) OpState.FAILED else OpState.INTERRUPTED)
    }

    /**
     * Reverses everything [op] did, newest first: moved items go back, copies and created
     * folders go away (copies to the trash, empty folders deleted), trashed items come
     * back. Nothing is overwritten on the way back: a taken name becomes "name (1)".
     *
     * With [deleteCopies] (putting a macro back) a copy is deleted instead of trashed, but
     * only while its original is still there: the copy is then just a duplicate, and
     * trashing it would only fill the destination's trash.
     */
    fun undo(op: OpRecord, progress: (Progress) -> Unit = {}, cancelled: () -> Boolean = { false }, deleteCopies: Boolean = false): Outcome {
        val steps = journal.steps(op.id).reversed()
        val undoId = journal.begin(OpKind.UNDO, null, emptyList(), emptyMap(), "undo ${op.label}", env.clock())
        val back = Run(undoId, Mode.MOVE, emptyMap(), resume = false, steps.size, 0, progress, cancelled, checkBusy = false)
        var state = OpState.DONE
        try {
            for (s in steps) {
                back.checkCancel()
                try {
                    when (s.kind) {
                        StepKind.MOVED -> {
                            val cur = File(s.to)
                            val orig = File(s.from)
                            val curVol = env.volumes.of(s.to)
                            val origVol = env.volumes.of(s.from)
                            if (!Tree.exists(cur)) back.failed += Issue(s.to, "no longer there")
                            else if (curVol == null || origVol == null) back.failed += Issue(s.to, "drive not mounted")
                            else back.place(cur, orig.parentFile!!, curVol, origVol, top = true, asName = orig.name)
                        }
                        StepKind.COPIED -> if (Tree.exists(File(s.to))) {
                            val copy = File(s.to)
                            val original = File(s.from)
                            // A new file (no original) still empty holds nothing worth a trip to the trash.
                            val emptyNew = s.from.isEmpty() && copy.isFile && copy.length() == 0L
                            val duplicate = deleteCopies && s.from.isNotEmpty() && copy.isFile && original.isFile && original.length() == copy.length()
                            if (emptyNew || duplicate) {
                                if (!copy.delete()) throw IOException("couldn't delete the copy")
                                back.removed(copy)
                                back.changed += copy.path
                                back.done++
                                continue
                            }
                            val record = env.trash.trash(s.to)
                            journal.log(undoId, Step(StepKind.TRASHED, s.to, record.trashPath, record.id))
                            back.done++
                        }
                        StepKind.TRASHED -> {
                            val to = env.trash.restore(s.extra)
                            journal.log(undoId, Step(StepKind.RESTORED, s.to, to, s.extra))
                            back.done++
                        }
                        StepKind.RESTORED -> if (Tree.exists(File(s.to))) {
                            val record = env.trash.trash(s.to)
                            journal.log(undoId, Step(StepKind.TRASHED, s.to, record.trashPath, record.id))
                            back.done++
                        }
                        StepKind.MKDIR -> {
                            val dir = File(s.to)
                            if (dir.isDirectory && dir.list()?.isEmpty() == true) dir.delete()
                        }
                    }
                } catch (e: IOException) {
                    back.failed += Issue(s.to, e.message ?: "couldn't undo")
                }
            }
            if (back.failed.isNotEmpty()) state = OpState.FAILED
        } catch (c: Canceled) {
            state = OpState.CANCELED
        } catch (a: Abort) {
            back.failed += Issue("", a.message ?: "stopped")
            state = OpState.FAILED
        }
        journal.finish(undoId, state)
        if (state == OpState.DONE) journal.finish(op.id, OpState.ROLLED_BACK)
        if (back.changed.isNotEmpty()) env.onChanged(back.changed.toList())
        return Outcome(undoId, state, back.done, back.skipped, back.failed, back.already, back.destinations)
    }
}
