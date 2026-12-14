package dev.claudio.explore.domain

/** Where a volume lives. Internal and SD are merged into one tree; USB drives stay separate. */
enum class VolumeKind { INTERNAL, SD, USB }

/**
 * A mounted storage volume.
 *
 * @param id stable id: "internal" or the volume UUID (e.g. "6335-3234").
 * @param root absolute path of the volume root, without a trailing slash.
 * @param fsType backing file system as reported by the kernel ("f2fs", "exfat", "vfat"…).
 */
data class Volume(
    val id: String,
    val kind: VolumeKind,
    val root: String,
    val label: String,
    val fsType: String,
) {
    /** FAT32 can't hold a file of 4 GiB or more. */
    val maxFileSize: Long get() = if (fsType == "vfat" || fsType == "msdos") 0xFFFFFFFFL else Long.MAX_VALUE

    /** Rejects characters FAT-family file systems forbid. Android's own storage forbids the same set. */
    val strictNames: Boolean get() = true

    /** The relative path of [absolute] inside this volume, or null if it isn't inside. */
    fun relOf(absolute: String): String? = when {
        absolute == root -> ""
        absolute.startsWith("$root/") -> absolute.substring(root.length + 1)
        else -> null
    }

    fun abs(rel: String): String = if (rel.isEmpty()) root else "$root/$rel"
}

/** A tree the user browses: the merged internal+SD tree, or one USB drive. */
sealed interface Scope {
    data object Merged : Scope
    data class Drive(val volumeId: String) : Scope
}

/** A folder in a scope, addressed by its path relative to the volume root(s). */
data class Place(val scope: Scope, val rel: String = "") {
    val isRoot get() = rel.isEmpty()
    val name get() = Rel.name(rel)
    fun child(name: String) = Place(scope, Rel.join(rel, name))
    fun parent(): Place? = if (isRoot) null else Place(scope, Rel.parent(rel))
}

/** Helpers for '/'-separated relative paths ("" is the root). */
object Rel {
    fun join(parent: String, name: String) = if (parent.isEmpty()) name else "$parent/$name"
    fun parent(rel: String) = rel.substringBeforeLast('/', "")
    fun name(rel: String) = rel.substringAfterLast('/')
    fun segments(rel: String) = if (rel.isEmpty()) emptyList() else rel.split('/')

    /** Case-insensitive key: Android's shared storage and FAT/exFAT cards both ignore case. */
    fun key(name: String) = name.lowercase()

    /** True if [rel] is [ancestor] itself or lies inside it (case-insensitive). */
    fun isWithin(rel: String, ancestor: String): Boolean {
        if (ancestor.isEmpty()) return true
        val r = key(rel)
        val a = key(ancestor)
        return r == a || r.startsWith("$a/")
    }
}

/** One entry as listed from one volume. */
data class RawEntry(
    val name: String,
    val isDir: Boolean,
    val size: Long,
    val modified: Long,
    /** Creation time in ms, when the file system exposes it. */
    val created: Long?,
    val isSymlink: Boolean = false,
) {
    val hidden get() = name.startsWith(".")
}

/** A real file or folder on one volume. */
data class Copy(
    val volume: Volume,
    val path: String,
    val size: Long,
    val modified: Long,
    val created: Long?,
    val isSymlink: Boolean = false,
)

/**
 * One row of the merged tree. A folder found on both sides is one item with two copies; a
 * file is always one item with exactly one copy (same-named files on both sides are two rows).
 */
data class Item(
    val name: String,
    val isDir: Boolean,
    val copies: List<Copy>,
) {
    val kinds: Set<VolumeKind> get() = copies.mapTo(LinkedHashSet()) { it.volume.kind }
    val size: Long get() = copies.sumOf { it.size }
    val modified: Long get() = copies.maxOf { it.modified }
    val created: Long? get() = copies.mapNotNull { it.created }.maxOrNull()
    val hidden get() = name.startsWith(".")
    val extension get() = Names.extension(name)

    /** Stable identity for selection: the path for files, the folder name for merged folders. */
    val key: String get() = if (isDir) "d:" + copies.joinToString("|") { it.path } else "f:" + copies.single().path
}
