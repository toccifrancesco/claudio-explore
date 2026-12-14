package dev.claudio.explore

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.MediaScannerConnection
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dev.claudio.explore.data.ExploreDb
import dev.claudio.explore.data.ExploreSettings
import dev.claudio.explore.data.PinEntity
import dev.claudio.explore.data.RoomJournal
import dev.claudio.explore.data.RoomTrashIndex
import dev.claudio.explore.data.SettingsRepository
import dev.claudio.explore.fs.VolumeScanner
import dev.claudio.explore.ops.Engine
import dev.claudio.explore.ops.Env
import dev.claudio.explore.ops.Operations
import dev.claudio.explore.ops.Volumes
import dev.claudio.explore.domain.Protection
import dev.claudio.explore.domain.VolumeKind
import dev.claudio.explore.ui.Thumbnails
import dev.claudio.explore.vault.Vault
import dev.claudio.explore.vault.VaultStore
import java.io.File
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class ExploreApp : Application() {
    lateinit var container: Container
        private set

    override fun onCreate() {
        super.onCreate()
        container = Container(this)
        container.start()
    }
}

class Container(val app: Application) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val db = ExploreDb.create(app)
    val settingsRepo = SettingsRepository(app)
    val settings: StateFlow<ExploreSettings> =
        settingsRepo.settings.stateIn(scope, SharingStarted.Eagerly, ExploreSettings())

    private val scanner = VolumeScanner(app)
    private val _volumes = MutableStateFlow(scanner.scan())
    /** Mounted volumes; updated when a drive comes or goes. */
    val volumes = _volumes.asStateFlow()
    private val volumeHolder = Volumes(_volumes.value)

    val journal = RoomJournal(db)
    /** The engine's journal, watched so a macro run knows which operations are its own. */
    val watched = dev.claudio.explore.macro.WatchedJournal(journal)
    val env = Env(
        volumes = volumeHolder,
        journal = watched,
        trashIndex = RoomTrashIndex(db),
        protection = { settings.value.protection },
        verifyCopies = { settings.value.verifyCopies },
        onChanged = ::scan,
        parallelCopies = 4,
    )
    val engine = Engine(env)

    val runLog = dev.claudio.explore.data.RoomRunLog(db)
    val macroEnv = dev.claudio.explore.macro.MacroEnv(
        volumes = volumeHolder,
        protection = { settings.value.protection },
        freeBytes = { File(it.root).usableSpace },
        taken = dev.claudio.explore.macro.Taken::of,
        charging = { dev.claudio.explore.macro.Taken.charging(app) },
        battery = { dev.claudio.explore.macro.Taken.battery(app) },
    )
    val macros = dev.claudio.explore.macro.MacroRunner(engine, watched, macroEnv, runLog)
    /** A macro is open in the editor: automatic runs wait. */
    @Volatile var editingMacro = false
    val autoRuns = AutoRuns(this)
    /** When Explore went to the background; -1 before it was first shown. */
    @Volatile private var awaySince = -1L

    /** Done once operations the app was killed in are safe again and marked interrupted. */
    val recovered = CompletableDeferred<Unit>()
    val operations = Operations(app, engine, scope)
    val thumbnails = Thumbnails(app) { settings.value.thumbCacheMb }
    val names = dev.claudio.explore.fs.NameIndex(File(app.noBackupFilesDir, "names.bin"))
    val sizes = dev.claudio.explore.fs.FolderSizes(names, scope)

    /** The vault: a hidden folder on internal storage, encrypted. */
    val vaultStore = VaultStore(File(_volumes.value.first { it.kind == VolumeKind.INTERNAL }.root, Protection.VAULT_DIR))
    val vault = Vault(vaultStore, engine, env)
    private val _vaultOpen = MutableStateFlow(false)
    val vaultOpen = _vaultOpen.asStateFlow()
    private var lockJob: Job? = null
    /** Until when the vault stays open in the background, so another app can open a file. */
    @Volatile private var graceUntil = 0L

    suspend fun createVault(password: CharArray) = withContext(Dispatchers.Default) {
        vaultStore.create(password)
        password.fill(' ')
        _vaultOpen.value = true
    }

    /** Throws [dev.claudio.explore.vault.WrongPassword]. */
    suspend fun unlockVault(password: CharArray) = withContext(Dispatchers.Default) {
        try {
            vaultStore.unlock(password)
        } finally {
            password.fill(' ')
        }
        withContext(Dispatchers.IO) { vaultStore.cleanup() }
        _vaultOpen.value = true
    }

    fun lockVault() {
        lockJob?.cancel()
        vaultStore.lock()
        _vaultOpen.value = false
        thumbnails.forgetVault()
    }

    /** About to hand a vault file to another app: keep the vault open a little while. */
    fun vaultGrace(ms: Long = 30_000) { graceUntil = System.currentTimeMillis() + ms }

    /** The app went to the background: lock the vault (after the grace period, if any). */
    fun onBackground() {
        autoRuns.foreground = false
        awaySince = System.currentTimeMillis()
        if (!_vaultOpen.value) return
        val wait = graceUntil - System.currentTimeMillis()
        if (wait <= 0) return lockVault()
        lockJob?.cancel()
        lockJob = scope.launch { delay(wait); lockVault() }
    }

    fun onForeground() {
        lockJob?.cancel()
        lockJob = null
        autoRuns.foreground = true
        // "When Explore opens": started, or back after 10 minutes away (not every glance back).
        val away = awaySince
        if (away < 0 || System.currentTimeMillis() - away >= OPEN_AFTER_MS) scope.launch { runCatching { autoRuns.check(opened = true) } }
    }

    private companion object {
        const val OPEN_AFTER_MS = 10 * 60_000L
    }

    fun start() {
        scope.launch(Dispatchers.IO) {
            // Make operations the app was killed in safe again; the UI offers resume / roll back.
            try {
                journal.unfinished().forEach { runCatching { engine.recover(it) } }
            } finally {
                recovered.complete(Unit)
            }
            runCatching { env.trash.purge() }
            runCatching {
                val month = System.currentTimeMillis() - 30L * 24 * 60 * 60 * 1000
                db.ops().pruneSteps(month)
                db.ops().pruneOps(month)
                db.macros().pruneRunOps(month)
                db.macros().pruneRuns(month)
            }
            seedPins()
        }
        WorkManager.getInstance(app).enqueueUniquePeriodicWork(
            "trash-purge",
            ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<PurgeWorker>(1, TimeUnit.DAYS).build(),
        )
        autoRuns.schedule()
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_MEDIA_MOUNTED)
            addAction(Intent.ACTION_MEDIA_UNMOUNTED)
            addAction(Intent.ACTION_MEDIA_REMOVED)
            addAction(Intent.ACTION_MEDIA_EJECT)
            addAction(Intent.ACTION_MEDIA_BAD_REMOVAL)
            addDataScheme("file")
        }
        app.registerReceiver(
            object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) = rescanVolumes()
            },
            filter,
            Context.RECEIVER_NOT_EXPORTED,
        )
    }

    fun rescanVolumes() {
        val now = scanner.scan()
        volumeHolder.all = now
        _volumes.value = now
    }

    /** First launch: pin Pictures, Documents and Download. */
    private suspend fun seedPins() {
        val s = settingsRepo.settings.first()
        if (s.pinsSeeded) return
        if (db.pins().all().isEmpty()) {
            listOf("Pictures", "Documents", "Download").forEachIndexed { i, rel -> db.pins().insert(PinEntity("merged", rel, i)) }
        }
        settingsRepo.setPinsSeeded()
    }

    /** Tells the media scanner about changed paths, so galleries and players stay right. */
    private fun scan(paths: List<String>) {
        if (paths.isEmpty()) return
        sizes.staleAll()
        MediaScannerConnection.scanFile(app, paths.take(2000).toTypedArray(), null, null)
    }
}

/** Deletes trashed items older than 30 days, once a day. */
class PurgeWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as ExploreApp
        runCatching { app.container.env.trash.purge() }
        return Result.success()
    }
}
