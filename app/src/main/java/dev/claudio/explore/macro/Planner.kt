package dev.claudio.explore.macro

import dev.claudio.explore.domain.Names
import dev.claudio.explore.domain.Protection
import dev.claudio.explore.domain.ProtectionMode
import dev.claudio.explore.domain.Rel
import dev.claudio.explore.domain.Volume
import dev.claudio.explore.domain.VolumeKind
import dev.claudio.explore.ops.Choice
import dev.claudio.explore.ops.Clash
import dev.claudio.explore.ops.Entry
import dev.claudio.explore.ops.Issue
import dev.claudio.explore.ops.Mode
import dev.claudio.explore.ops.Tree
import dev.claudio.explore.ops.Volumes
import java.io.File
import java.time.Instant
import java.time.ZoneId

/** What the planner needs from the phone besides the files. */
class MacroEnv(
    val volumes: Volumes,
    val protection: () -> ProtectionMode,
    val freeBytes: (Volume) -> Long,
    /** EXIF date taken of a photo or video, or null. */
    val taken: (String) -> Long? = { null },
    val charging: () -> Boolean = { false },
    val battery: () -> Int = { 100 },
    val clock: () -> Long = System::currentTimeMillis,
    val zone: ZoneId = ZoneId.systemDefault(),
)

/** One concrete thing a phase will do, with real paths, in order. */
sealed interface PlanStep {
    val line: Int
    val label: String

    data class Transfer(override val line: Int, val mode: Mode, val entries: List<Entry>, override val label: String) : PlanStep
    data class Trash(override val line: Int, val paths: List<String>, override val label: String) : PlanStep
    data class Rename(override val line: Int, val path: String, val newName: String, override val label: String) : PlanStep
    data class Mkdir(override val line: Int, val dir: String, val name: String, override val label: String) : PlanStep
}

/** A name already taken: [key] identifies the answer; renames offer keep both / skip only. */
data class MacroClash(val key: String, val clash: Clash, val rename: Boolean) {
    val options: List<Choice> get() = if (rename) listOf(Choice.KEEP_BOTH, Choice.SKIP) else clash.options
}

/** The user's answers to a plan's questions. */
data class Answers(val choices: Map<String, Choice> = emptyMap(), val confirmed: Set<String> = emptySet()) {
    operator fun plus(o: Answers) = Answers(choices + o.choices, confirmed + o.confirmed)
}

data class PlannedPhase(val name: String, val steps: List<PlanStep>)

/** Everything a macro (or one phase of it) will do, and what must be asked first. */
data class Plan(
    val phases: List<PlannedPhase>,
    val clashes: List<MacroClash>,
    /** Protected items that go only if the user confirms (protection mode WARN). */
    val warnings: List<Issue>,
    /** Items that won't be touched (protected, inside themselves, a file in the way…). */
    val blocked: List<Issue>,
    val noSpace: List<Issue>,
    /** A `stop` was reached, with its message. */
    val stopped: String?,
    /** Paths the phase leaves behind as its results, for `$prev`. */
    val results: List<String>,
) {
    val steps get() = phases.sumOf { it.steps.size }
    val questions get() = clashes.isNotEmpty() || warnings.isNotEmpty()

    /** The questions [answers] doesn't cover yet. */
    fun unanswered(answers: Answers) = copy(
        clashes = clashes.filter { it.key !in answers.choices },
        warnings = warnings.filter { it.path !in answers.confirmed },
    )
}

/**
 * Runs a script against a virtual copy of the folders: nothing on disk changes. Every
 * action is applied to the copy, so later lines (and loops and conditions) see what earlier
 * ones did. What comes out is the list of concrete steps and every question to ask: the
 * same clashes and protection checks a manual operation would raise.
 */
class Planner(private val env: MacroEnv, private val answers: Answers = Answers()) {
    companion object {
        const val MAX_WHILE = 1_000
        const val MAX_STATEMENTS = 100_000
        const val MAX_FILES = 100_000
        private const val MARGIN_BYTES = 200L * 1000 * 1000
    }

