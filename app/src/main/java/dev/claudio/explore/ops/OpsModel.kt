package dev.claudio.explore.ops

import dev.claudio.explore.domain.ProtectionMode
import dev.claudio.explore.domain.Volume
import java.io.File

enum class Mode { COPY, MOVE }

/** What to do when the destination already has an item with the same name (ignoring case). */
enum class Choice(val label: String) {
    KEEP_BOTH("keep both"),
    SKIP("skip"),
    /** Files only. The old file is never destroyed: it goes to the trash first. */
    REPLACE("replace"),
    /** Folders only: put the contents into the existing folder. */
    MERGE("merge"),
}

/** One top-level thing to transfer: [src] (file or folder) goes into folder [dstDir]. */
data class Entry(val src: String, val dstDir: String)

/** The mounted volumes, to find which one holds a path. */
class Volumes(initial: List<Volume>) {
    /** Replaced when a drive is plugged in or removed. */
    @Volatile var all: List<Volume> = initial

    fun of(path: String): Volume? =
        all.filter { path == it.root || path.startsWith(it.root + "/") }.maxByOrNull { it.root.length }

    fun byId(id: String): Volume? = all.firstOrNull { it.id == id }
}

/** Points where tests inject failures. In the app, [Hooks.None]. */
enum class Point { COPY_CHUNK, BEFORE_RENAME_PART, BEFORE_DELETE_SOURCE, BEFORE_RENAME, BEFORE_TRASH }

fun interface Hooks {
    fun at(point: Point, path: String)

    companion object {
        val None = Hooks { _, _ -> }
    }
}

/** Everything the engine needs from the outside world. */
class Env(
    val volumes: Volumes,
    val journal: Journal,
    val trashIndex: TrashIndex,
    val freeBytes: (Volume) -> Long = { File(it.root).usableSpace },
    val protection: () -> ProtectionMode = { ProtectionMode.BLOCK },
    /** Read back every cross-volume copy and compare SHA-256 before deleting a source. */
    val verifyCopies: () -> Boolean = { true },
    val hooks: Hooks = Hooks.None,
    val clock: () -> Long = System::currentTimeMillis,
    /** A file modified this recently may still be written by another app: it's skipped. */
    val busyWindowMs: Long = 5_000,
    /** Small files copied at once across volumes (each FUSE call waits tens of ms on an SD card). */
    val parallelCopies: Int = 1,
    /** Paths whose contents changed, for the media scanner. */
    val onChanged: (List<String>) -> Unit = {},
) {
    val trash = Trash(this)
}

/** Live progress of a running operation. */
data class Progress(
    val itemsDone: Int,
    val itemsTotal: Int,
    val bytesDone: Long,
    val bytesTotal: Long,
    val current: String,
)

/** Something that didn't happen, and why. */
data class Issue(val path: String, val reason: String)

data class Outcome(
    val opId: Long,
    val state: OpState,
    val done: Int,
    val skipped: List<Issue>,
    val failed: List<Issue>,
    val alreadyThere: Int,
    /** Where the operation put things (top-level destinations), e.g. to reveal them. */
    val destinations: List<String>,
)

/** Thrown when the user cancels; the engine stops between chunks and cleans up the part file. */
class Canceled : Exception("canceled")
