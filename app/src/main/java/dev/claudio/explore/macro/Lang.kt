package dev.claudio.explore.macro

/*
 * The macro language: a small, line-based, bash-flavoured language for file chores.
 * It can only describe copy / move / trash / rename / mkdir on the phone's drives, so a
 * script can never skip the trash, the name-clash questions or the protection rules: every
 * action runs through the same engine as a manual one. The full manual is
 * assets/macros.md (keep it in step with this file).
 */

/** A problem in the script text, with the line it's on (1-based). */
class ScriptError(val line: Int, message: String) : Exception(message) {
    override fun toString() = "line $line: $message"
}

// ------------------------------------------------------------------ tokens

enum class T { WORD, STRING, VAR, OP, COMMA, LPAREN, RPAREN, NEWLINE, EOF }

data class Token(val type: T, val text: String, val line: Int)

object Lexer {
    private const val MAX_LENGTH = 64 * 1024

    fun lex(src: String): List<Token> {
        if (src.length > MAX_LENGTH) throw ScriptError(1, "the script is longer than 64 KB")
        val out = ArrayList<Token>()
        var i = 0
        var line = 1
        fun add(t: T, s: String) = out.add(Token(t, s, line))
        while (i < src.length) {
            val c = src[i]
            when {
                c == '\n' -> { add(T.NEWLINE, "\n"); line++; i++ }
                c == ';' -> { add(T.NEWLINE, ";"); i++ }
                c == '\r' || c == ' ' || c == '\t' -> i++
                c == '#' -> while (i < src.length && src[i] != '\n') i++
                c == '"' || c == '\'' -> {
                    val sb = StringBuilder()
                    i++
                    while (true) {
                        if (i >= src.length || src[i] == '\n') throw ScriptError(line, "a text in quotes isn't closed")
                        val d = src[i]
                        if (d == c) { i++; break }
                        if (d == '\\' && i + 1 < src.length && (src[i + 1] == c || src[i + 1] == '\\')) {
                            sb.append(src[i + 1]); i += 2; continue
                        }
                        sb.append(d); i++
                    }
                    add(T.STRING, sb.toString())
                }
                c == '$' -> {
                    var j = i + 1
                    while (j < src.length && (src[j].isLetterOrDigit() || src[j] == '_')) j++
                    if (j == i + 1) throw ScriptError(line, "a \$ must be followed by a name, like \$photos")
                    add(T.VAR, src.substring(i + 1, j))
                    i = j
                }
                c == ',' -> { add(T.COMMA, ","); i++ }
                c == '(' -> { add(T.LPAREN, "("); i++ }
                c == ')' -> { add(T.RPAREN, ")"); i++ }
                c == '-' && i + 1 < src.length && src[i + 1] == '>' -> { add(T.WORD, "to"); i += 2 }
                c == '>' || c == '<' || c == '=' || c == '!' -> {
                    val two = if (i + 1 < src.length && src[i + 1] == '=') "$c=" else "$c"
                    if (two == "!") throw ScriptError(line, "use != or the word not")
                    add(T.OP, if (two == "==") "=" else two)
                    i += two.length
                }
                else -> {
                    var j = i
                    while (j < src.length && !src[j].isWhitespace() && src[j] !in "\"'#\$,()<>=!;") j++
                    add(T.WORD, src.substring(i, j))
                    i = j
                }
            }
        }
        add(T.NEWLINE, "\n")
        add(T.EOF, "")
        return out
    }
}

// ------------------------------------------------------------------ values

/** Where a path lives: one side, or both internal and SD (sources only). */
enum class Side(val word: String) { INTERNAL("internal"), SD("sd"), USB("usb"), BOTH("both") }

/**
 * A path in a script: `"sd:WhatsApp/Pictures/<star>.jpg"`, with <star> the asterisk. Segments may hold `*` and `?`, and a
 * `**` segment means "this folder and every folder inside it". `..` is refused, so a path can
 * never leave its drive. The text may hold `{tokens}` (destinations only), filled per file.
 */
data class MPath(val side: Side, val segments: List<String>) {
    val hasGlob get() = segments.any { it.contains('*') || it.contains('?') }
    val hasTokens get() = segments.any { it.contains('{') }
    val rel get() = segments.joinToString("/")
    override fun toString() = "${side.word}:$rel"