    private val fs = Vfs(env)
    private val steps = ArrayList<PlanStep>()
    private val clashes = LinkedHashMap<String, MacroClash>()
    private val warnings = LinkedHashMap<String, Issue>()
    private val blocked = ArrayList<Issue>()
    private val needBytes = HashMap<Volume, Long>()
    private var statements = 0
    private var touched = 0
    private var stopped: String? = null
    private var vars = HashMap<String, List<VNode>>()
    private var last: List<VNode> = emptyList()
    private var phaseResults = LinkedHashSet<VNode>()
    private val now = env.clock()

    private class StopSignal : Exception()

    /** Plans the whole macro (for the preview, and to ask every question up front). */
    fun planAll(script: Script): Plan {
        val phases = ArrayList<PlannedPhase>()
        var prev: List<VNode> = emptyList()
        for (p in script.phases) {
            val done = phase(p, prev)
            phases += done.first
            prev = done.second
            if (stopped != null) break
        }
        return plan(phases, prev)
    }

    /** Plans phase [index] alone, on the disk as it is now; [prev] are the last phase's results. */
    fun planPhase(script: Script, index: Int, prev: List<String>): Plan {
        val (phase, results) = phase(script.phases[index], prev.mapNotNull { fs.lookup(it) })
        return plan(listOf(phase), results)
    }

    private fun plan(phases: List<PlannedPhase>, results: List<VNode>): Plan {
        val noSpace = needBytes.mapNotNull { (vol, need) ->
            val free = env.freeBytes(vol)
            if (need > 0 && need + MARGIN_BYTES + need / 100 > free) {
                Issue(vol.label, "needs ${dev.claudio.explore.domain.Format.size(need)}; ${dev.claudio.explore.domain.Format.size((free - MARGIN_BYTES).coerceAtLeast(0))} usable (200 MB stay free)")
            } else null
        }
        return Plan(phases, clashes.values.toList(), warnings.values.toList(), blocked, noSpace, stopped, results.filter { !it.gone }.map(fs::path))
    }

    private fun phase(p: Phase, prev: List<VNode>): Pair<PlannedPhase, List<VNode>> {
        val start = steps.size
        vars = HashMap()
        vars["prev"] = prev
        last = emptyList()
        phaseResults = LinkedHashSet()
        try {
            block(p.body)
        } catch (_: StopSignal) {
        }
        return PlannedPhase(p.name, steps.subList(start, steps.size).toList()) to phaseResults.filter { !it.gone }
    }

    private fun block(body: List<Stmt>) = body.forEach(::stmt)

    private fun stmt(s: Stmt) {
        if (++statements > MAX_STATEMENTS) throw ScriptError(s.line, "the macro ran more than $MAX_STATEMENTS lines: is a loop endless?")
        when (s) {
            is Stmt.Action -> action(s)
            is Stmt.Let -> vars[s.name] = files(s.set, s.line)
            is Stmt.For -> {
                for (n in files(s.set, s.line)) {
                    if (n.gone) continue
                    vars[s.name] = listOf(n)
                    block(s.body)
                }
            }
            is Stmt.While -> {
                var n = 0
                while (cond(s.cond, s.line)) {
                    if (++n > MAX_WHILE) throw ScriptError(s.line, "this while ran $MAX_WHILE times: it stops there so it can't loop forever")
                    block(s.body)
                }
            }
            is Stmt.If -> block(if (cond(s.cond, s.line)) s.then else s.otherwise)
            is Stmt.Stop -> {
                stopped = s.message ?: "stopped at line ${s.line}"
                throw StopSignal()
            }
        }
    }

    // ------------------------------------------------------------ file sets

    private fun files(set: FileSet, line: Int): List<VNode> {
        val out = LinkedHashSet<VNode>()
        for (src in set.sources) {
            when (src) {
                is Source.Path -> out += fs.glob(src.path, line)
                is Source.Var -> out += variable(src.name, line)
            }
        }
        val ex = excluded(set, line)
        var list = out.filter { !it.gone && !isOut(it, ex) }
        for (f in set.filters) {
            list = when (f) {
                is Filter.Take -> sorted(list, f.key, f.descending).take(f.n)
                is Filter.Sort -> sorted(list, f.key, f.descending)
                else -> list.filter { matches(it, f) }
            }
        }
        return list
    }

