package dev.claudio.explore.ops

import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Runs engine operations one at a time, off the main thread, inside a foreground service so
 * a long move survives the app going to the background.
 */
class Operations(private val context: Context, val engine: Engine, private val scope: CoroutineScope) {
    /** [macroId] is set while a macro runs: the whole macro is one operation. */
    data class Running(val label: String, val progress: Progress?, val macroId: Long? = null, val cancellable: Boolean = true)
    data class Result(val label: String, val outcome: Outcome, val message: String? = null)

    private val _running = MutableStateFlow<Running?>(null)
    val running: StateFlow<Running?> = _running.asStateFlow()

    private val _results = MutableSharedFlow<Result>(extraBufferCapacity = 8)
    val results: SharedFlow<Result> = _results.asSharedFlow()

    private val mutex = Mutex()
    @Volatile private var cancelRequested = false

    /** Why nothing was started (a macro holds the files), for the UI to say so. */
    private val _refused = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val refused: SharedFlow<String> = _refused.asSharedFlow()

    @Volatile private var macroRunning = false

    /** True while anything runs or waits to run. */
    val busy get() = mutex.isLocked || _running.value != null

    /**
     * Queues [work]. Refused (returns false) while a macro runs: a manual change in the middle
     * of a macro could tangle with putting it back.
     */
    fun submit(label: String, work: Engine.(progress: (Progress) -> Unit, cancelled: () -> Boolean) -> Outcome): Boolean {
        if (macroRunning) {
            _refused.tryEmit("a macro is running: wait for it, or stop it")
            return false
        }
        scope.launch(Dispatchers.IO) {
            mutex.withLock {
                cancelRequested = false
                _running.value = Running(label, null)
                startService()
                var last = 0L
                val outcome = engine.work(
                    { p ->
                        val now = System.nanoTime()
                        if (now - last > 80_000_000 || p.itemsDone == p.itemsTotal) {
                            last = now
                            _running.value = Running(label, p)
                        }
                    },
                    { cancelRequested },
                )
                _running.value = null
                _results.emit(Result(label, outcome))
            }
        }
        return true
    }

    /**
     * Runs a macro as one operation. Refused if anything else runs. [work] reports a status
     * line and the current engine progress, and may suspend to ask the user something.
     */
    fun submitMacro(
        macroId: Long,
        label: String,
        /** Told how it ended (automatic runs wait for it). */
        onDone: ((Result) -> Unit)? = null,
        work: suspend (status: (String, Progress?) -> Unit, cancelled: () -> Boolean) -> Pair<Outcome, String?>,
    ): Boolean {
        if (busy || macroRunning) {
            _refused.tryEmit("wait for the running operation to finish")
            return false
        }
        macroRunning = true
        scope.launch(Dispatchers.IO) {
            mutex.withLock {
                cancelRequested = false
                _running.value = Running(label, null, macroId)
                startService()
                var last = 0L
                val (outcome, message) = try {
                    work(
                        { status, p ->
                            val now = System.nanoTime()
                            if (p == null || now - last > 80_000_000 || p.itemsDone == p.itemsTotal) {
                                last = now
                                // Putting back can't be stopped halfway: it would leave things half back.
                                _running.value = Running("$label · $status", p, macroId, cancellable = !status.startsWith("putting back"))
                            }
                        },
                        { cancelRequested },
                    )
                } finally {
                    macroRunning = false
                    _running.value = null
                }
                val result = Result(label, outcome, message)
                _results.emit(result)
                onDone?.invoke(result)
            }
        }
        return true
    }

    /**
     * The foreground service keeps a long run alive. Android refuses to start one from the
     * background (an automatic run while Explore is closed): the run goes on without it, inside
     * the background check's time.
     */
    private fun startService() {
        runCatching { context.startForegroundService(Intent(context, OpService::class.java)) }
    }

    fun cancel() {
        cancelRequested = true
    }
}
