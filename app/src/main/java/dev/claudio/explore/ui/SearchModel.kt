package dev.claudio.explore.ui

import androidx.lifecycle.viewModelScope
import dev.claudio.explore.domain.Copy
import dev.claudio.explore.domain.Item
import dev.claudio.explore.domain.Protection
import dev.claudio.explore.domain.Volume
import dev.claudio.explore.fs.ContentSearch
import dev.claudio.explore.fs.Lister
import kotlinx.coroutines.isActive
import dev.claudio.explore.fs.NameIndex
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlin.experimental.and
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Search: the open folder is filtered at once (in the UI); this walks every subfolder on all
 * sides of the open folder, hidden ones too, and streams matching files and folders.
 */
class SearchModel(private val vm: ExploreViewModel) {
    private val _query = MutableStateFlow("")
    val query = _query.asStateFlow()

    private val _results = MutableStateFlow<List<Item>>(emptyList())
    /** Matches below the open folder (its direct children are filtered in place). */
    val results = _results.asStateFlow()

    private val _folders = MutableStateFlow(0)
    /** Folders walked so far. */
    val folders = _folders.asStateFlow()

    private val _walking = MutableStateFlow(false)
    val walking = _walking.asStateFlow()

    private val _inside = MutableStateFlow<List<Item>>(emptyList())
    /** Files whose text holds the query (read after the names are done). */
    val inside = _inside.asStateFlow()

    /** The excerpt around the match, per item key in [inside]. */
    @Volatile var excerpts: Map<String, String> = emptyMap()
        private set

    private val _reading = MutableStateFlow<Pair<Int, Int>?>(null)
    /** Files read inside so far, out of how many: null when not reading. */
    val reading = _reading.asStateFlow()

    val active get() = _query.value.isNotBlank()

    private var job: Job? = null
    private val listedFresh = java.util.concurrent.atomic.AtomicInteger()

    fun set(q: String) {
        _query.value = q
        job?.cancel()
        _results.value = emptyList()
        _inside.value = emptyList()
        excerpts = emptyMap()
        _reading.value = null
        _folders.value = 0
        _walking.value = false
        val needle = q.trim().lowercase()
        if (needle.isEmpty()) return
        val listing = vm.listing.value ?: return
        val roots = listing.sidesHere.map { it to File(it.abs(listing.place.rel)) }
        job = vm.viewModelScope.launch {
            delay(250) // wait for the user to stop typing
            _walking.value = true
            val candidates = withContext(Dispatchers.IO) { walk(roots, needle) }
            _walking.value = false
            if (needle.length >= 3) withContext(Dispatchers.IO) { readInside(candidates, needle) }
        }
    }

    fun clear() = set("")

    /** A file whose contents can be searched. */
    private class Candidate(val v: Volume, val path: String, val name: String, val size: Long, val modified: Long, val kind: ContentSearch.Kind)

    /**
     * Second pass: the text inside files, nearest folders first, the cheap kinds first. Files
     * that already matched by name aren't repeated.
     */
    private suspend fun readInside(all: List<Candidate>, needle: String) = coroutineScope {
        val list = all.sortedBy { it.kind.ordinal }
        if (list.isEmpty()) return@coroutineScope
        val found = ArrayList<Item>()
        val notes = HashMap<String, String>()
        var done = 0
        var lastEmit = 0L
        val started = System.nanoTime()
        _reading.value = 0 to list.size
        try {
            for (c in list) {
                ensureActive()
                val hit = ContentSearch.find(File(c.path), c.kind, needle) { !isActive }
                done++
                if (hit != null) {
                    val item = Item(c.name, false, listOf(Copy(c.v, c.path, c.size, c.modified, null)))
                    found += item
                    notes[item.key] = hit
                }
                val now = System.nanoTime()
                if (now - lastEmit > 150_000_000 || done == list.size) {
                    lastEmit = now
                    excerpts = HashMap(notes)
                    _inside.value = found.toList()
                    _reading.value = done to list.size
                }
            }
            android.util.Log.i("ExploreTiming", "search inside: ${list.size} files, ${found.size} found, ${(System.nanoTime() - started) / 1_000_000} ms")
        } finally {
            _reading.value = null
        }
    }

    private suspend fun walk(roots: List<Pair<Volume, File>>, needle: String): List<Candidate> = coroutineScope {
        val index = vm.c.names
        index.load()
        listedFresh.set(0)
        val found = ArrayList<Item>()
        val candidates = ArrayList<Candidate>()
        fun consider(v: Volume, dir: File, d: NameIndex.Dir) {
            for (i in d.names.indices) {
                if (d.flags[i] != 0.toByte()) continue
                val name = d.names[i]
                if (name.lowercase().contains(needle)) continue
                val kind = ContentSearch.kindOf(name, d.sizes[i]) ?: continue
                candidates += Candidate(v, File(dir, name).path, name, d.sizes[i], d.times[i], kind)
            }
        }
        // The open folder's own files are read too (its names are matched on screen).
        for ((v, root) in roots) listing(index, root)?.let { consider(v, root, it) }
        var walked = 0
        val started = System.nanoTime()
        var lastEmit = started
        try {
            // Breadth-first, a whole level at a time in parallel, so near matches show up first.
            var level = roots.flatMap { (v, root) -> subfolders(v, root, listing(index, root)) }
            while (level.isNotEmpty()) {
                ensureActive()
                val listed = level.map { (v, dir) -> async(walkers) { Triple(v, dir, listing(index, dir)) } }.awaitAll()
                val next = ArrayList<Pair<Volume, File>>()
                for ((v, dir, d) in listed) {
                    if (d == null) continue
                    walked++
                    for (i in d.names.indices) {
                        val name = d.names[i]
                        if (name.lowercase().contains(needle)) {
                            val isDir = d.flags[i] and NameIndex.DIR != 0.toByte()
                            val isLink = d.flags[i] and NameIndex.LINK != 0.toByte()
                            found += Item(name, isDir, listOf(Copy(v, File(dir, name).path, d.sizes[i], d.times[i], null, isLink)))
                        }
                    }
                    next += subfolders(v, dir, d)
                    consider(v, dir, d)
                }
                level = next
                val now = System.nanoTime()
                if (now - lastEmit > 150_000_000) {
                    lastEmit = now
                    _results.value = found.toList()
                    _folders.value = walked
                }
            }
            _results.value = found.toList()
            _folders.value = walked
            android.util.Log.i("ExploreTiming", "search: $walked folders, ${listedFresh.get()} listed, ${(System.nanoTime() - started) / 1_000_000} ms")
        } finally {
            index.save()
        }
        candidates
    }

    /** The folders inside [dir] worth walking: not links, not the trash or the vault. */
    private fun subfolders(v: Volume, dir: File, d: NameIndex.Dir?): List<Pair<Volume, File>> {
        if (d == null) return emptyList()
        val out = ArrayList<Pair<Volume, File>>()
        for (i in d.names.indices) {
            if (d.flags[i] != NameIndex.DIR) continue
            val f = File(dir, d.names[i])
            val rel = v.relOf(f.path) ?: continue
            if (rel.equals(Protection.TRASH_DIR, true) || rel.equals(Protection.VAULT_DIR, true)) continue
            out += v to f
        }
        return out
    }

    private fun listing(index: NameIndex, dir: File): NameIndex.Dir? = index.listing(dir) { listedFresh.incrementAndGet() }

    private companion object {
        /** Folders listed at once: FUSE answers several requests in parallel. */
        @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
        val walkers = Dispatchers.IO.limitedParallelism(8)
    }
}
