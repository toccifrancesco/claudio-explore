package dev.claudio.explore.macro

import dev.claudio.explore.domain.Names
import dev.claudio.explore.ops.Canceled
import dev.claudio.explore.ops.Choice
import dev.claudio.explore.ops.Clash
import dev.claudio.explore.ops.Engine
import dev.claudio.explore.ops.Issue
import dev.claudio.explore.ops.Journal
import dev.claudio.explore.ops.OpKind
import dev.claudio.explore.ops.OpState
import dev.claudio.explore.ops.Outcome
import dev.claudio.explore.ops.Progress
import dev.claudio.explore.ops.Tree
import java.io.File

enum class RunState { RUNNING, DONE, ROLLED_BACK, FAILED, KEPT }

data class RunRecord(val id: Long, val macroId: Long, val name: String, val state: RunState, val startedAt: Long)

/** Which engine operations belong to which macro run, so a run can be put back as a whole. */
interface RunLog {
    fun begin(macroId: Long, name: String, at: Long): Long
    fun addOp(runId: Long, opId: Long)
    fun ops(runId: Long): List<Long>
    fun finish(runId: Long, state: RunState)
    fun get(runId: Long): RunRecord?
    fun unfinished(): List<RunRecord>
    /** Every op id that belongs to a run still waiting for put back / keep. */
    fun opsOfUnfinished(): Set<Long> = unfinished().flatMapTo(HashSet()) { ops(it.id) }
}

class MemoryRunLog : RunLog {
    private val runs = LinkedHashMap<Long, RunRecord>()
    private val ops = HashMap<Long, MutableList<Long>>()
    private var next = 1L

    @Synchronized override fun begin(macroId: Long, name: String, at: Long): Long {
        val id = next++
        runs[id] = RunRecord(id, macroId, name, RunState.RUNNING, at)
        ops[id] = ArrayList()
        return id
    }
    @Synchronized override fun addOp(runId: Long, opId: Long) { ops.getValue(runId) += opId }
    @Synchronized override fun ops(runId: Long): List<Long> = ops[runId].orEmpty().toList()
    @Synchronized override fun finish(runId: Long, state: RunState) { runs[runId] = runs.getValue(runId).copy(state = state) }
    @Synchronized override fun get(runId: Long) = runs[runId]
    @Synchronized override fun unfinished() = runs.values.filter { it.state == RunState.RUNNING }
}

/** Tells the macro runner about every operation the engine starts while a macro runs. */
class WatchedJournal(private val inner: Journal) : Journal by inner {
    @Volatile var onBegin: ((Long, OpKind) -> Unit)? = null

    override fun begin(
        kind: OpKind,
        mode: dev.claudio.explore.ops.Mode?,
        entries: List<dev.claudio.explore.ops.Entry>,
        choices: Map<String, Choice>,
        label: String,
        at: Long,
    ): Long = inner.begin(kind, mode, entries, choices, label, at).also { id -> onBegin?.invoke(id, kind) }
}

/** How a run ended. [message] says why it stopped early, if it did. */
data class RunReport(
    val runId: Long,
    val state: RunState,
    val done: Int,
    val skipped: List<Issue>,
    val failed: List<Issue>,
    val message: String?,
) {
    fun toOutcome() = Outcome(
        -runId,
        when (state) {
            RunState.DONE, RunState.KEPT -> if (failed.isEmpty()) OpState.DONE else OpState.FAILED
            RunState.ROLLED_BACK -> OpState.ROLLED_BACK
            else -> OpState.FAILED
        },
        done, skipped, failed, 0, emptyList(),
    )
}

/**
 * Runs a macro phase by phase through the [Engine], so it can do nothing a manual operation
 * couldn't: no overwrite, no delete, the same protection rules. Each phase is planned on the
 * disk as it is just before it runs; any question not answered already is asked, and the run
 * waits. A cancel, a full drive or an error in the script puts everything back.
 */
