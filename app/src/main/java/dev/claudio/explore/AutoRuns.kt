package dev.claudio.explore

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Environment
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dev.claudio.explore.data.MacroEntity
import dev.claudio.explore.domain.Format
import dev.claudio.explore.domain.VolumeKind
import dev.claudio.explore.macro.Answers
import dev.claudio.explore.macro.MPath
import dev.claudio.explore.macro.Parser
import dev.claudio.explore.macro.Plan
import dev.claudio.explore.macro.Planner
import dev.claudio.explore.macro.Side
import dev.claudio.explore.macro.Taken
import dev.claudio.explore.macro.Trigger
import dev.claudio.explore.macro.TriggerCheck
import dev.claudio.explore.macro.TriggerMemory
import dev.claudio.explore.macro.Triggers
import dev.claudio.explore.ops.OpState
import dev.claudio.explore.ops.Operations
import java.io.File
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** What a visible Explore offers automatic runs: its review panel and its questions. */
interface MacroUi {
    /** Plans [m] and shows the review, as if its play button had been pressed. */
    fun review(m: MacroEntity)

    /** A question that came up mid-run; null stops the run (everything is put back). */
    suspend fun ask(name: String, plan: Plan): Answers?
}

/**
 * Macros that run on their own ([Trigger]). Checked by [TriggerWorker] about every 15 minutes
 * and when Explore opens. An automatic run never answers a question by itself: when the plan
 * has one, nothing moves and a notification (or, with Explore on screen, the review) asks.
 * Runs wait while another operation runs or a macro is open in the editor.
 */
class AutoRuns(private val c: Container) {
    private val app = c.app
    private val prefs = app.getSharedPreferences("triggers", Context.MODE_PRIVATE)
    private val mutex = Mutex()

    val memory = object : TriggerMemory {
        override fun get(key: String) = prefs.getLong(key, 0L)
        override fun set(key: String, value: Long) { prefs.edit().putLong(key, value).apply() }
    }

    @Volatile var ui: MacroUi? = null
    @Volatile var foreground = false

