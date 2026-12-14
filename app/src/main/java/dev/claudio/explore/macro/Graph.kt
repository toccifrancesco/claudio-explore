package dev.claudio.explore.macro

/*
 * The graphical editor's model: phases of actions, each with a source folder, "which files"
 * chips and a destination. It's a friendly view of a subset of the script language:
 * [Graph.toScript] writes the script that gets saved, [Graph.fromScript] reads one back (or
 * returns null when a script uses things only the script editor shows, like loops).
 */

enum class GVerb(val verb: Verb, val label: String) {
    MOVE(Verb.MOVE, "move"),
    COPY(Verb.COPY, "copy"),
    RENAME(Verb.RENAME, "rename"),
    TRASH(Verb.TRASH, "trash"),
    MKDIR(Verb.MKDIR, "new folder"),
}

/** How copies and moves are sorted into subfolders of the destination. */
enum class GSort(val label: String, val sub: String) {
    NONE("as is", ""),
    YEAR("by year", "{taken:YYYY}"),
    MONTH("by month", "{taken:YYYY}/{taken:MM}"),
    DAY("by day", "{taken:YYYY-MM-DD}"),
    TYPE("by type", "{type}"),
    EXT("by extension", "{ext}"),
}

data class GFilters(
    val types: Set<String> = emptySet(),
    val exts: List<String> = emptyList(),
    val nameHas: String = "",
    val olderDays: Int? = null,
    val newerDays: Int? = null,
    val biggerMb: Double? = null,
    val smallerMb: Double? = null,
    val filesOnly: Boolean = false,
) {
    val isEmpty get() = this == GFilters()
}

data class GAction(
    val verb: GVerb,
    /** The source folder; null with [fromPrev] means the files the previous phase produced. */
    val from: MPath? = null,
    val fromPrev: Boolean = false,
    val deep: Boolean = false,
    val filters: GFilters = GFilters(),
    /** The destination folder (copy, move) or the folder to create (new folder). */
    val to: MPath? = null,
    val sort: GSort = GSort.NONE,
    val pattern: String = "",
    /** Files and folders left out (a folder takes what's inside it along). */
    val except: List<MPath> = emptyList(),
) {
    /** What's still missing before it can be saved, or null. */
    fun missing(): String? = when {
        verb != GVerb.MKDIR && from == null && !fromPrev -> "pick where the files come from"
        (verb == GVerb.MOVE || verb == GVerb.COPY || verb == GVerb.MKDIR) && to == null -> "pick a destination folder"
        verb == GVerb.RENAME && pattern.isBlank() -> "build the new name"
        else -> null
    }
}

data class GPhase(val name: String = "", val actions: List<GAction> = emptyList())

data class GMacro(val phases: List<GPhase> = listOf(GPhase()))

object Graph {
    fun toScript(m: GMacro): String = buildString {
        val many = m.phases.size > 1
        m.phases.forEachIndexed { i, p ->
            if (many || p.name.isNotBlank()) {
                if (i > 0) append('\n')
                append("phase ").append(quote(p.name.ifBlank { "phase ${i + 1}" })).append('\n')
            }
            p.actions.forEach { append(line(it)).append('\n') }
        }
    }

