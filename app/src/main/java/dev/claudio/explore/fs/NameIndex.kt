package dev.claudio.explore.fs

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * What search remembers of each folder it walked: the names inside and which are folders,
 * keyed by the folder's path and trusted while its modified time is unchanged. Walking the
 * phone's tree costs one stat per entry through FUSE (~10 s for 50,000 files); with this,
 * a repeat search costs one stat per folder. Kept in memory and in [file] between launches.
 */
class NameIndex(private val file: File) {
    /** One folder: per entry its name, [flags] ([DIR], [LINK]), size and modified time. */
    class Dir(
        val modified: Long,
        val listedAt: Long,
        val names: Array<String>,
        val flags: ByteArray,
        val sizes: LongArray,
        val times: LongArray,
    )

    private val map = ConcurrentHashMap<String, Dir>()
    @Volatile private var loaded = false
    @Volatile private var dirty = false

    /**
     * The remembered listing of [path] if it still holds: same modified time, and that time
     * was at least [SETTLE_MS] old when the folder was listed (file systems with coarse
     * times, like FAT's 2 s, could otherwise hide a change made right after the listing).
     */
    fun get(path: String, modified: Long): Dir? {
        val d = map[path] ?: return null
        return d.takeIf { modified > 0 && it.modified == modified && it.listedAt - it.modified >= SETTLE_MS }
    }

    fun put(path: String, d: Dir) {
        map[path] = d
        dirty = true
    }

    /** [dir]'s entries: remembered if the folder hasn't changed, listed (and remembered) if it has. */
    fun listing(dir: File, onListed: () -> Unit = {}): Dir? {
        val modified = dir.lastModified()
        get(dir.path, modified)?.let { return it }
        val entries = Lister.list(dir) ?: return null
        onListed()
        val d = Dir(
            modified,
            System.currentTimeMillis(),
            Array(entries.size) { entries[it].name },
            ByteArray(entries.size) { i ->
                val e = entries[i]
                ((if (e.isDir && !e.isSymlink) DIR.toInt() else 0) or (if (e.isSymlink) LINK.toInt() else 0)).toByte()
            },
            LongArray(entries.size) { entries[it].size },
            LongArray(entries.size) { entries[it].modified },
        )
        put(dir.path, d)
        return d
    }

    @Synchronized
    fun load() {
        if (loaded) return
        loaded = true
        runCatching {
            DataInputStream(file.inputStream().buffered(1 shl 16)).use { input ->
                if (input.readInt() != VERSION) return
                repeat(input.readInt()) {
                    val path = input.readUTF()
                    val modified = input.readLong()
                    val listedAt = input.readLong()
                    val n = input.readInt()
                    val names = Array(n) { input.readUTF() }
                    val flags = ByteArray(n) { input.readByte() }
                    val sizes = LongArray(n) { input.readLong() }
                    val times = LongArray(n) { input.readLong() }
                    map[path] = Dir(modified, listedAt, names, flags, sizes, times)
                }
            }
        }.onFailure { map.clear() }
    }

    @Synchronized
    fun save() {
        if (!dirty) return
        dirty = false
        if (map.size > MAX_DIRS) map.clear()
        runCatching {
            val tmp = File(file.path + ".tmp")
            DataOutputStream(tmp.outputStream().buffered(1 shl 16)).use { out ->
                out.writeInt(VERSION)
                val entries = map.entries.toList()
                out.writeInt(entries.size)
                for ((path, d) in entries) {
                    out.writeUTF(path)
                    out.writeLong(d.modified)
                    out.writeLong(d.listedAt)
                    out.writeInt(d.names.size)
                    d.names.forEach(out::writeUTF)
                    d.flags.forEach { out.writeByte(it.toInt()) }
                    d.sizes.forEach(out::writeLong)
                    d.times.forEach(out::writeLong)
                }
            }
            tmp.renameTo(file)
        }
    }

    companion object {
        private const val VERSION = 2
        const val DIR: Byte = 1
        const val LINK: Byte = 2
        const val SETTLE_MS = 3000L
        private const val MAX_DIRS = 50_000
    }
}
