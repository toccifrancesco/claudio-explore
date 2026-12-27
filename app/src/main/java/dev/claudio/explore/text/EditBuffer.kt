package dev.claudio.explore.text

/** At [at], [removed] became [inserted]. */
data class Edit(val at: Int, val removed: String, val inserted: String) {
    fun inverse() = Edit(at, inserted, removed)

    /**
     * This edit and then [next] as one, or null if they don't touch. [next] is in the
     * coordinates of the text after this one.
     */
    fun then(next: Edit): Edit? {
        val end = at + inserted.length
        val nextEnd = next.at + next.removed.length
        if (next.at > end || nextEnd < at) return null
        // What [next] removed before and after this edit's text was already there before it.
        val before = next.removed.take((at - next.at).coerceAtLeast(0))
        val after = next.removed.takeLast((nextEnd - end).coerceAtLeast(0))
        val head = inserted.take((next.at - at).coerceAtLeast(0))
        val tail = inserted.drop((nextEnd - at).coerceIn(0, inserted.length))
        return Edit(minOf(at, next.at), before + removed + after, head + next.inserted + tail)
    }
}

/**
 * The text being edited, with undo and redo. The text editor and the table both write here,
 * so undo works across them. Typing in one go is one undo step.
 */
class EditBuffer(initial: String, private val clock: () -> Long = System::currentTimeMillis) {
    private val sb = StringBuilder(initial)
    private val done = ArrayList<Edit>()
    private val undone = ArrayList<Edit>()
    private var lastAt = 0L

    val length get() = sb.length
    val text get() = sb.toString()
    val canUndo get() = done.isNotEmpty()
    val canRedo get() = undone.isNotEmpty()

    /** Something was written and not undone. */
    val changed get() = dropped || done.isNotEmpty()
    private var dropped = false

    fun slice(from: Int, to: Int): String = sb.substring(from, to)

    /** Replaces [count] characters at [at]; false if nothing changes. */
    fun replace(at: Int, count: Int, with: String): Boolean {
        val removed = sb.substring(at, at + count)
        if (removed == with) return false
        sb.replace(at, at + count, with)
        val e = Edit(at, removed, with)
        val now = clock()
        val joined = if (undone.isEmpty() && now - lastAt < TYPING_MS && !with.contains('\n')) done.lastOrNull()?.then(e) else null
        lastAt = now
        undone.clear()
        when {
            joined == null -> done += e
            joined.removed == joined.inserted -> done.removeAt(done.lastIndex)
            else -> done[done.lastIndex] = joined
        }
        if (done.size > MAX_STEPS) {
            done.removeAt(0)
            dropped = true
        }
        return true
    }

    /** Takes the last edit back; returns what that did to the text, or null. */
    fun undo(): Edit? = done.removeLastOrNull()?.let { undone += it; apply(it.inverse()) }

    fun redo(): Edit? = undone.removeLastOrNull()?.let { done += it; apply(it) }

    private fun apply(e: Edit): Edit {
        sb.replace(e.at, e.at + e.removed.length, e.inserted)
        lastAt = 0 // the next key starts a new step
        return e
    }

    private companion object {
        const val TYPING_MS = 1200L
        const val MAX_STEPS = 500
    }
}