class MacroRunner(
    private val engine: Engine,
    private val journal: WatchedJournal,
    private val env: MacroEnv,
    private val log: RunLog,
) {
    private class Failed(message: String, val issues: List<Issue> = emptyList()) : Exception(message)

    suspend fun run(
        macroId: Long,
        name: String,
        script: Script,
        initial: Answers,
        ask: suspend (Plan) -> Answers?,
        progress: (String, Progress?) -> Unit,
        cancelled: () -> Boolean,
    ): RunReport {
        val runId = log.begin(macroId, name, env.clock())
        journal.onBegin = { id, kind -> if (kind != OpKind.UNDO) log.addOp(runId, id) }
        var answers = initial
        val skipped = ArrayList<Issue>()
        val failed = ArrayList<Issue>()
        var done = 0
        var message: String? = null
        val phases = script.phases.size

        suspend fun askMore(plan: Plan) {
            val unanswered = plan.unanswered(answers)
            if (!unanswered.questions) return
            answers += ask(unanswered) ?: throw Canceled()
        }

        try {
            var prev = emptyList<String>()
            for (i in 0 until phases) {
                if (cancelled()) throw Canceled()
                val where = if (phases > 1) "phase ${i + 1}/$phases" else ""
                var plan = Planner(env, answers).planPhase(script, i, prev)
                // Answers can change the plan (a skip, a merge), which can raise new questions.
                for (round in 0 until 5) {
                    if (!plan.unanswered(answers).questions) break
                    askMore(plan)
                    plan = Planner(env, answers).planPhase(script, i, prev)
                }
                if (plan.noSpace.isNotEmpty()) throw Failed("not enough space", plan.noSpace)
                skipped += plan.blocked
                val steps = plan.phases.single().steps
                for ((k, step) in steps.withIndex()) {
                    if (cancelled()) throw Canceled()
                    val label = listOf(where, if (steps.size > 1) "step ${k + 1}/${steps.size}" else "", step.label).filter { it.isNotEmpty() }.joinToString(" · ")
                    progress(label, null)
                    val o = execute(step, { answers }, { p -> askMore(p) }, { p -> progress(label, p) }, cancelled)
                    when (o.state) {
                        OpState.CANCELED -> throw Canceled()
                        else -> Unit
                    }
                    done += o.done
                    skipped += o.skipped
                    // A failure with no path is the engine stopping as a whole (disk full, drive gone).
                    o.failed.firstOrNull { it.path.isEmpty() }?.let { throw Failed(it.reason, o.failed) }
                    failed += o.failed
                }
                prev = plan.results.filter { Tree.exists(File(it)) }
                if (plan.stopped != null) { message = plan.stopped; break }
            }
            journal.onBegin = null
            log.finish(runId, RunState.DONE)
            return RunReport(runId, RunState.DONE, done, skipped, failed, message)
        } catch (e: Exception) {
            journal.onBegin = null
            val why = when (e) {
                is Canceled -> "stopped: everything was put back"
                is Failed -> "${e.message}: everything was put back"
                is ScriptError -> "line ${e.line}: ${e.message}. Everything was put back"
                else -> "${e.message ?: "error"}: everything was put back"
            }
            val back = rollback(runId) { s, p -> progress("putting back · $s", p) }
            val issues = (e as? Failed)?.issues.orEmpty() + back.failed
            return RunReport(runId, back.state, done, skipped, issues, if (back.state == RunState.ROLLED_BACK) why else "stopped, but some items couldn't go back")
        }
    }

    private suspend fun execute(
        step: PlanStep,
        answers: () -> Answers,
        askMore: suspend (Plan) -> Unit,
        progress: (Progress) -> Unit,
        cancelled: () -> Boolean,
    ): Outcome = when (step) {
        is PlanStep.Transfer -> {
            var pre = engine.preflight(step.mode, step.entries)
            val clashes = pre.clashes.map { MacroClash("${it.src}>${it.dst}", it, rename = false) }
            askMore(questions(clashes, pre.warnings))
            if (pre.noSpace.isNotEmpty()) throw Failed("not enough space", pre.noSpace)
            val a = answers()
            val choices = pre.clashes.associate { c -> c.src to (a.choices["${c.src}>${c.dst}"] ?: c.options.first()) }
            val extra = pre.blocked + pre.skips
            if (pre.entries.isEmpty()) Outcome(0, OpState.DONE, 0, extra, emptyList(), 0, emptyList())
            else engine.run(pre, choices, step.label, progress, cancelled).let { it.copy(skipped = extra + it.skipped) }
        }
        is PlanStep.Trash -> {
            askMore(questions(emptyList(), engine.trashWarnings(step.paths)))
            engine.trash(step.paths, confirmedWarnings = true)
        }
        is PlanStep.Rename -> {
            val src = File(step.path)
            val parent = src.parentFile
            var name = step.newName
            val existing = parent?.let { Tree.childNamed(it, name) }
            var skip = false
            if (existing != null && !existing.path.equals(src.path, ignoreCase = true)) {
                val c = Clash(src.path, existing.path, src.isDirectory, existing.isDirectory, nested = false)
                val key = "${c.src}>${c.dst}"
                askMore(questions(listOf(MacroClash(key, c, rename = true)), emptyList()))
                if (answers().choices[key] == Choice.SKIP) skip = true
                else name = Names.keepBoth(name) { Tree.childNamed(parent, it) != null }
            }
            engine.guard(step.path, confirmed = false)?.let { w ->
                if (w.reason.startsWith("protected")) askMore(questions(emptyList(), listOf(w)))
            }
            if (skip) Outcome(0, OpState.DONE, 0, listOf(Issue(step.path, "skipped: $name is taken")), emptyList(), 0, emptyList())
            else engine.rename(step.path, name, confirmedWarning = true).let { o ->
                // A blocked (protected) item is a skip, not a failure of the macro.
                if (o.state == OpState.FAILED && o.failed.any { it.reason.startsWith("protected") }) o.copy(state = OpState.DONE, skipped = o.failed, failed = emptyList())
                else o
            }
        }
        is PlanStep.Mkdir -> {
            val dir = File(step.dir, step.name)
            if (dir.isDirectory || Tree.childNamed(File(step.dir), step.name)?.isDirectory == true) {
                Outcome(0, OpState.DONE, 0, emptyList(), emptyList(), 0, emptyList())
            } else {
                File(step.dir).let { if (!it.isDirectory) throw Failed("${step.dir} is missing") }
                engine.newFolder(step.dir, step.name)
            }
        }
    }

    private fun questions(clashes: List<MacroClash>, warnings: List<Issue>) =
        Plan(emptyList(), clashes, warnings, emptyList(), emptyList(), null, emptyList())

    /** Puts back everything run [runId] did, newest first. */
    fun rollback(runId: Long, progress: (String, Progress?) -> Unit = { _, _ -> }): RunReport {
        val failed = ArrayList<Issue>()
        val ops = log.ops(runId).reversed()
        for ((k, id) in ops.withIndex()) {
            val op = journal.op(id) ?: continue
            if (op.kind == OpKind.UNDO || op.state == OpState.ROLLED_BACK) continue
            if (journal.steps(id).isEmpty()) {
                journal.finish(id, OpState.ROLLED_BACK)
                continue
            }
            val label = "${k + 1}/${ops.size}"
            val out = engine.undo(op, { p -> progress(label, p) }, deleteCopies = true)
            failed += out.failed
        }
        val state = if (failed.isEmpty()) RunState.ROLLED_BACK else RunState.FAILED
        log.finish(runId, state)
        return RunReport(runId, state, 0, emptyList(), failed, null)
    }

    /** Leaves what an interrupted run did, and forgets it. */
    fun keep(runId: Long) {
        for (id in log.ops(runId)) {
            val op = journal.op(id) ?: continue
            if (op.state == OpState.INTERRUPTED || op.state == OpState.RUNNING) journal.finish(id, OpState.CANCELED)
        }
        log.finish(runId, RunState.KEPT)
    }
}
