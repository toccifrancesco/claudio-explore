package dev.claudio.explore.ops

import dev.claudio.explore.domain.Names
import dev.claudio.explore.domain.Protection
import dev.claudio.explore.domain.Rel
import dev.claudio.explore.domain.Volume
import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import kotlin.random.Random

/** A trashed item: where it came from and where it waits. */
data class TrashRecord(
    val id: String,
    val volumeId: String,
    val originalPath: String,
    val trashPath: String,
    val trashedAt: Long,
    val isDir: Boolean,
    val size: Long,
) {
    val name get() = originalPath.substringAfterLast('/')
}

interface TrashIndex {
    fun add(record: TrashRecord)
    fun remove(id: String)
    fun get(id: String): TrashRecord?
    fun all(): List<TrashRecord>
}

class MemoryTrashIndex : TrashIndex {
    private val map = LinkedHashMap<String, TrashRecord>()
    @Synchronized override fun add(record: TrashRecord) { map[record.id] = record }
    @Synchronized override fun remove(id: String) { map.remove(id) }
    @Synchronized override fun get(id: String) = map[id]
    @Synchronized override fun all() = map.values.toList()
}

/**
 * Each volume keeps its own trash in `<root>/.Trash-explore/<id>/<name>`, so trashing is a
 * rename on the same volume: instant, and nothing crosses volumes. A `.nomedia` file keeps
 * galleries from showing trashed photos.
 */
class Trash(private val env: Env) {
    companion object {
        const val KEEP_DAYS = 30L
        const val DAY_MS = 24L * 60 * 60 * 1000
    }

    fun dirOf(volume: Volume) = File(volume.root, Protection.TRASH_DIR)

    /** Moves [path] into its volume's trash and records it. Returns the record. */
    fun trash(path: String): TrashRecord {
        val src = File(path)
        val volume = env.volumes.of(path) ?: throw IOException("not on a known volume")
        if (!Files.exists(src.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)) throw IOException("missing")
        val root = dirOf(volume)
        if (!root.isDirectory && !root.mkdirs()) throw IOException("can't create the trash folder")
        File(root, ".nomedia").let { if (!it.exists()) it.createNewFile() }
        val id = "${env.clock()}-${Random.nextInt(0, Int.MAX_VALUE).toString(36)}"
        val holder = File(root, id)
        if (!holder.mkdir()) throw IOException("can't create the trash folder")
        val dst = File(holder, src.name)
        val isDir = src.isDirectory && !Files.isSymbolicLink(src.toPath())
        val size = if (isDir) Tree.bytes(src) else src.length()
        env.hooks.at(Point.BEFORE_TRASH, path)
        try {
            Files.move(src.toPath(), dst.toPath(), StandardCopyOption.ATOMIC_MOVE)
        } catch (e: IOException) {
            holder.delete()
            throw e
        }
        val record = TrashRecord(id, volume.id, path, dst.path, env.clock(), isDir, size)
        env.trashIndex.add(record)
        return record
    }

    /** Puts a copy of file [path] in the trash, leaving the file alone: the version before an edit. */
    fun keepCopy(path: String): TrashRecord {
        val src = File(path)
        val volume = env.volumes.of(path) ?: throw IOException("not on a known volume")
        val root = dirOf(volume)
        if (!root.isDirectory && !root.mkdirs()) throw IOException("can't create the trash folder")
        File(root, ".nomedia").let { if (!it.exists()) it.createNewFile() }
        val id = "${env.clock()}-${Random.nextInt(0, Int.MAX_VALUE).toString(36)}"
        val holder = File(root, id)
        if (!holder.mkdir()) throw IOException("can't create the trash folder")
        val dst = File(holder, src.name)
        try {
            src.inputStream().use { input -> dst.outputStream().use { out -> input.copyTo(out); out.fd.sync() } }
            if (dst.length() != src.length()) throw IOException("couldn't keep the old version")
        } catch (e: IOException) {
            dst.delete()
            holder.delete()
            throw e
        }
        dst.setLastModified(src.lastModified())
        val record = TrashRecord(id, volume.id, path, dst.path, env.clock(), false, src.length())
        env.trashIndex.add(record)
        return record
    }