    companion object {
        fun parse(text: String, line: Int): MPath {
            val colon = text.indexOf(':')
            if (colon < 0) throw ScriptError(line, "a path starts with internal:, sd:, both: or usb: (\"$text\")")
            val sideWord = text.substring(0, colon).lowercase()
            val side = Side.entries.firstOrNull { it.word == sideWord }
                ?: throw ScriptError(line, "unknown drive \"$sideWord\": use internal, sd, both or usb")
            val segs = text.substring(colon + 1).split('/').filter { it.isNotEmpty() && it != "." }
            if (segs.any { it == ".." }) throw ScriptError(line, "\"..\" isn't allowed in paths")
            val doubles = segs.count { it == "**" }
            if (doubles > 1) throw ScriptError(line, "only one ** per path")
            if (segs.any { it.contains("**") && it != "**" }) throw ScriptError(line, "** must be a whole path part, like sd:DCIM/**/*.jpg")
            return MPath(side, segs)
        }
    }
}

enum class Cmp(val text: String) {
    GT(">"), LT("<"), GE(">="), LE("<="), EQ("="), NE("!=");

    fun test(a: Long, b: Long) = when (this) {
        GT -> a > b
        LT -> a < b
        GE -> a >= b
        LE -> a <= b
        EQ -> a == b
        NE -> a != b
    }

    companion object {
        fun of(s: String) = entries.firstOrNull { it.text == s }
    }
}

enum class SortKey { NAME, DATE, SIZE, TAKEN }

/** One condition on a file in a `where` clause. */
sealed interface Filter {
    data class Types(val types: List<String>) : Filter
    data class Exts(val exts: List<String>) : Filter
    data class Name(val glob: String) : Filter
    data class Size(val cmp: Cmp, val bytes: Long) : Filter
    data class Older(val ms: Long) : Filter
    data class Newer(val ms: Long) : Filter
    data class Before(val epochMs: Long, val text: String) : Filter
    data class After(val epochMs: Long, val text: String) : Filter
    /** Modified between [fromMin] and [toMin] minutes after midnight (may wrap past midnight). */
    data class Time(val fromMin: Int, val toMin: Int, val text: String) : Filter
    data object Hidden : Filter
    data object FilesOnly : Filter
    data object FoldersOnly : Filter
    data class Not(val f: Filter) : Filter
    /** Keep the first [n] after sorting: `oldest 10`, `largest 3`… */
    data class Take(val key: SortKey, val descending: Boolean, val n: Int, val word: String) : Filter
    data class Sort(val key: SortKey, val descending: Boolean) : Filter
}

/** Where files come from. */
sealed interface Source {
    data class Path(val path: MPath) : Source
    data class Var(val name: String) : Source
}

/**
 * A set of files: one or more sources, then filters. [except] names items left out: an
 * excluded folder takes everything inside it along, and a folder that holds an excluded item
 * is never moved whole (its other contents go one by one).
 */
data class FileSet(val sources: List<Source>, val filters: List<Filter>, val except: List<MPath> = emptyList())

sealed interface Cond {
    data class Count(val set: FileSet, val cmp: Cmp, val n: Long) : Cond
    data class TotalSize(val set: FileSet, val cmp: Cmp, val bytes: Long) : Cond
    data class Exists(val set: FileSet) : Cond
    data class Empty(val set: FileSet) : Cond
    data class Free(val side: Side, val cmp: Cmp, val bytes: Long) : Cond
    data object Charging : Cond
    data class Battery(val cmp: Cmp, val pct: Long) : Cond
    data class Not(val c: Cond) : Cond
    data class And(val a: Cond, val b: Cond) : Cond
    data class Or(val a: Cond, val b: Cond) : Cond
}

enum class Verb(val word: String) { COPY("copy"), MOVE("move"), TRASH("trash"), RENAME("rename"), MKDIR("mkdir") }

sealed interface Stmt {
    val line: Int

    /** copy/move [set] to [dest]; trash [set]; rename [set] as [pattern]; mkdir [dest]. */
    data class Action(
        override val line: Int,
        val verb: Verb,
        val set: FileSet?,
        val dest: Source?,
        val pattern: String?,
    ) : Stmt

