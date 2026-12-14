package dev.claudio.explore.data

import dev.claudio.explore.ops.Choice
import dev.claudio.explore.ops.Entry
import dev.claudio.explore.ops.Journal
import dev.claudio.explore.ops.Mode
import dev.claudio.explore.ops.OpKind
import dev.claudio.explore.ops.OpRecord
import dev.claudio.explore.ops.OpState
import dev.claudio.explore.ops.Step
import dev.claudio.explore.ops.StepKind
import dev.claudio.explore.ops.TrashIndex
import dev.claudio.explore.ops.TrashRecord

/** The engine's journal, in Room. Called from the engine's IO thread. */
class RoomJournal(private val db: ExploreDb) : Journal {
    private val dao get() = db.ops()

    override fun begin(kind: OpKind, mode: Mode?, entries: List<Entry>, choices: Map<String, Choice>, label: String, at: Long): Long {
        var id = 0L
        db.runInTransaction {
            id = dao.insertOp(OpEntity(kind = kind.name, mode = mode?.name, state = OpState.RUNNING.name, part = null, startedAt = at, label = label))
            dao.insertEntries(entries.mapIndexed { i, e -> OpEntryEntity(id, i, e.src, e.dstDir) })
            dao.insertChoices(choices.map { (src, c) -> OpChoiceEntity(id, src, c.name) })
        }
        return id
    }

    override fun setPart(opId: Long, part: String?) = dao.setPart(opId, part)
    override fun log(opId: Long, step: Step) = dao.insertStep(StepEntity(opId = opId, kind = step.kind.name, fromPath = step.from, toPath = step.to, extra = step.extra))
    override fun finish(opId: Long, state: OpState) = dao.setState(opId, state.name)
    override fun reopen(opId: Long) = dao.reopen(opId, OpState.RUNNING.name)
    override fun op(opId: Long): OpRecord? = dao.op(opId)?.let(::record)
    override fun steps(opId: Long) = dao.steps(opId).map { Step(StepKind.valueOf(it.kind), it.fromPath, it.toPath, it.extra) }
    override fun unfinished() = dao.running().map(::record)
    override fun lastUndoable() = dao.lastUndoable()?.let(::record)

    fun interrupted() = dao.interrupted().map(::record)

    private fun record(e: OpEntity) = OpRecord(
        id = e.id,
        kind = OpKind.valueOf(e.kind),
        mode = e.mode?.let(Mode::valueOf),
        entries = dao.entries(e.id).map { Entry(it.src, it.dstDir) },
        choices = dao.choices(e.id).associate { it.src to Choice.valueOf(it.choice) },
        state = OpState.valueOf(e.state),
        part = e.part,
        startedAt = e.startedAt,
        label = e.label,
    )
}

class RoomTrashIndex(private val db: ExploreDb) : TrashIndex {
    override fun add(record: TrashRecord) = db.trash().insert(
        TrashEntity(record.id, record.volumeId, record.originalPath, record.trashPath, record.trashedAt, record.isDir, record.size),
    )

    override fun remove(id: String) = db.trash().delete(id)
    override fun get(id: String) = db.trash().get(id)?.let(::toRecord)
    override fun all() = db.trash().all().map(::toRecord)
}

fun toRecord(t: TrashEntity) = TrashRecord(t.id, t.volumeId, t.originalPath, t.trashPath, t.trashedAt, t.isDir, t.size)

/** Macro runs in Room, so a run the app was killed in can be put back at the next launch. */
class RoomRunLog(private val db: ExploreDb) : dev.claudio.explore.macro.RunLog {
    private val dao get() = db.macros()

    override fun begin(macroId: Long, name: String, at: Long): Long =
        dao.insertRun(MacroRunEntity(macroId = macroId, name = name, state = dev.claudio.explore.macro.RunState.RUNNING.name, startedAt = at))

    override fun addOp(runId: Long, opId: Long) = dao.insertRunOp(MacroRunOpEntity(runId, opId))
    override fun ops(runId: Long): List<Long> = dao.runOps(runId)
    override fun finish(runId: Long, state: dev.claudio.explore.macro.RunState) = dao.setRunState(runId, state.name)
    override fun get(runId: Long) = dao.run(runId)?.toRecord()
    override fun unfinished() = dao.unfinishedRuns().map { it.toRecord() }

    private fun MacroRunEntity.toRecord() =
        dev.claudio.explore.macro.RunRecord(id, macroId, name, dev.claudio.explore.macro.RunState.valueOf(state), startedAt)
}
