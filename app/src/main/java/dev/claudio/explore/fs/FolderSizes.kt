package dev.claudio.explore.fs

import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.experimental.and
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * How much each folder holds, everything inside it counted. Walking a folder goes through
 * the [NameIndex], so a folder that hasn't changed since it was last listed costs one stat,
 * not one per file: measuring the phone's top folders again takes a fraction of a second.
 * Totals are kept in memory; after [FRESH_MS], or once an operation changed something, a
 * total still shows while it's measured again.
 */
class FolderSizes(private val index: NameIndex, private val scope: CoroutineScope) {
    data class Total(val bytes: Long, val files: Int, val folders: Int)

    private class Kept(val total: Total, val at: Long)

    private val kept = ConcurrentHashMap<String, Kept>()
    private val running = ConcurrentHashMap<String, CompletableDeferred<Total?>>()
    @Volatile private var staleBefore = 0L

    private val _generation = MutableStateFlow(0)
    /** Bumped by [staleAll]: shown folders measure themselves again. */
    val generation = _generation.asStateFlow()

    private val _updates = MutableStateFlow(0)
    /** Bumped every time a total arrives, so screens can redraw. */
    val updates = _updates.asStateFlow()

    fun cached(path: String): Total? = kept[path]?.total

    private fun fresh(path: String): Boolean {
        val k = kept[path] ?: return false
        return k.at > staleBefore && System.currentTimeMillis() - k.at < FRESH_MS
    }

    /** Something changed: every total is measured again the next time it's shown. */
    fun staleAll() {
        staleBefore = System.currentTimeMillis()
        _generation.value++
    }

    /** The total of folder [path]: the kept one while fresh, otherwise measured (one walk at a time per folder). */
    suspend fun measure(path: String): Total? {
        if (fresh(path)) return cached(path)
        val mine = CompletableDeferred<Total?>()
        val other = running.putIfAbsent(path, mine)
        if (other != null) return other.await()
        return try {
            val t = withContext(Dispatchers.IO) { walk(File(path)) }
            if (t != null) {
                kept[path] = Kept(t, System.currentTimeMillis())
                _updates.value++
                saveSoon()
            }
            mine.complete(t)
            t
        } catch (e: Throwable) {
            mine.complete(null)
            throw e
        } finally {
            running.remove(path)
        }
    }

    private suspend fun walk(root: File): Total? = coroutineScope {
        index.load()
        var level = listOf(root)
        var bytes = 0L
        var files = 0
        var folders = 0
        var first = true
        while (level.isNotEmpty()) {
            ensureActive()
            val listed = level.map { dir -> async(walkers) { dir to index.listing(dir) } }.awaitAll()
            if (first && listed.single().second == null) return@coroutineScope null
            first = false
            val next = ArrayList<File>()
            for ((dir, d) in listed) {
                if (d == null) continue
                for (i in d.names.indices) {
                    val flags = d.flags[i]
                    when {
                        flags and NameIndex.LINK != 0.toByte() -> Unit
                        flags and NameIndex.DIR != 0.toByte() -> { folders++; next += File(dir, d.names[i]) }
                        else -> { files++; bytes += d.sizes[i] }
                    }
                }
            }
            level = next
        }
        Total(bytes, files, folders)
    }

    @Volatile private var saving = false

    private fun saveSoon() {
        if (saving) return
        saving = true
        scope.launch(Dispatchers.IO) {
            delay(5_000)
            saving = false
            index.save()
        }
    }

    companion object {
        private const val FRESH_MS = 60_000L

        /** Folders listed at once, shared by every walk: FUSE answers several requests in parallel. */
        @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
        private val walkers = Dispatchers.IO.limitedParallelism(8)
    }
}