    data class Let(override val line: Int, val name: String, val set: FileSet) : Stmt
    data class For(override val line: Int, val name: String, val set: FileSet, val body: List<Stmt>) : Stmt
    data class While(override val line: Int, val cond: Cond, val body: List<Stmt>) : Stmt
    data class If(override val line: Int, val cond: Cond, val then: List<Stmt>, val otherwise: List<Stmt>) : Stmt
    data class Stop(override val line: Int, val message: String?) : Stmt
}

data class Phase(val name: String, val line: Int, val body: List<Stmt>)

data class Script(val phases: List<Phase>)

// ------------------------------------------------------------------ parser

object Parser {
    const val MAX_PHASES = 20
    private val RESERVED_VARS = setOf("prev", "last")
    private val FILTER_WORDS = setOf(
        "type", "ext", "name", "size", "older", "newer", "before", "after", "time", "hidden",
        "files", "folders", "not", "oldest", "newest", "largest", "smallest", "first", "last", "by",
    )
    val TYPES = setOf("image", "video", "audio", "doc", "archive", "apk", "other")

    fun parse(src: String): Script = P(Lexer.lex(src)).script()

    /** Parse errors only (for the editor), or null if the script is fine. */
    fun check(src: String): ScriptError? = try {
        parse(src); null
    } catch (e: ScriptError) {
        e
    }

    private class P(val toks: List<Token>) {
        var i = 0
        val peek get() = toks[i]
        fun next() = toks[i++]
        fun err(msg: String, t: Token = peek): Nothing = throw ScriptError(t.line, msg)
        fun isWord(w: String, t: Token = peek) = t.type == T.WORD && t.text.equals(w, ignoreCase = true)
        fun accept(w: String): Boolean = if (isWord(w)) { i++; true } else false
        fun expect(w: String, what: String = "\"$w\"") { if (!accept(w)) err("expected $what here, found ${show(peek)}") }
        fun show(t: Token) = when (t.type) {
            T.NEWLINE, T.EOF -> "the end of the line"
            T.STRING -> "\"${t.text}\""
            T.VAR -> "\$${t.text}"
            else -> "\"${t.text}\""
        }
        fun skipNewlines() { while (peek.type == T.NEWLINE) i++ }
        fun endOfLine() {
            if (peek.type != T.NEWLINE && peek.type != T.EOF) err("unexpected ${show(peek)}")
            skipNewlines()
        }

        fun script(): Script {
            val phases = ArrayList<Phase>()
            skipNewlines()
            var body = ArrayList<Stmt>()
            var name = ""
            var line = peek.line
            var named = false
            fun close() { if (body.isNotEmpty() || named) phases += Phase(name, line, body) }
            while (peek.type != T.EOF) {
                if (isWord("phase")) {
                    val t = next()
                    close()
                    body = ArrayList()
                    name = if (peek.type == T.STRING || peek.type == T.WORD) next().text else ""
                    line = t.line
                    named = true
                    endOfLine()
                    continue
                }
                body += stmt()
            }
            close()
            if (phases.none { it.body.isNotEmpty() }) throw ScriptError(1, "the script does nothing yet")
            if (phases.size > MAX_PHASES) throw ScriptError(1, "at most $MAX_PHASES phases")
            return Script(phases.mapIndexed { n, p -> if (p.name.isEmpty()) p.copy(name = "phase ${n + 1}") else p })
        }

        fun block(vararg ends: String): List<Stmt> {
            val body = ArrayList<Stmt>()
            while (true) {
                if (peek.type == T.EOF) err("a block isn't closed: add ${ends.joinToString(" or ")}")
                if (ends.any { isWord(it) }) return body
                if (isWord("phase")) err("a phase can't start inside a loop or an if")
                body += stmt()
            }
        }