    private fun quote(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    private fun num(d: Double) = if (d == Math.floor(d)) d.toLong().toString() else d.toString()

    fun line(a: GAction): String {
        val src = when {
            a.fromPrev -> "\$prev"
            a.from == null -> "\"?\""
            else -> {
                val base = a.from.toString().trimEnd('/')
                val sep = if (a.from.segments.isEmpty()) "" else "/"
                quote(base + sep + if (a.deep) "**/*" else "*")
            }
        }
        val f = a.filters
        val where = buildList {
            if (a.deep || f.filesOnly) add("files")
            if (f.types.isNotEmpty()) add("type " + f.types.sorted().joinToString(", "))
            if (f.exts.isNotEmpty()) add("ext " + f.exts.joinToString(", "))
            if (f.nameHas.isNotBlank()) add("name " + quote("*${f.nameHas}*"))
            f.olderDays?.let { add("older ${it}d") }
            f.newerDays?.let { add("newer ${it}d") }
            f.biggerMb?.let { add("size > ${num(it)}MB") }
            f.smallerMb?.let { add("size < ${num(it)}MB") }
        }
        val except = if (a.except.isEmpty()) "" else " except " + a.except.joinToString(", ") { quote(it.toString()) }
        val set = src + (if (where.isEmpty()) "" else " where " + where.joinToString(" and ")) + except
        fun dest(): String {
            val t = a.to ?: return "\"?\""
            val sub = a.sort.sub
            val text = t.toString().trimEnd('/')
            return quote(if (sub.isEmpty()) text else if (t.segments.isEmpty()) "$text$sub" else "$text/$sub")
        }
        return when (a.verb) {
            GVerb.MOVE, GVerb.COPY -> "${a.verb.label} $set to ${dest()}"
            GVerb.TRASH -> "trash $set"
            GVerb.RENAME -> "rename $set as ${quote(a.pattern)}"
            GVerb.MKDIR -> "mkdir ${quote(a.to?.toString() ?: "?")}"
        }
    }

    /** The graphical model of [src], or null if it uses what only scripts can say. */
    fun fromScript(src: String): GMacro? {
        val script = try { Parser.parse(src) } catch (_: ScriptError) { return null }
        val explicitPhases = Lexer.lex(src).any { it.type == T.WORD && it.text.equals("phase", true) }
        return GMacro(
            script.phases.map { p ->
                GPhase(if (explicitPhases) p.name else "", p.body.map { s -> action(s) ?: return null })
            },
        )
    }

    private fun action(s: Stmt): GAction? {
        if (s !is Stmt.Action) return null
        val verb = GVerb.entries.first { it.verb == s.verb }
        if (verb == GVerb.MKDIR) {
            val to = (s.dest as? Source.Path)?.path ?: return null
            if (to.hasTokens) return null
            return GAction(verb, to = to)
        }
        val set = s.set ?: return null
        val source = set.sources.singleOrNull() ?: return null
        var from: MPath? = null
        var fromPrev = false
        var deep = false
        when (source) {
            is Source.Var -> if (source.name == "prev") fromPrev = true else return null
            is Source.Path -> {
                val segs = source.path.segments
                if (segs.lastOrNull() != "*") return null
                deep = segs.size >= 2 && segs[segs.size - 2] == "**"
                val base = segs.dropLast(if (deep) 2 else 1)
                if (base.any { it.contains('*') || it.contains('?') }) return null
                from = MPath(source.path.side, base)
            }
        }
        var f = GFilters()
        for (x in set.filters) {
            f = when (x) {
                is Filter.Types -> f.copy(types = f.types + x.types)
                is Filter.Exts -> f.copy(exts = f.exts + x.exts)
                is Filter.Name -> {
                    val g = x.glob
                    if (g.length >= 2 && g.startsWith("*") && g.endsWith("*") && g.count { it == '*' } == 2 && '?' !in g) f.copy(nameHas = g.substring(1, g.length - 1))
                    else return null
                }
                is Filter.Older -> if (x.ms % DAY == 0L) f.copy(olderDays = (x.ms / DAY).toInt()) else return null
                is Filter.Newer -> if (x.ms % DAY == 0L) f.copy(newerDays = (x.ms / DAY).toInt()) else return null
                is Filter.Size -> when (x.cmp) {
                    Cmp.GT, Cmp.GE -> f.copy(biggerMb = x.bytes / 1_000_000.0)
                    Cmp.LT, Cmp.LE -> f.copy(smallerMb = x.bytes / 1_000_000.0)
                    else -> return null
                }
                Filter.FilesOnly -> f.copy(filesOnly = true)
                else -> return null
            }
        }
        if (deep) f = f.copy(filesOnly = false)
        var to: MPath? = null
        var sort = GSort.NONE
        if (verb == GVerb.MOVE || verb == GVerb.COPY) {
            val d = (s.dest as? Source.Path)?.path ?: return null
            val firstToken = d.segments.indexOfFirst { it.contains('{') }
            if (firstToken < 0) {
                to = d
            } else {
                val sub = d.segments.drop(firstToken).joinToString("/")
                sort = GSort.entries.firstOrNull { it.sub == sub && it != GSort.NONE } ?: return null
                to = MPath(d.side, d.segments.take(firstToken))
            }
        }
        if (set.except.any { it.hasGlob }) return null
        return GAction(verb, from, fromPrev, deep, f, to, sort, s.pattern ?: "", set.except)
    }

    private const val DAY = 86_400_000L

    /** One short sentence for an action, for its card and the macro list. */
    fun describe(a: GAction): String {
        val what = buildString {
            val f = a.filters
            append(if (f.types.isEmpty()) "files" else f.types.sorted().joinToString("/") { "${it}s" })
            if (f.exts.isNotEmpty()) append(" (." + f.exts.joinToString(", .") + ")")
            if (f.nameHas.isNotBlank()) append(" named *${f.nameHas}*")
            f.olderDays?.let { append(" older than ${it}d") }
            f.newerDays?.let { append(" from the last ${it}d") }
            f.biggerMb?.let { append(" over ${num(it)} MB") }
            f.smallerMb?.let { append(" under ${num(it)} MB") }
        }
        val from = (if (a.fromPrev) "from the previous phase" else a.from?.let { "in ${show(it)}" + if (a.deep) " and its subfolders" else "" } ?: "from …") +
            if (a.except.isEmpty()) "" else " except " + if (a.except.size == 1) a.except[0].segments.last() else "${a.except.size} items"
        return when (a.verb) {
            GVerb.MOVE, GVerb.COPY -> "${a.verb.label} $what $from to ${a.to?.let(::show) ?: "…"}" + if (a.sort != GSort.NONE) ", ${a.sort.label}" else ""
            GVerb.TRASH -> "trash $what $from"
            GVerb.RENAME -> "rename $what $from as ${a.pattern.ifBlank { "…" }}"
            GVerb.MKDIR -> "new folder ${a.to?.let(::show) ?: "…"}"
        }
    }

    fun show(p: MPath): String = when (p.side) {
        Side.INTERNAL -> "internal"
        Side.SD -> "sd"
        Side.USB -> "usb"
        Side.BOTH -> "internal+sd"
    } + ":" + p.rel.ifEmpty { "/" }
}