    /** The items a set's `except` names (a missing path names nothing). */
    private fun excluded(set: FileSet, line: Int): Set<VNode> =
        if (set.except.isEmpty()) emptySet() else set.except.flatMapTo(HashSet()) { fs.glob(it, line) }.filterTo(HashSet()) { !it.gone }

    /** [n] is excluded, or inside an excluded folder. */
    private fun isOut(n: VNode, ex: Set<VNode>): Boolean {
        if (ex.isEmpty()) return false
        var x: VNode? = n
        while (x != null) { if (x in ex) return true; x = x.parent }
        return false
    }

    /** Folder [n] holds an excluded item somewhere inside, so it can't go as a whole. */
    private fun holdsExcluded(n: VNode, ex: Set<VNode>): Boolean =
        n.isDir && !n.isLink && ex.any { e -> var x = e.parent; while (x != null && x !== n) x = x.parent; x === n }

    private fun variable(name: String, line: Int): List<VNode> = when (name) {
        "last" -> last
        else -> vars[name] ?: throw ScriptError(line, "\$$name isn't set: use let $name = … first")
    }

    private fun sorted(list: List<VNode>, key: SortKey, desc: Boolean): List<VNode> {
        val c: Comparator<VNode> = when (key) {
            SortKey.NAME -> compareBy(String.CASE_INSENSITIVE_ORDER) { it.name }
            SortKey.DATE -> compareBy { it.modified }
            SortKey.SIZE -> compareBy { it.size }
            SortKey.TAKEN -> compareBy { fs.taken(it) ?: it.modified }
        }
        return list.sortedWith(if (desc) c.reversed() else c)
    }

    private fun matches(n: VNode, f: Filter): Boolean = when (f) {
        is Filter.Types -> !n.isDir && Pattern.typeOf(n.name) in f.types
        is Filter.Exts -> !n.isDir && Names.extension(n.name) in f.exts
        is Filter.Name -> Glob.matches(f.glob, n.name)
        is Filter.Size -> !n.isDir && f.cmp.test(n.size, f.bytes)
        is Filter.Older -> now - n.modified > f.ms
        is Filter.Newer -> now - n.modified < f.ms
        is Filter.Before -> n.modified < f.epochMs
        is Filter.After -> n.modified >= f.epochMs
        is Filter.Time -> {
            val t = Instant.ofEpochMilli(n.modified).atZone(env.zone)
            val m = t.hour * 60 + t.minute
            if (f.fromMin <= f.toMin) m >= f.fromMin && m < f.toMin else m >= f.fromMin || m < f.toMin
        }
        Filter.Hidden -> n.name.startsWith(".")
        Filter.FilesOnly -> !n.isDir
        Filter.FoldersOnly -> n.isDir
        is Filter.Not -> !matches(n, f.f)
        is Filter.Take, is Filter.Sort -> true
    }

    private fun cond(c: Cond, line: Int): Boolean = when (c) {
        is Cond.Count -> c.cmp.test(files(c.set, line).size.toLong(), c.n)
        is Cond.TotalSize -> c.cmp.test(files(c.set, line).sumOf { fs.sizeOf(it) }, c.bytes)
        is Cond.Exists -> files(c.set, line).isNotEmpty()
        is Cond.Empty -> {
            val l = files(c.set, line)
            l.isEmpty() || l.all { it.isDir && fs.children(it).none { ch -> !ch.gone } }
        }
        is Cond.Free -> {
            val vol = fs.volumesOf(c.side, line).firstOrNull() ?: throw ScriptError(line, "no ${c.side.word} drive is mounted")
            c.cmp.test(env.freeBytes(vol) - (needBytes[vol] ?: 0), c.bytes)
        }
        Cond.Charging -> env.charging()
        is Cond.Battery -> c.cmp.test(env.battery().toLong(), c.pct)
        is Cond.Not -> !cond(c.c, line)
        is Cond.And -> cond(c.a, line) && cond(c.b, line)
        is Cond.Or -> cond(c.a, line) || cond(c.b, line)
    }

    // ------------------------------------------------------------ actions