    /** The periodic check exists only while some macro needs it. */
    fun schedule() {
        c.scope.launch(Dispatchers.IO) {
            val need = c.db.macros().triggered().any { m -> Triggers.decode(m.triggers).any { it != Trigger.Open } }
            val wm = WorkManager.getInstance(app)
            if (need) {
                wm.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP, PeriodicWorkRequestBuilder<TriggerWorker>(15, TimeUnit.MINUTES).build())
            } else {
                wm.cancelUniqueWork(WORK)
            }
        }
    }

    /** A macro's triggers were saved: new daily times already past today wait for tomorrow. */
    fun armed(macroId: Long, before: List<Trigger>, after: List<Trigger>) {
        val check = TriggerCheck(System.currentTimeMillis(), ZoneId.systemDefault(), false, { null }, memory)
        after.filter { it !in before }.forEach { check.armed(macroId, it) }
        schedule()
    }

    /** A run of [macroId] is being put back: its triggers don't fire again for the same reason. */
    suspend fun putBack(macroId: Long) = mutex.withLock {
        val m = withContext(Dispatchers.IO) { c.db.macros().get(macroId) } ?: return@withLock
        val check = TriggerCheck(System.currentTimeMillis(), ZoneId.systemDefault(), false, { null }, memory)
        Triggers.decode(m.triggers).forEach { check.putBack(macroId, it) }
    }

    /** Looks at every triggered macro, and runs the due ones one after another. */
    suspend fun check(opened: Boolean) = mutex.withLock {
        if (!Environment.isExternalStorageManager()) return@withLock
        c.recovered.await()
        // A run the app was killed in waits for put back / keep: nothing new piles on it.
        if (withContext(Dispatchers.IO) { c.runLog.unfinished() }.isNotEmpty()) return@withLock
        val macros = withContext(Dispatchers.IO) { c.db.macros().triggered() }
        if (macros.isEmpty()) return@withLock
        // Busy: look at nothing (a put back in progress empties folders for a moment); what's due stays due.
        if (c.editingMacro || c.operations.busy) return@withLock
        val check = TriggerCheck(System.currentTimeMillis(), ZoneId.systemDefault(), Taken.charging(app), ::files, memory)
        check.observe()
        for (m in macros) {
            val due = Triggers.decode(m.triggers).filter { withContext(Dispatchers.IO) { check.due(m.id, it, opened) } }
            if (due.isEmpty()) continue
            // Busy: leave them due, the next check tries again.
            if (c.editingMacro || c.operations.busy) return@withLock
            due.forEach { check.fired(m.id, it) }
            fire(m, Triggers.describe(due.first()))
        }
    }

    /** Files directly inside [p] (both sides added up), or null if it isn't there. */
    private fun files(p: MPath): Int? {
        val kinds = when (p.side) {
            Side.INTERNAL -> setOf(VolumeKind.INTERNAL)
            Side.SD -> setOf(VolumeKind.SD)
            Side.USB -> setOf(VolumeKind.USB)
            Side.BOTH -> setOf(VolumeKind.INTERNAL, VolumeKind.SD)
        }
        val dirs = c.volumes.value.filter { it.kind in kinds }.map { File(it.abs(p.rel)) }.filter { it.isDirectory }
        if (dirs.isEmpty()) return null
        return dirs.sumOf { d -> d.listFiles()?.count { it.isFile && !it.name.startsWith(".") } ?: 0 }
    }

    private suspend fun fire(m: MacroEntity, why: String) {
        val script = runCatching { Parser.parse(m.script) }.getOrElse {
            notify(m, "wanted to run $why, but its script has an error: open it to fix it", review = false)
            return
        }
        val plan = withContext(Dispatchers.IO) { runCatching { Planner(c.macroEnv).planAll(script) }.getOrNull() } ?: return
        // Nothing to do is the usual case for a check: stay quiet.
        if (plan.steps == 0 && plan.blocked.isEmpty()) return
        if (plan.questions || plan.noSpace.isNotEmpty() || plan.blocked.isNotEmpty()) {
            val shown = ui?.takeIf { foreground }
            if (shown != null) withContext(Dispatchers.Main) { shown.review(m) }
            else notify(m, "wanted to run $why, but it needs an answer first. Nothing moved: tap to see it.", review = true)
            return
        }
        var needed = false
        val done = CompletableDeferred<Operations.Result>()
        val started = c.operations.submitMacro(m.id, m.name, onDone = { done.complete(it) }) { status, cancelled ->
            val r = c.macros.run(m.id, m.name, script, Answers(), { p ->
                val shown = ui?.takeIf { foreground }
                if (shown != null) withContext(Dispatchers.Main) { shown.ask(m.name, p) } else { needed = true; null }
            }, status, cancelled)
            r.toOutcome() to r.message
        }
        if (!started) return
        val result = done.await()
        if (foreground) return // the app shows how it went
        val o = result.outcome
        when {
            needed -> notify(m, "ran $why, but something changed and it needs an answer. Everything was put back: tap to see it.", review = true)
            o.state == OpState.DONE && o.done == 0 && o.failed.isEmpty() -> Unit
            o.state == OpState.DONE -> notify(m, "ran $why · ${Format.count(o.done, "item")} done" + if (o.skipped.isNotEmpty()) " · ${o.skipped.size} skipped" else "", putBack = -o.opId)
            else -> notify(m, "ran $why · ${result.message ?: "stopped"}", review = false)
        }
    }

    private fun notify(m: MacroEntity, text: String, review: Boolean = false, putBack: Long? = null) {
        val nm = app.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Macros that run on their own", NotificationManager.IMPORTANCE_DEFAULT))
        val id = NOTE_BASE + m.id.toInt()
        val open = Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra(EXTRA_NOTE, id)
        if (review) open.putExtra(EXTRA_REVIEW, m.id)
        val b = NotificationCompat.Builder(app, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_explore)
            .setContentTitle(m.name)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setContentIntent(PendingIntent.getActivity(app, m.id.toInt(), open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        if (putBack != null) {
            val back = Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra(EXTRA_PUT_BACK, putBack).putExtra(EXTRA_NOTE, id)
            b.addAction(0, "put back", PendingIntent.getActivity(app, 100_000 + m.id.toInt(), back, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        }
        runCatching { nm.notify(id, b.build()) }
    }

    companion object {
        const val WORK = "macro-triggers"
        const val CHANNEL = "macros"
        const val EXTRA_REVIEW = "dev.claudio.explore.REVIEW_MACRO"
        const val EXTRA_PUT_BACK = "dev.claudio.explore.PUT_BACK_RUN"
        /** The notification to take away once its action was used. */
        const val EXTRA_NOTE = "dev.claudio.explore.NOTE"
        private const val NOTE_BASE = 1000
    }
}

/** The periodic check for triggered macros. */
class TriggerWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        runCatching { (applicationContext as ExploreApp).container.autoRuns.check(opened = false) }
        return Result.success()
    }
}