        fun stmt(): Stmt {
            val t = peek
            if (t.type != T.WORD) err("a line starts with a command (copy, move, trash, rename, mkdir, let, for, while, if, stop), not ${show(t)}")
            val line = t.line
            when (t.text.lowercase()) {
                "copy", "move", "paste" -> {
                    next()
                    val verb = if (t.text.equals("move", true)) Verb.MOVE else Verb.COPY
                    val set = fileSet()
                    expect("to", "\"to\" and a destination folder")
                    val dest = destination()
                    endOfLine()
                    return Stmt.Action(line, verb, set, dest, null)
                }
                "trash" -> {
                    next()
                    val set = fileSet()
                    endOfLine()
                    return Stmt.Action(line, Verb.TRASH, set, null, null)
                }
                "rename" -> {
                    next()
                    val set = fileSet()
                    if (!accept("as")) expect("to", "\"as\" and a name pattern")
                    if (peek.type != T.STRING) err("the new name goes in quotes, like \"{taken:YYYY-MM-DD}_{n:3}\"")
                    val pattern = next().text
                    Pattern.check(pattern, line)
                    endOfLine()
                    return Stmt.Action(line, Verb.RENAME, set, null, pattern)
                }
                "mkdir" -> {
                    next()
                    val dest = destination()
                    endOfLine()
                    return Stmt.Action(line, Verb.MKDIR, null, dest, null)
                }
                "let" -> {
                    next()
                    val name = varName()
                    if (!(peek.type == T.OP && peek.text == "=")) err("expected = after let $name")
                    next()
                    val set = fileSet()
                    endOfLine()
                    return Stmt.Let(line, name, set)
                }
                "for" -> {
                    next()
                    val name = varName()
                    expect("in")
                    val set = fileSet()
                    accept("do")
                    endOfLine()
                    val body = block("done")
                    expect("done"); endOfLine()
                    return Stmt.For(line, name, set, body)
                }
                "while" -> {
                    next()
                    val c = cond()
                    accept("do")
                    endOfLine()
                    val body = block("done")
                    expect("done"); endOfLine()
                    return Stmt.While(line, c, body)
                }
                "if" -> {
                    next()
                    return ifRest(line)
                }
                "stop", "exit" -> {
                    next()
                    val msg = if (peek.type == T.STRING) next().text else null
                    endOfLine()
                    return Stmt.Stop(line, msg)
                }
                "delete", "rm" -> err("there's no delete: use trash (items stay 30 days in the trash)")
                "done", "fi", "else", "elif" -> err("\"${t.text}\" without a matching for/while/if")
                else -> err("unknown command \"${t.text}\"")
            }
        }

        /** The rest of an if (or elif) after its keyword: condition, branches, one closing fi. */
        fun ifRest(line: Int): Stmt.If {
            val c = cond()
            accept("then")
            endOfLine()
            val then = block("elif", "else", "fi")
            if (isWord("elif")) {
                val l = next().line
                return Stmt.If(line, c, then, listOf(ifRest(l)))
            }
            val otherwise = if (accept("else")) { endOfLine(); block("fi") } else emptyList()
            expect("fi"); endOfLine()
            return Stmt.If(line, c, then, otherwise)
        }

        fun varName(): String {
            val t = next()
            val name = when (t.type) {
                T.WORD -> t.text
                T.VAR -> t.text
                else -> err("expected a name, like photos", t)
            }
            if (!name.matches(Regex("[A-Za-z_][A-Za-z0-9_]*"))) err("\"$name\" isn't a valid name: letters, digits and _", t)
            if (name.lowercase() in RESERVED_VARS) err("\$$name is built in: pick another name", t)
            return name
        }

        fun destination(): Source {
            val t = next()
            return when (t.type) {
                T.STRING -> {
                    val p = MPath.parse(t.text, t.line)
                    if (p.side == Side.BOTH) err("a destination must be one drive: internal:, sd: or usb:", t)
                    if (p.hasGlob) err("a destination is a folder: no * or ? in it", t)
                    if (p.hasTokens) Pattern.checkPath(p, t.line)
                    Source.Path(p)
                }
                T.VAR -> Source.Var(t.text)
                else -> err("expected a folder in quotes, like \"sd:Pictures\"", t)
            }
        }

        fun fileSet(): FileSet {
            val sources = ArrayList<Source>()
            while (true) {
                val t = peek
                when (t.type) {
                    T.STRING -> {
                        next()
                        val p = MPath.parse(t.text, t.line)
                        if (p.hasTokens) err("{…} tokens only work in destinations and rename patterns", t)
                        sources += Source.Path(p)
                    }
                    T.VAR -> { next(); sources += Source.Var(t.text) }
                    else -> break
                }
                if (peek.type == T.COMMA) next()
            }
            if (sources.isEmpty()) err("expected files: a path in quotes like \"internal:Download/*\", or a \$name")
            val except = ArrayList<MPath>()
            exceptions(except)
            val filters = ArrayList<Filter>()
            if (accept("where")) {
                if (!filterAt(i)) err("\"where\" needs a filter, like: where type image")
                filters += filter()
                while (isWord("and") && filterAt(i + 1)) { next(); filters += filter() }
            }
            exceptions(except)
            return FileSet(sources, filters, except)
        }