    private fun action(a: Stmt.Action) {
        when (a.verb) {
            Verb.COPY, Verb.MOVE -> transfer(a)
            Verb.TRASH -> trash(a)
            Verb.RENAME -> rename(a)
            Verb.MKDIR -> {
                val dest = destination(a.dest!!, null, a.line) ?: return
                last = listOfNotNull(fs.mkdirs(dest, a.line, ::mkdirStep, blocked))
                phaseResults += last
            }
        }
    }

    private fun mkdirStep(line: Int, parent: String, name: String) {
        val where = env.volumes.of(parent)?.let { v -> if (v.root == parent) v.label else parent.substringAfterLast('/') } ?: parent.substringAfterLast('/')
        steps += PlanStep.Mkdir(line, parent, name, "new folder $name in $where")
    }

    private fun count(n: Int, line: Int) {
        touched += n
        if (touched > MAX_FILES) throw ScriptError(line, "the macro touches more than $MAX_FILES items")
    }

    /** The folder [dest] names, for [file] (tokens filled), as (volume, rel). */
    private fun destination(dest: Source, file: VNode?, line: Int): Pair<Volume, List<String>>? = when (dest) {
        is Source.Var -> {
            val v = variable(dest.name, line).filter { !it.gone }
            val dir = v.singleOrNull() ?: throw ScriptError(line, "\$${dest.name} must hold exactly one folder to be a destination")
            if (!dir.isDir) throw ScriptError(line, "\$${dest.name} is a file, not a folder")
            fs.volumeOf(dir) to fs.segments(dir)
        }
        is Source.Path -> {
            val vol = fs.volumesOf(dest.path.side, line).firstOrNull() ?: throw ScriptError(line, "no ${dest.path.side.word} drive is mounted")
            val segs = dest.path.segments.map { seg ->
                if (file == null || !seg.contains('{')) seg
                else Names.sanitize(Pattern.expand(seg, facts(file, 0)).trim()).ifEmpty { "_" }
            }
            vol to segs
        }
    }

    private fun facts(n: VNode, counter: Int) = Pattern.Facts(
        name = n.name,
        parent = n.parent?.name ?: "",
        modified = n.modified,
        taken = { fs.taken(n) },
        today = now,
        n = counter,
        zone = env.zone,
    )

    private fun guard(n: VNode): String? {
        val vol = fs.volumeOf(n)
        return Protection.check(vol.kind, fs.segments(n).joinToString("/"), n.isDir)?.reason
    }

    /** Protection for moving [n] away: false if it stays (blocked or not confirmed). */
    private fun allowed(n: VNode): Boolean {
        val reason = guard(n) ?: return true
        val path = fs.path(n)
        return when (env.protection()) {
            ProtectionMode.BLOCK -> { blocked += Issue(path, "protected: $reason"); false }
            // Planned as if confirmed: the runner asks before anything runs, and a no stops it all.
            ProtectionMode.WARN -> { warnings.getOrPut(path) { Issue(path, "protected: $reason") }; true }
            ProtectionMode.OFF -> true
        }
    }

