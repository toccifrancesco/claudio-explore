package dev.claudio.explore.ops

/** What an operation was asked to do. */
enum class OpKind { TRANSFER, TRASH, RENAME, NEW_FOLDER, RESTORE, UNDO, EDIT }

enum class OpState { RUNNING, DONE, CANCELED, FAILED, INTERRUPTED, ROLLED_BACK }

/** One thing that really happened on disk, in order. Undo and rollback replay these backwards. */
enum class StepKind {
    /** [from] was moved to [to] (a rename, or a verified copy whose source was then deleted). */
    MOVED,
    /** [from] was copied to [to]; [from] is untouched. */
    COPIED,
    /** [from] was moved into the trash at [to]; the trash record id is [extra]. */
    TRASHED,
    /** Folder [to] was created. */
    MKDIR,
    /** Trash record [extra] was restored from [from] to [to]. */
    RESTORED,
}

data class Step(val kind: StepKind, val from: String, val to: String, val extra: String = "")

data class OpRecord(
    val id: Long,
    val kind: OpKind,
    val mode: Mode?,
    val entries: List<Entry>,
    val choices: Map<String, Choice>,
    val state: OpState,
    /** The `.explore-part` file being written, if any: deleted on recovery. */
    val part: String?,
    val startedAt: Long,
    val label: String,
)

/**
 * The write-ahead record of every operation. The engine writes to it before and after each
 * change, so a crash can always be resumed or rolled back. Implemented with Room in the app
 * and in memory in tests.
 */
interface Journal {
    fun begin(kind: OpKind, mode: Mode?, entries: List<Entry>, choices: Map<String, Choice>, label: String, at: Long): Long
    fun setPart(opId: Long, part: String?)
    fun log(opId: Long, step: Step)
    fun finish(opId: Long, state: OpState)
    /** Marks an interrupted operation as running again, to resume it under the same id. */
    fun reopen(opId: Long)
    fun op(opId: Long): OpRecord?
    fun steps(opId: Long): List<Step>
    /** Operations still marked running: the app died while they ran. */
    fun unfinished(): List<OpRecord>
    /** The most recent finished operation that can be undone, if any. */
    fun lastUndoable(): OpRecord?
}

/** A journal kept in memory: for tests, and as a fallback. Thread-safe. */
class MemoryJournal : Journal {
    private val ops = LinkedHashMap<Long, OpRecord>()
    private val steps = HashMap<Long, MutableList<Step>>()
    private var next = 1L

    @Synchronized
    override fun begin(kind: OpKind, mode: Mode?, entries: List<Entry>, choices: Map<String, Choice>, label: String, at: Long): Long {
        val id = next++
        ops[id] = OpRecord(id, kind, mode, entries, choices, OpState.RUNNING, null, at, label)
        steps[id] = ArrayList()
        return id
    }

    @Synchronized override fun setPart(opId: Long, part: String?) { ops[opId] = ops.getValue(opId).copy(part = part) }
    @Synchronized override fun log(opId: Long, step: Step) { steps.getValue(opId) += step }
    @Synchronized override fun finish(opId: Long, state: OpState) { ops[opId] = ops.getValue(opId).copy(state = state, part = null) }
    @Synchronized override fun reopen(opId: Long) { ops[opId] = ops.getValue(opId).copy(state = OpState.RUNNING) }
    @Synchronized override fun op(opId: Long) = ops[opId]
    @Synchronized override fun steps(opId: Long): List<Step> = steps[opId].orEmpty().toList()
    @Synchronized override fun unfinished() = ops.values.filter { it.state == OpState.RUNNING }

    @Synchronized
    override fun lastUndoable() = ops.values.lastOrNull {
        it.kind != OpKind.UNDO && it.state in setOf(OpState.DONE, OpState.CANCELED, OpState.FAILED) && steps[it.id].orEmpty().isNotEmpty()
    }
}