        /** `except "path", "path"…`: items to leave out. */
        fun exceptions(into: MutableList<MPath>) {
            if (!accept("except")) return
            while (true) {
                val t = next()
                if (t.type != T.STRING) err("except needs paths in quotes, like except \"sd:DCIM/Keep\"", t)
                val p = MPath.parse(t.text, t.line)
                if (p.hasTokens) err("{…} tokens only work in destinations and rename patterns", t)
                if (p.segments.isEmpty()) err("except needs a file or folder, not a whole drive", t)
                into += p
                if (peek.type != T.COMMA) return
                next()
            }
        }

        fun filterAt(j: Int): Boolean = toks.getOrNull(j)?.let { it.type == T.WORD && it.text.lowercase() in FILTER_WORDS } == true

        fun words(): List<String> {
            val out = ArrayList<String>()
            while (true) {
                val t = next()
                if (t.type != T.WORD && t.type != T.STRING) err("expected a value after the filter", t)
                out += t.text.lowercase().removePrefix(".")
                if (peek.type == T.COMMA) { next(); continue }
                return out
            }
        }

        fun filter(): Filter {
            val t = next()
            return when (val w = t.text.lowercase()) {
                "not" -> Filter.Not(filter())
                "type" -> {
                    val types = words().map { it.removeSuffix("s") }.map { if (it == "picture" || it == "photo") "image" else if (it == "document") "doc" else it }
                    types.firstOrNull { it !in TYPES }?.let { err("unknown type \"$it\": use ${TYPES.joinToString(", ")}", t) }
                    Filter.Types(types)
                }
                "ext" -> Filter.Exts(words())
                "name" -> {
                    val v = next()
                    if (v.type != T.STRING && v.type != T.WORD) err("name needs a pattern in quotes, like name \"IMG_*\"", v)
                    Filter.Name(v.text)
                }
                "size" -> {
                    val op = next()
                    val cmp = (if (op.type == T.OP) Cmp.of(op.text) else null) ?: err("size needs >, <, >= or <=, like size > 5MB", op)
                    Filter.Size(cmp, Units.bytes(next(), this))
                }
                "older" -> Filter.Older(Units.duration(next(), this))
                "newer" -> Filter.Newer(Units.duration(next(), this))
                "before" -> next().let { v -> Filter.Before(Units.date(v, this), v.text) }
                "after" -> next().let { v -> Filter.After(Units.date(v, this), v.text) }
                "time" -> next().let { v -> Units.timeRange(v, this) }
                "hidden" -> Filter.Hidden
                "files" -> Filter.FilesOnly
                "folders" -> Filter.FoldersOnly
                "oldest", "newest", "largest", "smallest", "first", "last" -> {
                    val n = next()
                    val count = n.text.toIntOrNull()?.takeIf { it > 0 } ?: err("$w needs a number, like $w 10", n)
                    when (w) {
                        "oldest" -> Filter.Take(SortKey.DATE, false, count, w)
                        "newest" -> Filter.Take(SortKey.DATE, true, count, w)
                        "largest" -> Filter.Take(SortKey.SIZE, true, count, w)
                        "smallest" -> Filter.Take(SortKey.SIZE, false, count, w)
                        "first" -> Filter.Take(SortKey.NAME, false, count, w)
                        else -> Filter.Take(SortKey.NAME, true, count, w)
                    }
                }
                "by" -> {
                    val k = next()
                    val key = when (k.text.lowercase()) {
                        "name" -> SortKey.NAME
                        "date", "modified" -> SortKey.DATE
                        "size" -> SortKey.SIZE
                        "taken" -> SortKey.TAKEN
                        else -> err("sort by name, date, taken or size", k)
                    }
                    Filter.Sort(key, accept("desc") || accept("reversed"))
                }
                else -> err("unknown filter \"$w\"", t)
            }
        }

        // conditions: or > and > not > primary
        fun cond(): Cond {
            var a = andCond()
            while (accept("or")) a = Cond.Or(a, andCond())
            return a
        }

        fun andCond(): Cond {
            var a = unary()
            while (accept("and")) a = Cond.And(a, unary())
            return a
        }