    private fun transfer(a: Stmt.Action) {
        val mode = if (a.verb == Verb.MOVE) Mode.MOVE else Mode.COPY
        val set = files(a.set!!, a.line)
        val ex = excluded(a.set, a.line)
        count(set.size, a.line)
        val entries = ArrayList<Entry>()
        val results = ArrayList<VNode>()
        fun one(n: VNode, vol: Volume, segs: List<String>, depth: Int) {
            if (n.gone || n in ex) return
            val dstPath = vol.abs(segs.joinToString("/"))
            val srcPath = fs.path(n)
            if (n.isDir && Rel.isWithin(dstPath, srcPath)) { blocked += Issue(srcPath, "can't go inside itself"); return }
            val srcVol = fs.volumeOf(n)
            if (mode == Mode.MOVE && srcVol == vol && Rel.key(fs.path(n.parent!!)) == Rel.key(dstPath)) return
            if (holdsExcluded(n, ex) && depth < 64) {
                // Part of it stays: the folder is made at the destination, the rest goes in one by one.
                val sub = segs + Names.sanitize(n.name)
                fs.mkdirs(vol to sub, a.line, ::mkdirStep, blocked) ?: return
                for (c in fs.children(n).filter { !it.gone }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })) one(c, vol, sub, depth + 1)
                return
            }
            if (n.isLink && (srcVol != vol || mode == Mode.COPY)) { blocked += Issue(srcPath, "a link: links aren't copied"); return }
            if (mode == Mode.MOVE && !allowed(n)) return
            val dir = fs.mkdirs(vol to segs, a.line, ::mkdirStep, blocked) ?: return
            if (mode == Mode.COPY || srcVol != vol) needBytes[vol] = (needBytes[vol] ?: 0) + fs.sizeOf(n)
            entries += Entry(srcPath, dstPath)
            place(n, dir, mode, top = true)?.let { results += it }
        }
        for (n in set) {
            if (n.gone) continue
            val (vol, segs) = destination(a.dest!!, n, a.line) ?: continue
            one(n, vol, segs, 0)
        }
        if (entries.isNotEmpty()) {
            val verb = if (mode == Mode.MOVE) "move" else "copy"
            steps += PlanStep.Transfer(a.line, mode, entries.distinct(), "$verb ${dev.claudio.explore.domain.Format.count(entries.distinct().size, "item")}")
        }
        last = results
        phaseResults += results
    }

    /**
     * Puts [n] into [dir] in the virtual tree, asking about a taken name the way the engine
     * does. Returns the node now in place, or null if skipped (still part of the step, since
     * the engine decides the same way when it runs).
     */
    private fun place(n: VNode, dir: VNode, mode: Mode, top: Boolean): VNode? {
        val srcPath = fs.path(n)
        val wanted = Names.sanitize(n.name)
        val existing = fs.child(dir, wanted)
        var name = wanted
        if (existing != null && existing !== n) {
            val clash = Clash(srcPath, fs.path(existing), n.isDir, existing.isDir, nested = !top)
            val key = "$srcPath>${clash.dst}"
            val mc = MacroClash(key, clash, rename = false)
            clashes.putIfAbsent(key, mc)
            val asked = answers.choices[key]
            val choice = when {
                n.isDir && existing.isDir -> if (asked == Choice.KEEP_BOTH || asked == Choice.SKIP) asked else Choice.MERGE
                !n.isDir && !existing.isDir -> asked ?: Choice.KEEP_BOTH
                else -> if (asked == Choice.SKIP) Choice.SKIP else Choice.KEEP_BOTH
            }
            when (choice) {
                Choice.SKIP -> return null
                Choice.MERGE -> {
                    for (c in fs.children(n).filter { !it.gone }.sortedBy { it.name }) place(c, existing, mode, top = false)
                    if (mode == Mode.MOVE && fs.children(n).none { !it.gone }) fs.remove(n)
                    return existing
                }
                Choice.REPLACE -> fs.remove(existing)
                Choice.KEEP_BOTH -> name = Names.keepBoth(wanted) { fs.child(dir, it) != null }
            }
        } else if (existing === n && mode == Mode.COPY) {
            name = Names.keepBoth(wanted) { fs.child(dir, it) != null }
        }
        return if (mode == Mode.MOVE) fs.move(n, dir, name) else fs.copy(n, dir, name)
    }

    private fun trash(a: Stmt.Action) {
        val set = files(a.set!!, a.line)
        val ex = excluded(a.set, a.line)
        count(set.size, a.line)
        val paths = ArrayList<String>()
        fun one(n: VNode, depth: Int) {
            if (n.gone || n in ex) return
            if (holdsExcluded(n, ex) && depth < 64) {
                // The folder stays for what's left out; the rest of it goes.
                for (c in fs.children(n).filter { !it.gone }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })) one(c, depth + 1)
                return
            }
            if (!allowed(n)) return
            paths += fs.path(n)
            fs.remove(n)
        }
        for (n in set) one(n, 0)
        if (paths.isNotEmpty()) steps += PlanStep.Trash(a.line, paths, "trash ${dev.claudio.explore.domain.Format.count(paths.size, "item")}")
        last = emptyList()
    }

    private fun rename(a: Stmt.Action) {
        val set = files(a.set!!, a.line)
        count(set.size, a.line)
        val results = ArrayList<VNode>()
        var counter = 0
        for (n in set) {
            if (n.gone) continue
            counter++
            val path = fs.path(n)
            val parent = n.parent ?: continue
            val wanted = Pattern.renamed(a.pattern!!, facts(n, counter))
            Names.problem(wanted)?.let { blocked += Issue(path, "can't be named \"$wanted\": $it"); continue }
            if (wanted == n.name) { results += n; continue }
            if (!allowed(n)) continue
            var name = wanted
            val existing = fs.child(parent, wanted)
            if (existing != null && existing !== n) {
                val clash = Clash(path, fs.path(existing), n.isDir, existing.isDir, nested = false)
                val key = "$path>${clash.dst}"
                clashes.putIfAbsent(key, MacroClash(key, clash, rename = true))
                if (answers.choices[key] == Choice.SKIP) continue
                name = Names.keepBoth(wanted) { fs.child(parent, it).let { e -> e != null && e !== n } }
            }
            steps += PlanStep.Rename(a.line, path, name, "rename ${n.name} → $name")
            results += fs.move(n, parent, name)
        }
        last = results
        phaseResults += results
    }
}