    /**
     * Puts a trashed item back where it was. If that name is taken now, it comes back as
     * "name (1)" instead: nothing is ever overwritten. Returns the restored path.
     */
    fun restore(id: String): String {
        val record = env.trashIndex.get(id) ?: throw IOException("not in the trash")
        val src = File(record.trashPath)
        if (!Files.exists(src.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            env.trashIndex.remove(id)
            throw IOException("the trashed item is gone")
        }
        val original = File(record.originalPath)
        val parent = original.parentFile ?: throw IOException("no parent folder")
        if (!parent.isDirectory && !parent.mkdirs()) throw IOException("can't recreate ${parent.path}")
        val name = Names.keepBoth(original.name) { Tree.childNamed(parent, it) != null }
        val dst = File(parent, name)
        Files.move(src.toPath(), dst.toPath(), StandardCopyOption.ATOMIC_MOVE)
        File(record.trashPath).parentFile?.delete()
        env.trashIndex.remove(id)
        return dst.path
    }

    /** Deletes a trashed item for good. */
    fun deleteForever(id: String) {
        val record = env.trashIndex.get(id) ?: return
        val holder = File(record.trashPath).parentFile
        if (holder != null && holder.exists()) SafeDelete.insideTrash(holder, env)
        env.trashIndex.remove(id)
    }

    /** Deletes everything trashed more than [KEEP_DAYS] days ago. Returns how many. */
    fun purge(now: Long = env.clock()): Int {
        val old = env.trashIndex.all().filter { now - it.trashedAt >= KEEP_DAYS * DAY_MS }
        old.forEach { runCatching { deleteForever(it.id) } }
        return old.size
    }

    fun daysLeft(record: TrashRecord, now: Long = env.clock()): Int =
        (KEEP_DAYS - (now - record.trashedAt) / DAY_MS).toInt().coerceAtLeast(0)
}

/**
 * The only code allowed to delete non-empty things, and only inside a volume's trash folder.
 * It never follows symlinks.
 */
object SafeDelete {
    fun insideTrash(target: File, env: Env) {
        val volume = env.volumes.of(target.path) ?: throw IOException("not on a known volume")
        val rel = volume.relOf(target.path) ?: throw IOException("not on a known volume")
        require(Rel.isWithin(rel, Protection.TRASH_DIR) && rel.length > Protection.TRASH_DIR.length) {
            "refusing to delete outside the trash: ${target.path}"
        }
        Files.walkFileTree(target.toPath(), object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                Files.delete(file)
                return FileVisitResult.CONTINUE
            }

            override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                if (exc != null) throw exc
                Files.delete(dir)
                return FileVisitResult.CONTINUE
            }
        })
    }
}

/** Small read-only helpers over the real file system. */
object Tree {
    /** Total bytes of the files under [dir], not following symlinks. */
    fun bytes(dir: File): Long {
        var total = 0L
        runCatching {
            Files.walkFileTree(dir.toPath(), object : SimpleFileVisitor<Path>() {
                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (attrs.isRegularFile) total += attrs.size()
                    return FileVisitResult.CONTINUE
                }

                override fun visitFileFailed(file: Path, exc: IOException) = FileVisitResult.CONTINUE
            })
        }
        return total
    }

    /** The child of [dir] whose name equals [name] ignoring case, if any. */
    fun childNamed(dir: File, name: String): File? {
        val key = Rel.key(name)
        return dir.list()?.firstOrNull { Rel.key(it) == key }?.let { File(dir, it) }
    }

    /** The names in [dir] by their case-folded key (one listing). */
    fun namesByKey(dir: File): Map<String, String> {
        val m = HashMap<String, String>()
        dir.list()?.forEach { m[Rel.key(it)] = it }
        return m
    }

    fun isLink(f: File) = Files.isSymbolicLink(f.toPath())

    fun exists(f: File) = Files.exists(f.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)
}