        fun unary(): Cond = if (accept("not")) Cond.Not(unary()) else primary()

        fun cmp(): Cmp {
            val op = next()
            return (if (op.type == T.OP) Cmp.of(op.text) else null) ?: err("expected a comparison: > < >= <= = !=", op)
        }

        fun primary(): Cond {
            val t = peek
            if (t.type == T.LPAREN) {
                next()
                val c = cond()
                if (peek.type != T.RPAREN) err("a ( isn't closed")
                next()
                return c
            }
            if (t.type != T.WORD) err("expected a condition: count, size, exists, empty, free, charging or battery")
            next()
            return when (t.text.lowercase()) {
                "count" -> {
                    val set = fileSet()
                    val c = cmp()
                    val n = next()
                    Cond.Count(set, c, n.text.toLongOrNull() ?: err("count compares with a number", n))
                }
                "size" -> {
                    val set = fileSet()
                    val c = cmp()
                    Cond.TotalSize(set, c, Units.bytes(next(), this))
                }
                "exists" -> Cond.Exists(fileSet())
                "empty" -> Cond.Empty(fileSet())
                "free" -> {
                    val s = next()
                    val side = Side.entries.firstOrNull { it.word == s.text.lowercase() && it != Side.BOTH }
                        ?: err("free needs a drive: internal, sd or usb", s)
                    val c = cmp()
                    Cond.Free(side, c, Units.bytes(next(), this))
                }
                "charging" -> Cond.Charging
                "battery" -> {
                    val c = cmp()
                    val n = next()
                    Cond.Battery(c, n.text.removeSuffix("%").toLongOrNull() ?: err("battery compares with a percentage", n))
                }
                else -> err("unknown condition \"${t.text}\"", t)
            }
        }
    }

    /** Values with units, shared by the parser. */
    private object Units {
        private val sizeRe = Regex("""(\d+(?:\.\d+)?)\s*(b|kb|mb|gb|tb)?""", RegexOption.IGNORE_CASE)
        private val durRe = Regex("""(\d+)\s*(m|min|h|d|w|mo|y)""", RegexOption.IGNORE_CASE)

        fun bytes(t: Token, p: P): Long {
            val m = sizeRe.matchEntire(t.text) ?: p.err("expected a size like 500KB, 5MB or 1.5GB", t)
            val n = m.groupValues[1].toDouble()
            val mult = when (m.groupValues[2].lowercase()) {
                "", "b" -> 1L
                "kb" -> 1_000L
                "mb" -> 1_000_000L
                "gb" -> 1_000_000_000L
                else -> 1_000_000_000_000L
            }
            return (n * mult).toLong()
        }

        fun duration(t: Token, p: P): Long {
            val m = durRe.matchEntire(t.text) ?: p.err("expected an age like 30d, 12h, 2w, 6mo or 1y", t)
            val n = m.groupValues[1].toLong()
            val unit = when (m.groupValues[2].lowercase()) {
                "m", "min" -> 60_000L
                "h" -> 3_600_000L
                "d" -> 86_400_000L
                "w" -> 7 * 86_400_000L
                "mo" -> 30 * 86_400_000L
                else -> 365 * 86_400_000L
            }
            return n * unit
        }

        fun date(t: Token, p: P): Long = Dates.parse(t.text) ?: p.err("expected a date like 2026-01-31 or 2026-01-31T18:30", t)

        fun timeRange(t: Token, p: P): Filter.Time {
            val m = Regex("""(\d{1,2}):(\d{2})-(\d{1,2}):(\d{2})""").matchEntire(t.text)
                ?: p.err("expected hours like 08:00-18:00", t)
            val (h1, m1, h2, m2) = m.destructured
            val a = h1.toInt() * 60 + m1.toInt()
            val b = h2.toInt() * 60 + m2.toInt()
            if (a >= 24 * 60 || b > 24 * 60) p.err("hours go from 00:00 to 24:00", t)
            return Filter.Time(a, b, t.text)
        }
    }
}

/** Local dates and times as typed in scripts. */
object Dates {
    fun parse(text: String): Long? = runCatching {
        val zone = java.time.ZoneId.systemDefault()
        if (text.contains('T')) java.time.LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()
        else java.time.LocalDate.parse(text).atStartOfDay(zone).toInstant().toEpochMilli()
    }.getOrNull()
}