/** `*` any run of characters, `?` one character; case is ignored, like the drives do. */
object Glob {
    fun matches(glob: String, name: String): Boolean {
        val g = glob.lowercase()
        val s = name.lowercase()
        var gi = 0
        var si = 0
        var star = -1
        var mark = 0
        while (si < s.length) {
            when {
                gi < g.length && (g[gi] == '?' || g[gi] == s[si]) -> { gi++; si++ }
                gi < g.length && g[gi] == '*' -> { star = gi++; mark = si }
                star >= 0 -> { gi = star + 1; si = ++mark }
                else -> return false
            }
        }
        while (gi < g.length && g[gi] == '*') gi++
        return gi == g.length
    }
}

// ------------------------------------------------------------------ virtual tree

/** A file or folder in the planner's virtual copy of the drives. */
class VNode(
    var name: String,
    val isDir: Boolean,
    val size: Long,
    val modified: Long,
    /** The real path it was read from (or copied from), for its contents and EXIF date. */
    val origin: String?,
    var parent: VNode?,
    val isLink: Boolean = false,
) {
    var children: HashMap<String, VNode>? = null
    var gone = false
    var volume: Volume? = null
}

/**
 * The drives as the planner sees them: read lazily from disk, then changed in memory only.
 * Nodes keep their identity when moved or renamed, so a variable still finds its files.
 */
class Vfs(private val env: MacroEnv) {
    private val roots = HashMap<String, VNode>()
    private val takenCache = HashMap<String, Long?>()

    fun root(v: Volume): VNode = roots.getOrPut(v.id) {
        VNode("", true, 0, 0, v.root, null).also { it.volume = v }
    }

    fun volumesOf(side: Side, line: Int): List<Volume> {
        val all = env.volumes.all
        return when (side) {
            Side.INTERNAL -> all.filter { it.kind == VolumeKind.INTERNAL }
            Side.SD -> all.filter { it.kind == VolumeKind.SD }
            Side.USB -> all.filter { it.kind == VolumeKind.USB }.take(1)
            Side.BOTH -> all.filter { it.kind == VolumeKind.INTERNAL || it.kind == VolumeKind.SD }
        }
    }

    fun volumeOf(n: VNode): Volume {
        var x = n
        while (x.parent != null) x = x.parent!!
        return x.volume!!
    }

    fun segments(n: VNode): List<String> {
        val out = ArrayList<String>()
        var x: VNode? = n
        while (x?.parent != null) { out += x.name; x = x.parent }
        return out.reversed()
    }

    fun path(n: VNode): String = volumeOf(n).abs(segments(n).joinToString("/"))

    fun children(n: VNode): Collection<VNode> {
        if (!n.isDir) return emptyList()
        n.children?.let { return it.values }
        val map = HashMap<String, VNode>()
        val dir = n.origin?.let(::File)
        dir?.listFiles()?.forEach { f ->
            if (n.parent == null && (f.name == Protection.TRASH_DIR || f.name == Protection.VAULT_DIR)) return@forEach
            val link = Tree.isLink(f)
            val isDir = !link && f.isDirectory
            map[Rel.key(f.name)] = VNode(f.name, isDir, if (isDir) 0 else f.length(), f.lastModified(), f.path, n, link)
        }
        n.children = map
        return map.values
    }

    fun child(dir: VNode, name: String): VNode? {
        children(dir)
        return dir.children!![Rel.key(name)]?.takeIf { !it.gone }
    }

    fun lookup(path: String): VNode? {
        val vol = env.volumes.of(path) ?: return null
        var n = root(vol)
        for (s in Rel.segments(vol.relOf(path) ?: return null)) n = child(n, s) ?: return null
        return n
    }

    fun taken(n: VNode): Long? {
        val o = n.origin ?: return null
        if (n.isDir) return null
        return takenCache.getOrPut(o) { runCatching { env.taken(o) }.getOrNull() }
    }

    fun sizeOf(n: VNode, depth: Int = 0): Long =
        if (!n.isDir) n.size else if (depth > 64) 0 else children(n).filter { !it.gone }.sumOf { sizeOf(it, depth + 1) }

    /** Every node [p] names. Paths without * or ? name one item (if it exists). */
    fun glob(p: MPath, line: Int): List<VNode> {
        val vols = volumesOf(p.side, line)
        if (vols.isEmpty()) throw ScriptError(line, "no ${p.side.word} drive is mounted")
        val out = ArrayList<VNode>()
        for (v in vols) {
            var level = listOf(root(v))
            for ((i, seg) in p.segments.withIndex()) {
                val lastSeg = i == p.segments.size - 1
                level = when {
                    seg == "**" -> level.flatMap { descendants(it) }
                    seg.contains('*') || seg.contains('?') -> level.flatMap { d ->
                        children(d).filter { c ->
                            !c.gone && Glob.matches(seg, c.name) && (seg.startsWith(".") || !c.name.startsWith(".")) && (lastSeg || c.isDir)
                        }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
                    }
                    else -> level.mapNotNull { d -> child(d, seg)?.takeIf { lastSeg || it.isDir } }
                }
            }
            out += level
        }
        return out.filter { it.parent != null }
    }

    /** [n] and every folder inside it (not hidden ones), for `**`. */
    private fun descendants(n: VNode): List<VNode> {
        val out = ArrayList<VNode>()
        fun walk(d: VNode, depth: Int) {
            out += d
            if (depth > 32) return
            children(d).filter { it.isDir && !it.gone && !it.isLink && !it.name.startsWith(".") }
                .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
                .forEach { walk(it, depth + 1) }
        }
        walk(n, 0)
        return out
    }

    /** Makes sure folder [dest] exists, creating what's missing (each new folder becomes a step). */
    fun mkdirs(dest: Pair<Volume, List<String>>, line: Int, step: (Int, String, String) -> Unit, blocked: MutableList<Issue>): VNode? {
        var n = root(dest.first)
        for (seg in dest.second) {
            val c = child(n, seg)
            n = when {
                c == null -> {
                    val problem = Names.problem(seg)
                    if (problem != null) { blocked += Issue(path(n) + "/" + seg, problem); return null }
                    step(line, path(n), seg)
                    VNode(seg, true, 0, env.clock(), null, n).also { children(n); n.children!![Rel.key(seg)] = it; it.children = HashMap() }
                }
                c.isDir -> c
                else -> { blocked += Issue(path(c), "a file is where a folder should be"); return null }
            }
        }
        return n
    }

    fun remove(n: VNode) {
        n.parent?.children?.remove(Rel.key(n.name))
        n.gone = true
    }

    fun move(n: VNode, dir: VNode, name: String): VNode {
        n.parent?.children?.remove(Rel.key(n.name))
        children(dir)
        n.name = name
        n.parent = dir
        dir.children!![Rel.key(name)] = n
        return n
    }

    fun copy(n: VNode, dir: VNode, name: String): VNode {
        children(dir)
        val c = clone(n, dir, name)
        dir.children!![Rel.key(name)] = c
        return c
    }

    private fun clone(n: VNode, parent: VNode, name: String): VNode {
        val c = VNode(name, n.isDir, n.size, n.modified, n.origin, parent, n.isLink)
        n.children?.let { kids ->
            val m = HashMap<String, VNode>()
            kids.values.filter { !it.gone }.forEach { k -> m[Rel.key(k.name)] = clone(k, c, k.name) }
            c.children = m
        }
        return c
    }
}
